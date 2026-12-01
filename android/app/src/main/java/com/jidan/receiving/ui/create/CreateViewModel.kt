package com.jidan.receiving.ui.create

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jidan.receiving.AppContainer
import com.jidan.receiving.BuildConfig
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.data.AppVersion
import com.jidan.receiving.data.CatalogRepository
import com.jidan.receiving.data.FarmerDto
import com.jidan.receiving.data.NamedDto
import com.jidan.receiving.data.OrderDraftStore
import com.jidan.receiving.data.RuleViewDto
import com.jidan.receiving.data.SpecDto
import com.jidan.receiving.data.boxTare
import com.jidan.receiving.data.userMessage
import com.jidan.receiving.ui.update.UpdateOffer
import com.jidan.receiving.ui.update.fetchUpdateOffer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CreateUiState(
    val query: String = "",
    /** 找农户的方式：按名称（好生意里很多农户没填号码）或按手机尾号。 */
    val byName: Boolean = false,
    val name: String = "",
    val nameHits: List<FarmerDto> = emptyList(),
    /** nameHits 对应的输入；与 name 不同说明还在查。 */
    val nameSearched: String = "",
    val farmers: List<FarmerDto> = emptyList(),
    val recent: List<FarmerDto> = emptyList(),
    val noMatch: String = "",
    val specs: List<SpecDto> = emptyList(),
    val warehouses: List<NamedDto> = emptyList(),
    /** 启用的收购规则（bootstrap 下发），按名称选 */
    val rules: List<RuleViewDto> = emptyList(),
    /** 服务器不下发规则（旧后端），规则一步提示更新后端 */
    val oldBackend: Boolean = false,
    val prices: Map<Long, Double?> = emptyMap(),
    val farmerId: Long? = null,
    val farmerName: String? = null,
    val farmerPhone: String? = null,
    val ruleId: Long? = null,
    val warehouseId: Long? = null,
    val warehouseName: String? = null,
    val open: CreateStep? = null,
    val error: String = "",
    val loading: Boolean = false,
    val operatorName: String = "",
    val update: UpdateOffer? = null,
) {
    val picks: CreatePicks
        get() = CreatePicks(farmerId, ruleId, warehouseId)
    val rule: RuleViewDto? get() = rules.firstOrNull { it.id == ruleId }
    val missing: List<CreateStep> get() = missingSteps(picks)
    val active: CreateStep? get() = activeStep(picks, open)
    val ready: Boolean get() = missing.isEmpty()
}

/** 建单页要用的外部能力；APP 里由 [AppContainer] 提供（见 [CreateViewModel.Factory]），单测用假的。 */
interface CreateDeps {
    val operatorName: String
    val catalog: CatalogRepository
    val orderDraft: OrderDraftStore

    /** 找农户上次用的方式（Prefs）。 */
    var findFarmerByName: Boolean

    /** 上一单的仓库（Prefs），开单时写入。 */
    var lastWarehouseId: Long?

    suspend fun appVersion(): AppVersion
}

