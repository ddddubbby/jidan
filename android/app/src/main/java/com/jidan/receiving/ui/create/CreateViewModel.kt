package com.jidan.receiving.ui.create

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jidan.receiving.AppContainer
import com.jidan.receiving.BuildConfig
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.data.AppVersion
import com.jidan.receiving.data.BasePriceItem
import com.jidan.receiving.data.Catalog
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
import java.math.BigDecimal
import java.time.LocalDate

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
    /** 服务器当日（最近一次取到的 bootstrap）；今日行情显示它这天的价 */
    val date: LocalDate? = null,
    /** 正在改今日行情（FB-1）；null 是没在改 */
    val priceEdit: PriceEdit? = null,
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

    /** 选中规则那个规格的今日行情；没选规则就没有，建单页不显示、不能改。 */
    val market: Market?
        get() {
            val r = rule ?: return null
            val day = date ?: return null
            val specName = r.specName ?: specs.firstOrNull { it.id == r.specId }?.name.orEmpty()
            return Market(r.specId, specName, day, r.basePrice, r.ownPrice)
        }
    val missing: List<CreateStep> get() = missingSteps(picks)
    val active: CreateStep? get() = activeStep(picks, open)
    val ready: Boolean get() = missing.isEmpty()
}

/**
 * 今日行情（FB-1）：[basePrice] 是服务器当日 [date] 这个规格的基准价，没录为 null；
 * [rulePrice] 是所选规则今日单独改过的行情价（0.2.2-1.2），没改过为 null。
 */
data class Market(
    val specId: Long,
    val specName: String,
    val date: LocalDate,
    val basePrice: Double?,
    val rulePrice: Double?,
)

/**
 * 改今日行情的弹层。[market] 是打开弹层时向服务器取到的当日与最新价，[loading] 时还没取到；
 * 没取到时 [market] 为 null、[error] 是原因，再点一次就重取。[input] 是输入框里的字，
 * 取到之前就能输。[error] 也放保存失败时服务器的原话。
 */
data class PriceEdit(
    val market: Market? = null,
    val input: String = "",
    val loading: Boolean = true,
    val saving: Boolean = false,
    val error: String = "",
) {
    /** 输入的价能不能存；还没取到今日行情时为 null。 */
    val check: PriceInput? get() = market?.let { priceInput(input, it.basePrice) }
}

/** 输入框里的价能不能存；不能时保存按钮写明缺什么。 */
sealed interface PriceInput {
    data class Ok(val price: BigDecimal) : PriceInput

    enum class Blocked : PriceInput { EMPTY, NOT_POSITIVE, TOO_MANY_DECIMALS, TOO_LARGE, UNCHANGED }
}

/**
 * 与后端 `BasePriceForm` 同样的校验：大于 0、最多两位小数、整数最多 9 位。和打开时的基准价一样就不存：
 * 后端每存一次都把同规格单独改过的规则行情价复位，没改价不该动它们（Web 也不提交没改的格子）。
 * 能存的价写成两位小数交回，原样发出：后端按字面数小数位，185.000 发出去会被拒，185.00 才收。
 */
fun priceInput(raw: String, current: Double?): PriceInput {
    val price = raw.trim().toBigDecimalOrNull() ?: return PriceInput.Blocked.EMPTY
    val plain = price.stripTrailingZeros()
    return when {
        price.signum() <= 0 -> PriceInput.Blocked.NOT_POSITIVE
        plain.scale() > 2 -> PriceInput.Blocked.TOO_MANY_DECIMALS
        plain.precision() - plain.scale() > 9 -> PriceInput.Blocked.TOO_LARGE
        current != null && price.compareTo(BigDecimal.valueOf(current)) == 0 -> PriceInput.Blocked.UNCHANGED
        else -> PriceInput.Ok(price.setScale(2))
    }
}

