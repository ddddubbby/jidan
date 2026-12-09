package com.jidan.receiving.ui.weigh

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jidan.receiving.AppContainer
import com.jidan.receiving.data.AppOptions
import com.jidan.receiving.core.Box
import com.jidan.receiving.core.EmptyBoxState
import com.jidan.receiving.core.EmptyBoxTare
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.RecordBy
import com.jidan.receiving.core.RoundAvg
import com.jidan.receiving.core.RoundRule
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.Tare
import com.jidan.receiving.core.WeighOutcome
import com.jidan.receiving.core.WeighPhase
import com.jidan.receiving.core.WeighingMachine
import com.jidan.receiving.core.sum
import com.jidan.receiving.data.BatchNo
import com.jidan.receiving.data.QuoteResult
import com.jidan.receiving.data.RulePatch
import com.jidan.receiving.data.RuleViewDto
import com.jidan.receiving.data.SessionStore
import com.jidan.receiving.data.SubmitBoxRequest
import com.jidan.receiving.data.SubmitRequest
import com.jidan.receiving.data.SubmittedDto
import com.jidan.receiving.data.TareBoxDto
import com.jidan.receiving.data.beijingTime
import com.jidan.receiving.data.boxTare
import com.jidan.receiving.data.quoteRequestOf
import com.jidan.receiving.data.toCatalog
import com.jidan.receiving.data.userMessage
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.printing.PrintJobState
import com.jidan.receiving.printing.PrintQueue
import com.jidan.receiving.ui.adapt.AdaptFixtures
import com.jidan.receiving.ui.create.PriceInput
import com.jidan.receiving.ui.create.plainPrice
import com.jidan.receiving.ui.create.priceInput
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed class ReceivingNav {
    data object ToSummary : ReceivingNav()
    data object BackToWeigh : ReceivingNav()
    data object ToDone : ReceivingNav()
    data object ToCreate : ReceivingNav()
}

data class RuleCandidate(
    val rule: RuleViewDto,
    val unitPrice: Double? = null,
)

/**
 * 规则弹层里改了、还没保存的（FB-4）。null 是没动过。
 * [price] 是今日行情输入框里的字，空串是跟随同规格的基准价（与 Web 规则抽屉一样）。
 */
data class RuleDraft(
    val box: TareBoxDto? = null,
    val coef: BigDecimal? = null,
    val loss: Double? = null,
    val price: String? = null,
)

/** 换包装箱的列表：点“换”才去取（`GET /api/tares`），只列启用的。 */
sealed interface BoxList {
    data object Closed : BoxList
    data object Loading : BoxList
    data class Failed(val reason: String) : BoxList
    data class Open(val boxes: List<TareBoxDto>) : BoxList
}

/** 今日行情输入框里的字是什么价。 */
sealed interface RulePriceEntry {
    /** 空：跟随同规格今日的基准价 */
    data object Follow : RulePriceEntry

    /** 单独改的价，已写成两位小数，原样发出 */
    data class Own(val price: BigDecimal) : RulePriceEntry

    /** 存不了，保存按钮写明 [why] */
    data class Bad(val why: PriceInput.Blocked) : RulePriceEntry
}

/** 校验同后端 `RulePriceForm`（大于 0、最多两位小数、整数最多 9 位），用建单页改基准价的那一份。 */
fun rulePriceEntry(text: String): RulePriceEntry {
    if (text.isBlank()) return RulePriceEntry.Follow
    return when (val p = priceInput(text, current = null)) {
        is PriceInput.Ok -> RulePriceEntry.Own(p.price)
        is PriceInput.Blocked -> RulePriceEntry.Bad(p)
    }
}

/**
 * 点“保存到规则”要发的，只带改了的：[patch] 是 `PUT /rules/{id}`（包装箱、每斤尾差、每箱损耗一次存），
 * [price] 是随后的 `PUT /rules/{id}/price`。
 */
data class RuleSave(val patch: RulePatch?, val price: RulePriceEntry?)

/** 按每斤尾差 [coef]、每箱损耗 [loss] 试算的本单收购价（null 为空，如缺基准价或没算出来）。 */
data class TrialQuote(val coef: Double?, val loss: Double?, val unitPrice: Double?)

/** 弹层里“本单收购价”那一行。 */
sealed interface PricePreview {
    /** 没改会动价的：服务器按这张单算的价 */
    data object Now : PricePreview

    /** 改了每斤尾差或每箱损耗：服务器试算的价，[quote] 为 null 是还在算 */
    data class Trial(val quote: TrialQuote?) : PricePreview

    /** 改了今日行情：计价预览没有试算行情价的参数，保存后服务器重算 */
    data object AfterSave : PricePreview

    /** 刚存上，服务器按存上的重算的价还没回来 */
    data object Repricing : PricePreview
}

/**
 * 定价规则弹层（APP-09 / P7-3，FB-4）。规则不绑农户：这里看这张单选的规则，改它的包装箱、每斤尾差、每箱损耗与今日行情价，
 * 或换成同商品规格的另一条（换了不动已称的箱，附录 E R-1 行）。
 * [rule] 是规则此刻在服务器上的样子：打开时取到，保存后换成服务器回的；[draft] 是还没保存的改动。
 */