class CreateViewModel(
    private val deps: CreateDeps,
) : ViewModel() {
    private val _ui = MutableStateFlow(
        CreateUiState(
            operatorName = deps.operatorName,
            byName = deps.findFarmerByName,
        ),
    )
    val ui: StateFlow<CreateUiState> = _ui.asStateFlow()

    private var searchJob: Job? = null

    init {
        loadRecent()
        refreshVersion()
    }

    /** 进入建单页查一次新版本（长期登录的手机不会回登录页）；失败或没有更新就不显示。 */
    fun refreshVersion() {
        viewModelScope.launch {
            val offer = fetchUpdateOffer(BuildConfig.VERSION_CODE) { deps.appVersion() }
            _ui.update { it.copy(update = offer) }
        }
    }

    /** 取规则与档案。建单页每次回到前台都取一次：管理员在 Web 改了规则或包装箱的皮重，不用重启 APP。 */
    fun loadCatalog() {
        viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = "") }
            try {
                val cat = deps.catalog.catalog()
                val rules = cat.rules
                val specs = cat.specs
                val warehouses = cat.warehouses
                val prices = cat.basePrices()
                val lastWh = deps.lastWarehouseId
                _ui.update {
                    // 只换目录数据：已选的规则、仓库还在新目录里就不动；不在了，规则当没选，仓库退回上一单的
                    val wh = warehouses.firstOrNull { w -> w.id == it.warehouseId }
                        ?: warehouses.firstOrNull { w -> w.id == lastWh }
                    it.copy(
                        loading = false,
                        rules = rules,
                        oldBackend = cat.oldBackend,
                        ruleId = it.ruleId?.takeIf { id -> rules.any { r -> r.id == id } },
                        specs = specs,
                        warehouses = warehouses,
                        prices = prices,
                        warehouseId = wh?.id,
                        warehouseName = wh?.name,
                    )
                }
            } catch (e: Throwable) {
                _ui.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    fun loadRecent() {
        viewModelScope.launch {
            try {
                val recent = deps.catalog.farmersRecent()
                _ui.update { it.copy(recent = recent) }
            } catch (_: Throwable) {
                // 最近农户失败不挡建单
            }
        }
    }

    fun onTail(raw: String) {
        val q = digitsTail(raw)
        _ui.update { it.copy(query = q, noMatch = "", error = "") }
        searchJob?.cancel()
        if (q.length < 4) {
            _ui.update { it.copy(farmers = emptyList()) }
            return
        }
        searchJob = viewModelScope.launch {
            try {
                val hits = deps.catalog.farmersByTail(q)
                if (hits.size == 1) {
                    selectFarmer(hits[0])
                    return@launch
                }
                // 无匹配：清空尾号并提示（原型 farmerResults / APP-02）
                if (hits.isEmpty()) {
                    _ui.update { it.copy(farmers = emptyList(), query = "", noMatch = q) }
                    return@launch
                }
                _ui.update { it.copy(farmers = hits, noMatch = "") }
            } catch (e: Throwable) {
                _ui.update { it.copy(error = e.userMessage(), farmers = emptyList()) }
            }
        }
    }

    /** 切换按名称 / 按尾号找；记住这次的选择，下一单默认同样的方式。 */
    fun setFindByName(byName: Boolean) {
        searchJob?.cancel()
        deps.findFarmerByName = byName
        _ui.update {
            it.copy(
                byName = byName, query = "", farmers = emptyList(), noMatch = "",
                name = "", nameHits = emptyList(), nameSearched = "", error = "",
            )
        }
    }

    /** 按名称边输边搜：停顿一下再查，免得每敲一个字都发请求。结果总是列出来让人点，不自动选（输到一半可能只剩一个）。 */
    fun onName(raw: String) {
        val q = raw.trim()
        _ui.update { it.copy(name = raw, error = "") }
        searchJob?.cancel()
        if (q.isEmpty()) {
            _ui.update { it.copy(nameHits = emptyList(), nameSearched = "") }
            return
        }
        searchJob = viewModelScope.launch {
            delay(NAME_DEBOUNCE_MS)
            try {
                val hits = deps.catalog.farmersByName(q)
                _ui.update { it.copy(nameHits = hits, nameSearched = q) }
            } catch (e: Throwable) {
                // 旧后端不认 q，只会说“请输入手机号后四位”：换成说清楚是后端要更新；出错时不显示“没有名称含…”
                val msg = e.userMessage().let { if (it.contains("手机号后四位")) OLD_BACKEND else it }
                _ui.update { it.copy(error = msg, nameHits = emptyList(), nameSearched = "") }
            }
        }
    }

    fun selectFarmer(f: FarmerDto) {
        val q = _ui.value.query
        val phone = f.matchedPhones.firstOrNull()
            ?: f.phones.firstOrNull { it.replace("\\D".toRegex(), "").endsWith(q) }
            ?: f.phones.firstOrNull()
        _ui.update {
            it.copy(
                farmerId = f.id,
                farmerName = f.name,
                farmerPhone = phone,
                open = null,
                farmers = emptyList(),
                query = "",
                noMatch = "",
                name = "",
                nameHits = emptyList(),
                nameSearched = "",
            )
        }
    }

    /** 规则不绑农户：按名称直接选（附录 E R-1 行）。 */
    fun selectRule(r: RuleViewDto) {
        _ui.update { it.copy(ruleId = r.id, open = null) }
    }

    fun selectWarehouse(w: NamedDto) {
        _ui.update { it.copy(warehouseId = w.id, warehouseName = w.name, open = null) }
    }

    fun edit(step: CreateStep) {
        _ui.update { it.copy(open = step) }
    }

    fun nudge() {
        _ui.update { it.copy(open = null) }
    }

    /** 三步齐了：写入 OrderDraft，调用方导航去称重（P6-4）。商品、规格、标准净含量、包装箱取自所选规则。 */
    fun commitHeader(): Boolean {
        val s = _ui.value
        if (!s.ready) return false
        val r = s.rule ?: return false
        val std = r.stdNetJin ?: s.specs.firstOrNull { it.id == r.specId }?.stdNetJin
        val stdCents = std?.let { Jin.of(it).cents }
        deps.orderDraft.update {
            it.copy(
                farmer = Pick(s.farmerId!!, s.farmerName!!),
                farmerPhone = s.farmerPhone,
                rule = Pick(r.id, r.name),
                tare = r.boxTare(),
                tareId = r.tareBoxId,
                product = Pick(r.productId, r.productName.orEmpty()),
                spec = Pick(r.specId, r.specName.orEmpty()),
                stdNetCents = stdCents,
                warehouse = Pick(s.warehouseId!!, s.warehouseName!!),
            )
        }
        deps.lastWarehouseId = s.warehouseId
        return true
    }

    companion object {
        const val NAME_DEBOUNCE_MS = 250L
        const val OLD_BACKEND = "服务器还是旧版本，不支持按名称找农户。请先更新后端，或改用尾号找"
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = CreateViewModel(
            object : CreateDeps {
                override val operatorName get() = container.session.value?.name.orEmpty()
                override val catalog get() = container.catalog
                override val orderDraft get() = container.orderDraft
                override var findFarmerByName by container.prefs::findFarmerByName
                override var lastWarehouseId by container.prefs::lastWarehouseId
                override suspend fun appVersion() = container.auth.appVersion()
            },
        ) as T
    }
}