/** 价写进输入框：180.0 写 180，182.5 写 182.5。 */
fun plainPrice(p: Double): String = BigDecimal.valueOf(p).stripTrailingZeros().toPlainString()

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

    /** 存好基准价的次数。在它之前发出的目录请求晚到时不换进界面，免得把刚存的新价盖回去。 */
    private var saves = 0

    /** 打开改价弹层（含重取）的次数。取今日行情的结果只落到发出它的那一次，关掉再开时上一次晚到的不算。 */
    private var opens = 0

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
                fetchCatalog()
                _ui.update { it.copy(loading = false) }
            } catch (e: Throwable) {
                _ui.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    /** 取一次目录换进界面，交回取到的。发出之后又存过基准价的，这份是存之前的，不换进界面。 */
    private suspend fun fetchCatalog(): Catalog {
        val before = saves
        val cat = deps.catalog.catalog()
        if (saves == before) _ui.update { withCatalog(it, cat) }
        return cat
    }

    /**
     * 只换目录数据：已选的规则、仓库还在新目录里就不动；不在了，规则当没选，仓库退回上一单的。
     * 规则没了今日行情这一行也没了，改价弹层跟着关；弹层开着跨过了零点，换成新的一天（输入留着）。
     */
    private fun withCatalog(s: CreateUiState, cat: Catalog): CreateUiState {
        val wh = cat.warehouses.firstOrNull { w -> w.id == s.warehouseId }
            ?: cat.warehouses.firstOrNull { w -> w.id == deps.lastWarehouseId }
        val next = s.copy(
            rules = cat.rules,
            oldBackend = cat.oldBackend,
            ruleId = s.ruleId?.takeIf { id -> cat.rules.any { r -> r.id == id } },
            specs = cat.specs,
            warehouses = cat.warehouses,
            date = cat.date,
            warehouseId = wh?.id,
            warehouseName = wh?.name,
        )
        val m = next.market ?: return next.copy(priceEdit = null)
        val e = next.priceEdit
        return if (e?.market != null && e.market.date != m.date) next.copy(priceEdit = e.copy(market = m)) else next
    }

    /**
     * 点“今日行情”：改所选规则那个规格当日的基准价，没录过就是录入。先向服务器取当日与最新价再填弹层：
     * 建单页可能跨过零点一直开着，手里的价也可能已被管理员改过。没取到时再点一次就重取。没选规则时什么也不做。
     */
    fun editPrice() {
        val s = _ui.value
        if (s.market == null) return
        val open = s.priceEdit
        if (open != null && (open.loading || open.market != null)) return
        val n = ++opens
        _ui.update { it.copy(priceEdit = PriceEdit(input = open?.input.orEmpty())) }
        viewModelScope.launch {
            try {
                fetchCatalog()
                if (n != opens) return@launch
                _ui.update { st ->
                    // 规则在新目录里没了的话，弹层已随今日行情关掉（withCatalog）
                    val edit = st.priceEdit ?: return@update st
                    val m = st.market ?: return@update st
                    val input = edit.input.ifEmpty { m.basePrice?.let(::plainPrice).orEmpty() }
                    st.copy(priceEdit = edit.copy(market = m, input = input, loading = false, error = ""))
                }
            } catch (e: Throwable) {
                if (n != opens) return@launch
                _ui.update { it.copy(priceEdit = it.priceEdit?.copy(loading = false, error = e.userMessage())) }
            }
        }
    }

    /** 改了输入，上次保存失败的话就不挂着了；没取到今日行情的原因留着，按钮还是重取。 */
    fun onPriceInput(raw: String) {
        _ui.update { s ->
            s.copy(priceEdit = s.priceEdit?.let { e -> e.copy(input = raw, error = if (e.market == null) e.error else "") })
        }
    }

    /** 关掉改价弹层；正在保存时不关，保存失败时服务器的原话要有地方显示。 */
    fun closePriceEdit() {
        _ui.update { if (it.priceEdit?.saving == true) it else it.copy(priceEdit = null) }
    }

    /**
     * 保存今日行情。发出前再取一次服务器当日：弹层跨过零点开着时，弹层随新目录换成新的一天
     * （日期、现价换新，输入留着，按钮按新价重判），这次不发，再点一次才存。发出的日期总是弹层上写的那天，
     * 不会存到昨天、把昨天的待审核单按新价重算。规则没了弹层已随之关，也不发。
     * 存上了就关弹层，建单页按服务器回的价显示，之后不再取目录。失败时弹层留着，显示服务器的原话。
     */
    fun savePrice() {
        val edit = _ui.value.priceEdit ?: return
        val m = edit.market ?: return
        if (edit.saving) return
        val price = (edit.check as? PriceInput.Ok)?.price ?: return
        _ui.update { it.copy(priceEdit = edit.copy(saving = true, error = "")) }
        viewModelScope.launch {
            try {
                fetchCatalog()
                val now = _ui.value.priceEdit?.market ?: return@launch
                if (now.date != m.date) {
                    _ui.update { it.copy(priceEdit = it.priceEdit?.copy(saving = false)) }
                    return@launch
                }
                val saved = deps.catalog.saveBasePrice(m.date, m.specId, price)
                saves++
                _ui.update { withSavedPrice(it, saved) }
            } catch (e: Throwable) {
                _ui.update { it.copy(priceEdit = it.priceEdit?.copy(saving = false, error = e.userMessage())) }
            }
        }
    }

    /** 存上了：这个规格的规则今日都按服务器回的价，单独改过的后端已复位（0.2.2-1.2）。弹层关。 */
    private fun withSavedPrice(s: CreateUiState, saved: BasePriceItem): CreateUiState = s.copy(
        rules = s.rules.map { r -> if (r.specId == saved.specId) r.copy(basePrice = saved.price, ownPrice = null) else r },
        priceEdit = null,
    )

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