data class RuleSheetState(
    val loading: Boolean = false,
    /** 打开（或重试）时没取到规则的原因；有值时弹层只给“重试”。 */
    val loadError: String = "",
    /** 保存或换规则正在发。 */
    val busy: Boolean = false,
    /** 保存或换规则失败时服务器的原话；规则存上、今日行情没存上时写明哪样存上了。 */
    val error: String = "",
    val productName: String = "",
    val specName: String = "",
    val standardNetJin: Double? = null,
    val boundRuleId: Long? = null,
    val boundRuleName: String? = null,
    /** 不在同商品规格的启用规则里（停用了或改了规格）时为 null：不能改，只能换一条。 */
    val rule: RuleViewDto? = null,
    val draft: RuleDraft = RuleDraft(),
    val boxes: BoxList = BoxList.Closed,
    /** 本单收购价，服务器按这张单的收购日期算。 */
    val unitPrice: Double? = null,
    /** 刚存上、本单收购价在重取：这时没有可显示的价（[unitPrice] 为 null）。 */
    val repricing: Boolean = false,
    /**
     * 这张单按服务器今日的行情计价（批次日期就是服务器当日）：今日行情这一栏才出现。
     * 草稿跨了零点的单按批次那天计价，改今日行情动不了它的价，却会改了今天用这条规则的别的单。
     */
    val pricedToday: Boolean = false,
    val trial: TrialQuote? = null,
    val changing: Boolean = false,
    val candidates: List<RuleCandidate> = emptyList(),
) {
    val unbound: Boolean get() = boundRuleId == null

    /** 这张单有规则，但它已不在可选的规则里。 */
    val ruleGone: Boolean get() = !loading && loadError.isEmpty() && !unbound && rule == null

    val coef: BigDecimal? get() = draft.coef ?: rule?.coef?.let(BigDecimal::valueOf)
    val loss: Double get() = draft.loss ?: rule?.lossJin ?: 0.0
    val boxName: String? get() = draft.box?.name ?: rule?.tareName
    val boxJin: Double? get() = draft.box?.tareJin ?: rule?.tareJin

    /** 今日行情输入框里该是的字：改过就是改的，没改过是规则今日单独改的价，跟随基准价时是空。 */
    val priceText: String get() = draft.price ?: rule?.ownPrice?.let(::plainPrice).orEmpty()

    /** 每斤尾差还能不能再加一步（后端整数最多 4 位）。 */
    val coefCanRise: Boolean get() = coef?.let { it + COEF_STEP < COEF_LIMIT } == true

    val save: RuleSave?
        get() {
            val r = rule ?: return null
            val box = draft.box?.id?.takeIf { it != r.tareBoxId }
            val coef = draft.coef?.takeIf { c -> r.coef == null || c.compareTo(BigDecimal.valueOf(r.coef)) != 0 }
            val loss = draft.loss?.takeIf { abs(it - (r.lossJin ?: 0.0)) > 1e-9 }
            val patch = if (box == null && coef == null && loss == null) null else RulePatch(coef?.toDouble(), loss, box)
            val price = draft.price?.let(::rulePriceEntry)?.takeIf { e ->
                when (e) {
                    RulePriceEntry.Follow -> r.ownPrice != null
                    is RulePriceEntry.Own -> r.ownPrice == null || e.price.compareTo(BigDecimal.valueOf(r.ownPrice)) != 0
                    is RulePriceEntry.Bad -> true
                }
            }
            return if (patch == null && price == null) null else RuleSave(patch, price)
        }

    val dirty: Boolean get() = save != null

    /** 今日行情填得存不了：保存按钮写这个，点了回到输入框。 */
    val blocked: PriceInput.Blocked? get() = (save?.price as? RulePriceEntry.Bad)?.why

    val preview: PricePreview
        get() {
            val s = save ?: return if (repricing) PricePreview.Repricing else PricePreview.Now
            if (s.price != null) return PricePreview.AfterSave
            val p = s.patch ?: return PricePreview.Now
            // 只换了包装箱：已称的箱净重不变，本单价也不变
            if (p.coef == null && p.lossJin == null) return PricePreview.Now
            return PricePreview.Trial(trial?.takeIf { it.coef == p.coef && it.loss == p.lossJin })
        }

    companion object {
        val COEF_STEP: BigDecimal = BigDecimal("0.1")
        val COEF_LIMIT: BigDecimal = BigDecimal("10000")
    }
}

data class SummaryUiState(
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val m0Retried: Boolean = false,
    val quote: QuoteResult? = null,
    val error: String = "",
    val farmerName: String = "",
    val batchNo: String = "",
    val warehouseName: String = "",
    val productName: String = "",
    val specName: String = "",
    val unprinted: Int = 0,
    val printEnabled: Boolean = true,
    val printError: String = "",
    /** 此刻打印机挡在哪（缺纸、未连接…），空串是能打。补打按钮看它，不看 [printError]。 */
    val printBlock: String = "",
    /** 标签还在打：汇总页显示“正在打印 N / M”与进度条；null 是没有在打。 */
    val printJob: PrintJobState? = null,
    val submitting: Boolean = false,
    val submitError: Boolean = false,
    /** `submit.without-price = allow` 时缺价也可提交，金额显示「待定价」。 */
    val allowWithoutPrice: Boolean = false,
) {
    /**
     * 主按钮此刻能不能直接提交：没有计价结果不能；缺规则或缺基准价时只有
     * `submit.without-price = allow` 才行；计价、刷新、提交中也不能。
     */
    val canSubmit: Boolean
        get() {
            val q = quote ?: return false
            if (submitting || loading || refreshing) return false
            // 提交要带规则：没选规则一律不能提交；缺基准价时看 submit.without-price
            if (q.noRule) return false
            return allowWithoutPrice || !q.noBasePrice
        }
}

data class DoneUiState(
    val farmerName: String = "",
    val productName: String = "",
    val specName: String = "",
    val batchNo: String = "",
    val boxCount: Int = 0,
    val totalNetJin: Double? = null,
    val avgJin: Double? = null,
    val unitPrice: Double? = null,
    val amount: Double? = null,
    val pendingPrice: Boolean = false,
    val unprinted: Int = 0,
    val printEnabled: Boolean = true,
    val printError: String = "",
    val printBlock: String = "",
    val printJob: PrintJobState? = null,
    /** 防连点：提交与「再收一单」同位置（原型 500ms）。 */
    val readyAgainAt: Long = 0L,
)

/**
 * 称重框上面的皮重卡片（0.2.2-2.1）。皮重来自所选规则的包装箱，称重页不列热键。
 * [MISSING_BOX]：规则没有包装箱，这一单没有皮重。状态机锁着，秤上放什么都不记箱；卡片高亮“换规则”，另有「记为皮重」。
 * [EMPTY_BOX]：有皮重，磅秤员点了皮重行的“称空箱”，卡片里只有「记为皮重」（2.1 箱型不符那一问业务方没回答，入口保持原样）。
 */
enum class TareCard { NONE, EMPTY_BOX, MISSING_BOX }

data class WeighUiState(
    val ready: Boolean = false,
    val farmerName: String = "",
    val productName: String = "",
    val specName: String = "",
    val batchNo: String = "",
    val warehouseName: String = "",
    val phase: WeighPhase = WeighPhase.LOCKED,
    val displayNet: Jin? = null,
    val k: Int = 1,
    val candidates: Pair<Int, Int>? = null,
    val tare: Tare? = null,
    /** 磅秤员点了皮重行的“称空箱”，「记为皮重」露出来；再点一次收起。 */
    val emptyBoxOpen: Boolean = false,
    /** 称重皮（「记为皮重」）按钮的当下状态。 */
    val emptyBox: EmptyBoxState = EmptyBoxState(connected = false, platform = null, stable = false),
    val boxes: List<Box> = emptyList(),
    val reweighSeq: Int? = null,
    val eventText: String = "",
    val eventOk: Boolean = true,
    val recordByButton: Boolean = false,
    val canPressRecord: Boolean = false,
    val scaleConnected: Boolean = false,
    val scaleLost: Boolean = false,
    /** 皮重下发到秤了没有（皮重行右边的标记）；失败时称重框是未设皮重，按钮直达重新设皮重。 */
    val tareSync: TareSync = TareSync.Pending,
    /** 进入称重失败的原因（取不到最新设置、取不到 W0…）；有值时不能称重，界面给“重试”。 */
    val error: String = "",
    val loading: Boolean = false,
    val printEnabled: Boolean = true,
    val printJob: PrintJobState? = null,
    val unprinted: Int = 0,
    val printError: String = "",
    val printBlock: String = "",
    val labelPreview: String = "",
    /** `print.timing = per-box`（默认）：每记一箱就打；完成后一次打印时，确认前的箱还不到打的时候，不算漏打。 */
    val printPerBox: Boolean = true,
    /** 已确认计量或已提交：流水只读，只能补打（APP-08）。 */
    val locked: Boolean = false,
    /** 选项 `weigh.manual-entry`（on 才允许手工录入净重）。 */
    val manualEntry: Boolean = true,
    /** 选项 `feedback.voice`（FB-11，off 时不说“第 N 箱已记录”“空秤”）。 */
    val voice: Boolean = true,
) {
    /** 单箱弹层的“手工录入”入口：选项允许才出现（单箱弹层本身只在未锁定时能打开）。 */
    val canManualEdit: Boolean get() = manualEntry && !locked

    val count: Int get() = boxes.size

    /** 秤没连上或断开：称重框位置换成连接卡片（原型 screenWeigh）。 */
    val showScaleCard: Boolean get() = !scaleConnected

    /** 皮重没能下发到秤（或没清掉秤里上一单的皮重）的原因；空串是没有。 */
    val tareError: String get() = (tareSync as? TareSync.Failed)?.reason.orEmpty()

    /** 皮重行：这一单有皮重就显示，秤连没连上、皮重卡片开没开都在（0.2.2-2.2）。 */
    val showTareRow: Boolean get() = ready && tare != null

    val tareCard: TareCard
        get() = when {
            !ready -> TareCard.NONE
            tare == null -> TareCard.MISSING_BOX
            emptyBoxOpen -> TareCard.EMPTY_BOX
            else -> TareCard.NONE
        }

    /** “手工加一箱”入口（连接卡片与流水弹层共用）：秤不可用时的最后兜底，0 箱也能用（APP-11）。 */
    val showManualAdd: Boolean get() = manualEntry && !locked
    val totalNet: Jin get() = boxes.map { it.net }.sum()
    fun avg(rule: RoundRule): Jin? =
        if (count == 0) null else RoundAvg.of(totalNet, count, rule)
    val recent: List<Box>
        get() {
            if (boxes.isEmpty()) return emptyList()
            val lastGroup = boxes.last().group
            val grp = boxes.filter { it.group == lastGroup }
            val n = maxOf(4, grp.size)
            return boxes.takeLast(n).reversed()
        }
}

/** [ReceivingViewModel.leaveWeigh] 的结果：已经离开可以返回，或要先问一句。 */
enum class LeaveWeigh { Left, NeedConfirm }

/** 称重框要显示的、来自秤这一侧（[Session]、状态机、皮重下发）的那部分界面状态。 */
internal fun WeighUiState.withScaleSide(ctl: WeighController, scaleConnected: Boolean): WeighUiState {
    val s = ctl.session
    val m = ctl.machine
    return copy(
        ready = s != null,
        farmerName = s?.farmer?.name.orEmpty(),
        productName = s?.product?.name.orEmpty(),
        specName = s?.spec?.name.orEmpty(),
        batchNo = s?.batchNo.orEmpty(),
        warehouseName = s?.warehouse?.name.orEmpty(),
        phase = m?.phase ?: WeighPhase.LOCKED,
        displayNet = m?.displayNet,
        k = m?.k ?: 1,
        candidates = m?.candidates,
        tare = m?.tare ?: s?.tare,
        boxes = s?.boxes.orEmpty(),
        reweighSeq = m?.reweighSeq,
        recordByButton = ctl.options.recordBy == RecordBy.BUTTON,
        canPressRecord = m?.canPress == true,
        scaleConnected = scaleConnected,
        scaleLost = ctl.scaleLost,
        tareSync = ctl.tareSync,
    )
}

/** `weigh.manual-entry`：off 时流水弹层与单箱弹层不出现“手工加一箱”“手工录入”（开发规格 4.3）。 */
fun manualEntryOn(options: AppOptions): Boolean =
    !options.get("weigh.manual-entry").equals("off", ignoreCase = true)

/**
 * Activity 级：持有 [Session] + [WeighingMachine]（开发规格 9.4）。
 * P6-4 称重；P6-5 再接流水弹层与草稿落盘。
 */
class ReceivingViewModel(
    private val container: ReceivingDeps,
    /** 当前时间（Unix 毫秒），每箱的称重时间也取它；测试里换成虚拟时钟。 */
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _ui = MutableStateFlow(WeighUiState())
    val ui: StateFlow<WeighUiState> = _ui.asStateFlow()

    private val _summary = MutableStateFlow(SummaryUiState())
    val summary: StateFlow<SummaryUiState> = _summary.asStateFlow()

    private val _ruleSheet = MutableStateFlow(RuleSheetState())
    val ruleSheet: StateFlow<RuleSheetState> = _ruleSheet.asStateFlow()

    private val _done = MutableStateFlow(DoneUiState())
    val done: StateFlow<DoneUiState> = _done.asStateFlow()

    private val _nav = MutableSharedFlow<ReceivingNav>(extraBufferCapacity = 1)
    val nav: SharedFlow<ReceivingNav> = _nav.asSharedFlow()

    private var eventClearJob: Job? = null
    private var startJob: Job? = null
    private var confirmed = false

    /** 已提交：单子已交给后端，内存里只留箱子供完成页补打；流水只读。 */
    private var submitted = false

    /** 内存里这张单存在哪份草稿：开单时登录的那个账号的。 */
    private var store: SessionStore? = null

    private val locked: Boolean get() = confirmed || submitted

    /** 上一句语音报的称重框状态（[speech]）。记在这里而不是称重页：转屏、改字号重建页面时不重说。 */
    private var said: WeighPhase? = null

    private val host = object : WeighHost {
        override suspend fun loadBootstrap(): BootstrapSnapshot {
            val b = container.fetchBootstrap()
            return BootstrapSnapshot(container.options.value, b.stdNetBySpec(), b.toCatalog().rules)
        }

        override suspend fun rules(): List<RuleViewDto> = container.catalog.catalog().rules

        override suspend fun nextBatchNo(): String = container.catalog.nextBatchNo()

        override var lastTareId: Long?
            get() = container.lastTareId
            set(value) { container.lastTareId = value }
    }

    /** 秤这一侧：Session、状态机、秤连接与皮重下发（F1-3）。 */
    private val ctl = WeighController(
        scope = viewModelScope,
        scale = container.scale,
        host = host,
        isLocked = { locked },
        onChange = { publish() },
        onOutcome = { applyOutcome(it) },
        now = clock,
    )

    private var session: Session?
        get() = ctl.session
        set(value) { ctl.session = value }

    private val machine: WeighingMachine? get() = ctl.machine

    val printQueue = PrintQueue(
        printer = container.printer,
        scope = viewModelScope,
        options = { container.options.value },
        session = { session },
        updateSession = { transform ->
            session = session?.let(transform)
            persist()
            publish()
        },
    )

    init {
        // 打印队列与打印机状态变了就刷新界面：补打按钮看的是打印机此刻的状态
        viewModelScope.launch { printQueue.job.collect { publishIfActive() } }
        viewModelScope.launch { printQueue.preview.collect { publishIfActive() } }
        viewModelScope.launch { printQueue.lastError.collect { publishIfActive() } }
        viewModelScope.launch { container.printer.linkStatus.collect { publishIfActive() } }
        viewModelScope.launch { container.printer.printerStatus.collect { publishIfActive() } }
    }

    val roundRule: RoundRule
        get() = runCatching {
            RoundRule.fromWire(container.options.value.get("round.mode"))
        }.getOrDefault(RoundRule.DEFAULT)

    /**
     * 有本地草稿时恢复；否则从建单 OrderDraft 开新单。两种都先取一次 bootstrap，成功后才建状态机；
     * 取不到时不进入可称重状态，界面给原因和“重试”（再调一次本方法）。
     */
    fun startFromDraft() {
        // 上一单已提交、只为完成页补打留着：开新单前先清掉
        if (submitted) resetAll()
        // 换了账号登录：内存里上一个账号的单不给他看，那份草稿留在本机，原账号再登录接着用
        val drafts = container.sessionStore
        if (store != null && store != drafts) resetAll(keepOrderDraft = true)
        store = drafts
        if (session != null) {
            publish()
            return
        }
        if (startJob?.isActive == true) return
        val saved = drafts.load()
        val h = container.orderDraft.header.value
        if (saved == null && !h.ready) return
        startJob = viewModelScope.launch {
            _ui.update {
                it.copy(
                    loading = true,
                    error = "",
                    farmerName = saved?.farmer?.name ?: h.farmer?.name.orEmpty(),
                    productName = saved?.product?.name ?: h.product?.name.orEmpty(),
                    specName = saved?.spec?.name ?: h.spec?.name.orEmpty(),
                    batchNo = saved?.batchNo.orEmpty(),
                    warehouseName = saved?.warehouse?.name ?: h.warehouse?.name.orEmpty(),
                )
            }
            if (!ctl.start(saved, h)) {
                _ui.update { it.copy(loading = false, ready = false, error = ctl.startError) }
                return@launch
            }
            val s = session ?: return@launch
            if (saved != null) {
                // 把表头写回 OrderDraft，便于返回建单页仍可见
                container.orderDraft.update {
                    it.copy(
                        farmer = s.farmer,
                        product = s.product,
                        spec = s.spec,
                        warehouse = s.warehouse,
                        stdNetCents = s.stdNet?.cents,
                    )
                }
            }
            _ui.update { it.copy(loading = false, error = "", ready = true) }
            persist()
            publish()
        }
    }

    fun hasBoxes(): Boolean = (session?.boxes?.isNotEmpty() == true)

    /** 称重页画 [state] 时要说的话，同一状态只给一次（FB-11）；不说是 null。 */
    fun takeSpeech(state: WeighUiState): String? =
        speech(said, state.phase, state.boxes, state.eventText)?.also { said = state.phase }

    fun editManual(seq: Int, netJin: Double) {
        if (locked || !manualEntryOn(container.options.value)) return
        val s = session ?: return
        session = s.editManual(seq, Jin.of(netJin))
        flash("第 $seq 箱已手录", ok = true)
        persist()
        publish()
        printQueue.enqueueReprint(seq)
    }

    fun addManual(netJin: Double) {
        if (locked || !manualEntryOn(container.options.value)) return
        val before = session?.boxes?.map { it.seq }.orEmpty().toSet()
        val s = session ?: return
        session = s.addManual(Jin.of(netJin), weighedAt = clock())
        flash("已手工加一箱", ok = true)
        persist()
        publish()
        val added = session?.boxes?.map { it.seq }.orEmpty().filter { it !in before }
        printQueue.enqueueNew(added)
    }

    fun deleteBox(seq: Int) {
        if (locked) return
        val s = session ?: return
        session = s.delete(seq)
        flash("已删除", ok = true)
        persist()
        publish()
        // 后面的箱序号前移，已贴出去的旧标签作废；序号变了的箱已清打印标记，逐箱模式下重打
        printQueue.enqueueRenumbered()
    }

    fun regroup(seq: Int, k: Int) {
        if (locked) return
        val s = session ?: return
        if (!s.canRegroup(seq)) return
        session = s.regroup(seq, k)
        flash("已改成 $k 箱", ok = true)
        persist()
        publish()
        printQueue.enqueueRenumbered()
    }

    fun reprintUnprinted() = printQueue.reprintUnprinted()

    fun reprintOne(seq: Int) = printQueue.reprintOne(seq)

    /**
     * 适配走查：灌入 [count] 箱（默认 100），不入打印队列，避免 Fake 打满。
     * 对照原型「最坏 + 100 箱」。
     */
    fun seedAdaptBoxes(count: Int = AdaptFixtures.STRESS_BOX_COUNT) {
        var s = session ?: return
        if (count <= s.boxes.size) return
        val need = count - s.boxes.size
        repeat(need) { i ->
            s = s.addManual(Jin.of(AdaptFixtures.netJinForIndex(s.boxes.size + i)), weighedAt = clock())
        }
        session = s
        persist()
        publish()
        flash("已灌入 ${session?.boxes?.size ?: count} 箱（适配）", ok = true)
    }

    /** 适配走查：把当前农户名换成最坏长名，不截断展示。 */
    fun applyWorstFarmerName() {
        val s = session ?: return
        session = s.copy(farmer = Pick(s.farmer.id, AdaptFixtures.WORST_FARMER_NAME))
        persist()
        publish()
        _summary.update { it.copy(farmerName = AdaptFixtures.WORST_FARMER_NAME) }
        flash("已套用最坏户名", ok = true)
    }

    /** 确认计量完毕：完成后一次打印入队，拉计价，进汇总页（APP-08）。 */
    fun onConfirmWeighing() {
        if (session?.boxes.isNullOrEmpty()) return
        confirmed = true
        // 锁定流水：此后秤上的动静不记箱；解锁后须重新见到空秤才记
        machine?.resetScale()
        printQueue.enqueueAfterConfirm()
        viewModelScope.launch {
            refreshQuote(resetM0Retried = true)
            _nav.emit(ReceivingNav.ToSummary)
        }
    }

    /**
     * 重新登录后直接回汇总页：内存里有 [drafts] 这个账号确认计量完毕、还没提交的单
     * （确认后或提交时登录失效，APP-10）。换了账号不回，那是别人的单。
     */
    fun resumesOnSummary(drafts: SessionStore): Boolean = confirmed && session != null && store == drafts

    /** 返回计量：解锁流水继续称（原型 `back`）。 */
    fun backToWeigh() {
        confirmed = false
        machine?.resetScale()
        viewModelScope.launch { _nav.emit(ReceivingNav.BackToWeigh) }
    }

    /** 提交单据（APP-10）。失败保留流水；登录失效由 MainActivity 回登录，草稿不丢。 */
    fun submitOrder() {
        val s = session ?: return
        if (submitted || _summary.value.submitting) return
        val q = _summary.value.quote
        if (!_summary.value.canSubmit) return
        val ruleId = s.rule?.id ?: return
        viewModelScope.launch {
            _summary.update { it.copy(submitting = true, submitError = false, error = "") }
            try {
                val groups = s.boxes.groupingBy { it.group }.eachCount()
                val submitted = container.orders.submit(
                    SubmitRequest(
                        batchNo = s.batchNo,
                        vendorId = s.farmer.id,
                        ruleId = ruleId,
                        warehouseId = s.warehouse.id,
                        boxes = s.boxes.map { b ->
                            SubmitBoxRequest(
                                seq = b.seq,
                                netJin = b.net.toDouble(),
                                grossJin = b.gross?.toDouble(),
                                tareJin = b.tare.toDouble(),
                                tareName = b.tareName.ifBlank { null },
                                groupNo = b.group,
                                groupK = groups[b.group],
                                manual = b.manual,
                                rawJin = b.raw?.toDouble(),
                                printed = b.printed,
                                weighedAt = b.weighedAt?.let(::beijingTime),
                            )
                        },
                    ),
                )
                finishSubmit(s, submitted, q)
            } catch (e: Throwable) {
                _summary.update {
                    it.copy(
                        submitting = false,
                        submitError = true,
                        error = e.userMessage().ifBlank { "提交失败：连不上服务器" },
                    )
                }
            }
        }
    }

    /** 再收一单：清完成态，回建单页。 */
    fun again() {
        val readyAt = _done.value.readyAgainAt
        if (clock() < readyAt) return
        if (printQueue.job.value != null) return // 标签还在打，打完再收一单
        store?.clear()
        resetAll()
        viewModelScope.launch { _nav.emit(ReceivingNav.ToCreate) }
    }

    /** 清空内存里的整张单（含提交后留着补打的箱）与打印队列，回到没有单的状态。 */
    private fun resetAll(keepOrderDraft: Boolean = false) {
        printQueue.stop()
        startJob?.cancel()
        ctl.reset()
        confirmed = false
        submitted = false
        said = null
        if (!keepOrderDraft) container.orderDraft.clear()
        _ui.value = WeighUiState()
        _summary.value = SummaryUiState()
        _ruleSheet.value = RuleSheetState()
        _done.value = DoneUiState()
    }

    private fun finishSubmit(s: Session, submitted: SubmittedDto, quote: QuoteResult?) {
        val pending = submitted.submittedAmount == null && submitted.submittedPrice == null
        _done.value = DoneUiState(
            farmerName = s.farmer.name,
            productName = s.product.name,
            specName = s.spec.name,
            batchNo = submitted.batchNo ?: s.batchNo,
            boxCount = submitted.boxCount.takeIf { it > 0 } ?: s.boxes.size,
            totalNetJin = submitted.totalNetJin ?: quote?.totalJin,
            avgJin = submitted.avgJin ?: quote?.avgJin,
            unitPrice = submitted.submittedPrice ?: quote?.unitPrice,
            amount = submitted.submittedAmount ?: quote?.amount,
            pendingPrice = pending,
            readyAgainAt = clock() + 500,
        )
        // 提交成功清草稿与建单四项。内存里的箱留着、打印队列不停：没打完的接着打，
        // 完成页还能补打（APP-07；附录 C 第 17 条：提交后的补打不回写后端）。流水从此只读。
        store?.clear()
        container.orderDraft.clear()
        ctl.detach()
        confirmed = false
        this.submitted = true
        _summary.update { it.copy(submitting = false, submitError = false) }
        publish()
        viewModelScope.launch { _nav.emit(ReceivingNav.ToDone) }
    }

    /** 重新拉当日基准价再计价（原型 `refreshM0`）。 */
    fun refreshBasePrice() {
        viewModelScope.launch {
            _summary.update { it.copy(refreshing = true, error = "") }
            refreshQuote(resetM0Retried = false)
            val stillMissing = _summary.value.quote?.noBasePrice == true
            _summary.update { it.copy(refreshing = false, m0Retried = stillMissing) }
        }
    }

    /** 规则弹层改绑或改系数后重算。 */
    fun reloadQuote() {
        viewModelScope.launch { refreshQuote(resetM0Retried = false) }
    }

    /** 规则弹层每打开一次加一。取数、取包装箱、保存的结果只落到发出它的那一次，关掉再开时上一次晚到的不算。 */
    private var sheetOpens = 0

    /** 打开规则弹层（或没取到时重试）：取这条规则此刻在服务器上的样子、同商品规格的候选与本单收购价。 */
    fun loadRuleSheet() {
        val n = ++sheetOpens
        viewModelScope.launch { refreshRuleSheet(n) }
    }

    fun toggleChangeRule() {
        _ruleSheet.update { it.copy(changing = !it.changing, error = "") }
    }

    /** 每斤尾差加减 0.1 元。按十进制加，电脑上设的四位小数不被舍掉；不减到负数，整数不超过 4 位（同后端）。 */
    fun stepCoef(up: Boolean) {
        val st = _ruleSheet.value
        val cur = st.coef ?: return
        if (st.rule == null || st.busy || (up && !st.coefCanRise)) return
        val step = RuleSheetState.COEF_STEP
        val next = if (up) cur + step else (cur - step).max(BigDecimal.ZERO)
        _ruleSheet.update { it.copy(draft = it.draft.copy(coef = next), error = "") }
        viewModelScope.launch { previewTrial() }
    }

    /** 每箱损耗 ±0.5 斤一步，可以减到负数（正数加、负数减）。 */
    fun adjustDraftLoss(delta: Double) {
        val st = _ruleSheet.value
        if (st.rule == null || st.busy) return
        val next = ((st.loss + delta) * 100).roundToInt() / 100.0
        _ruleSheet.update { it.copy(draft = it.draft.copy(loss = next), error = "") }
        viewModelScope.launch { previewTrial() }
    }

    /** 包装箱一行的“换”：列表收着就去取（没取到时再点就是重取），开着就收起。 */
    fun toggleBoxes() {
        val st = _ruleSheet.value
        if (st.rule == null || st.busy) return
        when (st.boxes) {
            BoxList.Loading -> return
            is BoxList.Open -> {
                _ruleSheet.update { it.copy(boxes = BoxList.Closed) }
                return
            }
            else -> Unit
        }
        val n = sheetOpens
        _ruleSheet.update { it.copy(boxes = BoxList.Loading) }
        viewModelScope.launch {
            val got = try {
                BoxList.Open(container.catalog.boxes())
            } catch (e: Throwable) {
                BoxList.Failed(e.userMessage())
            }
            if (n == sheetOpens) _ruleSheet.update { if (it.boxes == BoxList.Loading) it.copy(boxes = got) else it }
        }
    }

    /** 选了一个包装箱：记在草稿里，保存才落到规则；选回原来的就是没换。保存中不能换。 */
    fun pickBox(box: TareBoxDto) {
        _ruleSheet.update {
            if (it.busy) return@update it
            it.copy(draft = it.draft.copy(box = box.takeIf { b -> b.id != it.rule?.tareBoxId }), boxes = BoxList.Closed, error = "")
        }
    }

    /** 今日行情输入框里的字变了；和弹层上该是的字一样就不算改。这张单不按今日行情计价时没有这一栏。 */
    fun onRulePriceInput(text: String) {
        _ruleSheet.update {
            if (!it.pricedToday || it.priceText == text) it else it.copy(draft = it.draft.copy(price = text), error = "")
        }
    }

    /** “改回跟随基准价”：清空今日行情。 */
    fun followBasePrice() = onRulePriceInput("")

    /** 还原：丢掉没保存的改动。 */
    fun revertRuleDraft() {
        _ruleSheet.update { it.copy(draft = RuleDraft(), boxes = BoxList.Closed, error = "") }
    }

    /**
     * 保存到规则（FB-4），只发改了的。先 `PUT /rules/{id}`（包装箱、每斤尾差、每箱损耗一次存），存上了再 `PUT /rules/{id}/price`
     * （不带日期，服务器按它的当日），与 Web 规则抽屉同序。每一步存上，弹层就换成服务器回的值、清掉那几项的草稿：
     * 规则没存上就不发价，草稿都留着，弹层写服务器的原话；规则存上、价没存上，写明“规则已保存，今日行情没存上”和原话，
     * 价的草稿留着，再点保存只发价。规则换了包装箱，这一单之后称的箱按新皮重（[useRuleBox]）。
     * 服务器回的规则已停用或换了商品规格（编辑途中电脑上改的），这张单就用不了它：弹层同打开时一样只能换一条，
     * 它的包装箱不下发成本单皮重，今日行情也不再发。保存中包装箱列表收起，各项都不能改。
     * 最后重取本单收购价，回来前弹层写“重算中”；取不到只是汇总页报错、弹层不写价，不算没存上。
     */
    fun saveRule() {
        val st = _ruleSheet.value
        val rule = st.rule ?: return
        val save = st.save ?: return
        if (st.busy || save.price is RulePriceEntry.Bad) return
        val n = sheetOpens
        val sheet = { f: (RuleSheetState) -> RuleSheetState -> if (n == sheetOpens) _ruleSheet.update(f) }
        sheet { it.copy(busy = true, error = "", boxes = BoxList.Closed) }
        viewModelScope.launch {
            val saved = save.patch?.let { patch ->
                try {
                    container.catalog.updateRule(rule.id, patch)
                } catch (e: Throwable) {
                    sheet { it.copy(busy = false, error = e.userMessage()) }
                    return@launch
                }
            }
            var error = ""
            if (saved != null && session?.let { saved.fits(it) } != true) {
                sheet { it.copy(rule = null, draft = RuleDraft(), changing = true) }
            } else {
                if (saved != null) {
                    sheet { it.copy(rule = saved, draft = it.draft.copy(box = null, coef = null, loss = null)) }
                    if (saved.tareBoxId != rule.tareBoxId) useRuleBox(saved)
                }
                save.price?.let { entry ->
                    try {
                        val day = container.catalog.setRulePrice(rule.id, (entry as? RulePriceEntry.Own)?.price)
                        sheet {
                            it.copy(rule = it.rule?.copy(basePrice = day.basePrice, ownPrice = day.ownPrice), draft = it.draft.copy(price = null))
                        }
                    } catch (e: Throwable) {
                        error = if (save.patch != null) "规则已保存，今日行情价没存上：${e.userMessage()}" else e.userMessage()
                    }
                }
            }
            sheet { it.copy(busy = false, error = error, unitPrice = null, repricing = true) }
            refreshQuote(resetM0Retried = false)
            sheet { it.copy(unitPrice = _summary.value.quote?.unitPrice, repricing = false) }
        }
    }

    /** 这条规则还能用于这张单：同打开弹层时列的一样，启用的、收购的、同商品规格的（`CatalogRepository.buyRules`）。 */
    private fun RuleViewDto.fits(s: Session): Boolean =
        enabled && (kind == null || kind.equals("BUY", ignoreCase = true)) && productId == s.product.id && specId == s.spec.id

    /**
     * 这一单的规则换了包装箱（FB-4）：之后称的箱按新包装箱的皮重，已称的箱保留当时的皮重和净重（0.2.2-1.1），
     * 新皮重下发到秤、写进草稿，恢复草稿时用的就是它。还没有皮重或还没记箱时同换规则（[WeighController.followRuleTare]）；
     * 记过箱时同称重页换皮重（[WeighController.chooseTare]）：FB-3 的“记过箱不跟着规则换”说的是后台改了规则，这里是磅秤员当面改的。
     */
    private suspend fun useRuleBox(saved: RuleViewDto) {
        val s = session ?: return
        if (s.rule?.id != saved.id) return
        val tare = saved.boxTare() ?: return
        if (s.tareCanFollowRule()) ctl.followRuleTare(tare) else ctl.chooseTare(tare, null)
        persist()
        publish()
    }

    /**
     * 这张单换成另一条规则（同商品规格）：只改草稿里的规则，提交时带上。
     * 还没有皮重或还没记箱时，皮重换成新规则的包装箱（称重页缺包装箱时“换规则”走这里，手工加过箱也一样）；
     * 有皮重又记过箱的单皮重不动（见 [WeighController.followRuleTare]）。
     */
    fun chooseRule(ruleId: Long) {
        val s = session ?: return
        if (_ruleSheet.value.busy) return
        val r = _ruleSheet.value.candidates.firstOrNull { it.rule.id == ruleId }?.rule ?: return
        session = s.copy(rule = Pick(r.id, r.name))
        persist()
        val n = ++sheetOpens
        viewModelScope.launch {
            _ruleSheet.update { it.copy(busy = true, error = "") }
            ctl.followRuleTare(r.boxTare())
            persist()
            publish()
            refreshQuote(resetM0Retried = false)
            refreshRuleSheet(n)
        }
    }

    /**
     * 按草稿里改了的每斤尾差、每箱损耗试算本单收购价；弹层关了又开、或草稿又改了的，这个结果不要。
     * 试算失败写“—”，不挡保存，保存时再报错。
     */
    private suspend fun previewTrial() {
        val s = session ?: return
        val patch = _ruleSheet.value.save?.patch ?: return
        if (patch.coef == null && patch.lossJin == null) return
        val req = quoteRequestOf(s, trialCoef = patch.coef, trialLossJin = patch.lossJin) ?: return
        val n = sheetOpens
        val unit = try {
            container.orders.quote(req).unitPrice
        } catch (_: Throwable) {
            null
        }
        _ruleSheet.update { st ->
            val now = st.save?.patch
            if (n == sheetOpens && now != null && now.coef == patch.coef && now.lossJin == patch.lossJin) {
                st.copy(trial = TrialQuote(patch.coef, patch.lossJin, unit))
            } else {
                st
            }
        }
    }

    private suspend fun refreshRuleSheet(n: Int) {
        val s = session ?: return
        val boundId = s.rule?.id
        _ruleSheet.value = RuleSheetState(
            loading = true,
            productName = s.product.name,
            specName = s.spec.name,
            boundRuleId = boundId,
            boundRuleName = s.rule?.name,
            // 规则没有包装箱（称重页缺包装箱时点“更换规则”进来）：直接列出可换的规则
            changing = s.tare == null,
        )
        try {
            if (_summary.value.quote == null) {
                refreshQuote(resetM0Retried = false)
            }
            val quote = _summary.value.quote
            // 服务器当日（不用手机日期）：批次是这一天的单才按今日行情计价；批次号读不出日期时计价预览不带日期，服务器也按当日算
            val today = container.catalog.catalog().date
            val day = BatchNo.dateOf(s.batchNo)
            // 只列同商品规格的规则：换了规则也不动已称的箱与标准净含量
            val rules = container.catalog.buyRules(s.product.id, s.spec.id)
            val bound = rules.firstOrNull { it.id == boundId }
            val priced = rules.filter { it.id != boundId }.map { r ->
                val unit = runCatching {
                    quoteRequestOf(s, ruleId = r.id)?.let { container.orders.quote(it).unitPrice }
                }.getOrNull()
                RuleCandidate(r, unit)
            }
            if (n != sheetOpens) return
            _ruleSheet.update {
                it.copy(
                    loading = false,
                    standardNetJin = quote?.standardNetJin,
                    rule = bound,
                    boundRuleName = bound?.name ?: quote?.ruleName ?: s.rule?.name,
                    unitPrice = quote?.unitPrice,
                    pricedToday = today != null && (day == null || day == today.toString()),
                    candidates = priced,
                    // 规则已不在可选的里（停用了或改了规格）：不能改，直接列出可换的
                    changing = boundId != null && (it.changing || bound == null),
                )
            }
        } catch (e: Throwable) {
            if (n == sheetOpens) _ruleSheet.update { it.copy(loading = false, loadError = e.userMessage()) }
        }
    }

    private suspend fun refreshQuote(resetM0Retried: Boolean) {
        val s = session ?: return
        val allow = container.options.value.get("submit.without-price").equals("allow", ignoreCase = true)
        _summary.update {
            it.copy(
                loading = true,
                error = "",
                submitError = false,
                allowWithoutPrice = allow,
                m0Retried = if (resetM0Retried) false else it.m0Retried,
                farmerName = s.farmer.name,
                batchNo = s.batchNo,
                warehouseName = s.warehouse.name,
                productName = s.product.name,
                specName = s.spec.name,
                unprinted = printQueue.unprintedCount(),
                printEnabled = printQueue.enabled(),
                printError = printQueue.lastError.value,
                printBlock = printBlock(),
                printJob = printQueue.job.value,
            )
        }
        try {
            // 改版前的草稿没有规则：不调后端，直接按“没选规则”显示，主按钮去选规则
            val req = quoteRequestOf(s)
            val quote = if (req == null) {
                QuoteResult(boxCount = s.boxes.size, issues = listOf("NO_RULE"))
            } else {
                container.orders.quote(req)
            }
            _summary.update {
                it.copy(
                    loading = false,
                    quote = quote,
                    unprinted = printQueue.unprintedCount(),
                    printEnabled = printQueue.enabled(),
                    printError = printQueue.lastError.value,
                    printBlock = printBlock(),
                    printJob = printQueue.job.value,
                )
            }
        } catch (e: Throwable) {
            _summary.update {
                it.copy(loading = false, error = e.userMessage(), quote = null)
            }
        }
    }

    fun canRegroup(seq: Int): Boolean = session?.canRegroup(seq) == true

    fun box(seq: Int): Box? = try {
        session?.box(seq)
    } catch (_: Throwable) {
        null
    }

    fun groupOf(seq: Int): List<Box> {
        val s = session ?: return emptyList()
        val g = try {
            s.box(seq).group
        } catch (_: Throwable) {
            return emptyList()
        }
        return s.boxes.filter { it.group == g }
    }

    /**
     * 离开称重页（返回键、左上角返回）。对照原型 `leave`：
     * 0 箱等同没有单：清掉内存里的单和本地草稿（不弹确认），建单页四项原样保留、仍可改，
     * 再次“开始收蛋”按建单页当时的四项新开一单（批次号可能跳一个）；
     * 有箱时不动任何东西，返回 [LeaveWeigh.NeedConfirm]，由界面问“放弃这一单 / 继续称”。
     */
    fun leaveWeigh(): LeaveWeigh {
        if (hasBoxes()) return LeaveWeigh.NeedConfirm
        store?.clear()
        resetAll(keepOrderDraft = true)
        return LeaveWeigh.Left
    }

    /** 放弃整单：清草稿与内存，回到建单。 */
    fun abandon() {
        printQueue.stop()
        store?.clear()
        clear()
    }

    /** 皮重行的“称空箱”：露出或收起「记为皮重」。 */
    fun toggleEmptyBox() {
        _ui.update { it.copy(emptyBoxOpen = !it.emptyBoxOpen) }
    }

    /** 皮重没下发成功时，“重新设皮重”直达：用已选的皮重重发，不用重新挑。 */
    fun retryTare() {
        viewModelScope.launch {
            ctl.retryTare()
            publish()
        }
    }

    /**
     * 称重皮（v7 `APP-04`）：秤上是一只空箱且读数稳定时，按台面读数去皮，皮重名记“空箱”。
     * 走 [WeighController.chooseTare]：`scale.tare-by = scale` 时下发到秤，下发失败不记；条件不满足时什么也不做。
     */
    fun weighEmptyBox() {
        if (locked) return
        val st = emptyBoxState()
        val platform = st.platform
        if (!st.available || platform == null) return
        viewModelScope.launch {
            ctl.chooseTare(EmptyBoxTare.tareOf(platform), null)
            // 空箱没有热键 id；上一单标记不留在别的箱上
            container.lastTareId = null
            _ui.update { it.copy(emptyBoxOpen = false) }
            persist()
            publish()
        }
    }

    private fun emptyBoxState() = EmptyBoxState(
        connected = container.scale.linkStatus.value == LinkStatus.CONNECTED,
        platform = machine?.platformNow,
        stable = machine?.isStable == true,
    )

    fun pressRecord() {
        if (locked) return
        applyOutcome(machine?.press())
        publish()
    }

    fun chooseK(k: Int) {
        if (locked) return
        applyOutcome(machine?.choose(k))
        publish()
    }

    fun startReweigh(seq: Int) {
        if (locked) return
        machine?.startReweigh(seq)
        flash("重称第 $seq 箱", ok = true)
        publish()
    }

    fun cancelReweigh() {
        machine?.cancelReweigh()
        publish()
    }

    fun clear() = resetAll()

    private fun applyOutcome(outcome: WeighOutcome?) {
        if (outcome == null || locked) return
        val beforeSeqs = session?.boxes?.map { it.seq }.orEmpty().toSet()
        val s = session ?: return
        session = s.apply(outcome, weighedAt = clock())
        persist()
        val text = when (outcome) {
            is WeighOutcome.Recorded -> {
                val added = session?.boxes?.map { it.seq }.orEmpty().filter { it !in beforeSeqs }
                printQueue.enqueueNew(added)
                val k = outcome.weighing.k
                if (k > 1) "已记录 $k 箱" else "已记录"
            }
            is WeighOutcome.Replaced -> {
                printQueue.enqueueReprint(outcome.seq)
                "第 ${outcome.seq} 箱已重称"
            }
        }
        flash(text, ok = true)
    }

    private fun persist() {
        session?.let { store?.save(it) }
    }

    private fun flash(text: String, ok: Boolean) {
        _ui.update { it.copy(eventText = text, eventOk = ok) }
        eventClearJob?.cancel()
        eventClearJob = viewModelScope.launch {
            delay(1600)
            _ui.update { it.copy(eventText = "") }
        }
    }

    private fun publish() {
        _ui.update {
            it.withScaleSide(ctl, container.scale.linkStatus.value == LinkStatus.CONNECTED).copy(
                emptyBox = emptyBoxState(),
                printEnabled = printQueue.enabled(),
                printJob = printQueue.job.value,
                unprinted = printQueue.unprintedCount(),
                printError = printQueue.lastError.value,
                printBlock = printBlock(),
                labelPreview = printQueue.preview.value?.text.orEmpty(),
                printPerBox = printQueue.timingPerBox(),
                locked = locked,
                manualEntry = manualEntryOn(container.options.value),
                voice = container.options.value.get("feedback.voice") != "off",
            )
        }
        if (confirmed) {
            _summary.update {
                it.copy(
                    unprinted = printQueue.unprintedCount(),
                    printEnabled = printQueue.enabled(),
                    printError = printQueue.lastError.value,
                    printBlock = printBlock(),
                    printJob = printQueue.job.value,
                )
            }
        }
        if (submitted) {
            _done.update {
                it.copy(
                    unprinted = printQueue.unprintedCount(),
                    printEnabled = printQueue.enabled(),
                    printError = printQueue.lastError.value,
                    printBlock = printBlock(),
                    printJob = printQueue.job.value,
                )
            }
        }
    }

    private fun publishIfActive() {
        if (session != null) publish()
    }

    /** 打印机此刻挡在哪；不用打印或没有未打印的箱就不挡。 */
    private fun printBlock(): String =
        if (printQueue.enabled()) printQueue.blocker().orEmpty() else ""

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ReceivingViewModel(container) as T
    }
}
