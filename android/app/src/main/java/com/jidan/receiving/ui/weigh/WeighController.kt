package com.jidan.receiving.ui.weigh

import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.ScaleReading
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.StableBy
import com.jidan.receiving.core.Tare
import com.jidan.receiving.core.TareBy
import com.jidan.receiving.core.WeighOptions
import com.jidan.receiving.core.WeighOutcome
import com.jidan.receiving.core.WeighingMachine
import com.jidan.receiving.data.AppOptions
import com.jidan.receiving.data.OrderHeader
import com.jidan.receiving.data.RuleViewDto
import com.jidan.receiving.data.TareDto
import com.jidan.receiving.data.boxTare
import com.jidan.receiving.data.userMessage
import com.jidan.receiving.device.DeviceScaleReading
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.device.Scale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** 一次 bootstrap 取回的东西：已生效的选项，各规格的标准净含量 W0（斤），启用的收购规则（带它此刻引用的包装箱与皮重）。 */
data class BootstrapSnapshot(
    val options: AppOptions,
    val stdNetJinBySpec: Map<Long, Double> = emptyMap(),
    val rules: List<RuleViewDto> = emptyList(),
)

/** 称重控制器要用的外部能力；`:app` 用 [com.jidan.receiving.AppContainer] 实现，单测用假的。 */
interface WeighHost {
    /** 取 `GET /app/bootstrap` 并让新选项生效；失败抛出。 */
    suspend fun loadBootstrap(): BootstrapSnapshot

    /** 服务器上此刻启用的收购规则，带它引用的包装箱与皮重；不动选项（选项下一次建单生效）。失败抛出。 */
    suspend fun rules(): List<RuleViewDto>

    suspend fun nextBatchNo(): String

    /** 皮重热键。0.2.2-2.1 起称重页不再列热键，这里不再调用。 */
    suspend fun tares(): List<TareDto> = emptyList()

    var lastTareId: Long?
}

/**
 * 这一单的皮重还没定下来，可以跟着规则换：还没有皮重，或者还没记箱。
 * 没有皮重时状态机锁着，流水里只可能有手工加的箱（皮重 0、净重人录），换上包装箱不影响它们（0.2.2-2.1）；
 * 有皮重又记过箱时不换，已称的箱和之后的箱用同一个皮重（FB-3）。
 */
internal fun Session.tareCanFollowRule(): Boolean = tare == null || boxes.isEmpty()

/**
 * 秤里的皮重对上这一单没有，称重页皮重行右边的标记（FB-5）。
 * 这一单有皮重时说的是把它下发到秤，还没有皮重时说的是清掉秤里上一单留下的皮重。
 */
sealed interface TareSync {
    /** `scale.tare-by = app`：皮重由 APP 扣，不下发。 */
    data object ByApp : TareSync

    /** 秤没连着，连上就下发。 */
    data object Pending : TareSync

    /** 正在下发。 */
    data object Sending : TareSync

    /** 秤已收到。 */
    data object Sent : TareSync

    /** 秤没接受；[reason] 写给磅秤员，界面按钮直达重试。 */
    data class Failed(val reason: String) : TareSync
}

/**
 * 称重这一单的“秤这一侧”（开发规格 9.2、9.4）：[Session]、[WeighingMachine]、秤的连接与皮重。
 * 不依赖 Android，ViewModel 只管界面、草稿落盘与打印。
 *
 * - 开始（新建单或恢复草稿）先取一次 bootstrap，成功后才建状态机：选项下一次建单生效（4.4）。
 *   取不到、或取不到 W0，都不进入可称重状态，由 [startError] 说明原因，界面给“重试”。不做本地缓存，也没有默认 W0。
 * - `scale.tare-by = scale` 时，每次秤转为已连接且有皮重都重新下发；下发失败则状态机保持未设皮重，
 *   [tareSync] 是 [TareSync.Failed]，界面按钮直达 [retryTare]。
 * - 皮重还能跟着规则换（[tareCanFollowRule]）、且仍是规则的包装箱时（新开的单，或恢复的草稿），开始称重按 bootstrap 里这条规则此刻的包装箱与皮重；
 *   之后秤每次重新连上，先下发手上的皮重，再取规则，皮重变了再下发一次（FB-5）。
 *   规则没有包装箱时这一单就没有皮重，状态机锁着不记箱，称重页挡住称重（0.2.2-2.1）；之后换规则、恢复草稿或重连时规则有了包装箱，
 *   就换上它，手工加过箱也一样。
 * - `scale.tare-by = scale` 且这一单还没有皮重时，秤里可能还留着上一单下发的数字皮：开始称重与每次转为已连接
 *   都先 `clearTare()`，清成功前读数不喂给状态机（否则“记为皮重”按的是已被旧皮重扣过的读数）。
 *   清失败同样是 [TareSync.Failed]，[retryTare] 重试清皮。`scale.tare-by = app` 时不调（9.3 契约）。
 * - 负零点（0.2.2-2.3，[WeighingMachine.negativeZero]）：秤的每个读数都给状态机看，皮重没确认到秤上时也看。
 *   下发皮重前先看秤此刻的读数，是负零点就不下发；称重中出现时皮重标为待下发、不记箱；消除后重新下发，流程恢复。
 */
class WeighController(
    private val scope: CoroutineScope,
    private val scale: Scale,
    private val host: WeighHost,
    private val isLocked: () -> Boolean,
    private val onChange: () -> Unit,
    private val onOutcome: (WeighOutcome) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val tickMs: Long = 100,
) {
    var session: Session? = null

    var machine: WeighingMachine? = null
        private set

    /** 这一单用的称重选项：开始时取到的，不随之后的 bootstrap 变。 */
    var options: WeighOptions = WeighOptions()
        private set

    /** 进入称重失败的原因；空串是没有失败。 */
    var startError: String = ""
        private set

    /** 当前这条连接上，秤收到 [wantedTare] 没有（还没有皮重时：清掉上一单的皮重没有）。 */
    var tareSync: TareSync = TareSync.Pending
        private set

    var scaleLost: Boolean = false
        private set

    private var wantedTare: Tare? = null

    /** 皮重是所选规则的包装箱（规则没有包装箱时就是没有皮重），磅秤员没在称重页称空箱：秤每次连上都按规则此刻的包装箱与皮重下发。 */
    private var followRule = false

    private val tareLock = Mutex()
    private var jobs: List<Job> = emptyList()

    private class StartFailure(message: String) : Exception(message)

    /**
     * 取 bootstrap、定 W0、建状态机、开始听秤。[restore] 非空是恢复草稿，否则按 [header] 开新单。
     * 成功返回 true；失败返回 false，原因在 [startError]，此时没有状态机，也不听秤。
     */
    suspend fun start(restore: Session?, header: OrderHeader): Boolean {
        startError = ""
        try {
            val boot = host.loadBootstrap()
            val opts = boot.options.weighOptions()
            // 新开一单的皮重取这条规则此刻引用的包装箱：建单页取到规则后，管理员可能在 Web 改了包装箱的皮重。
            // 规则刚停用、这次 bootstrap 里没有它时，用建单页带来的
            val rule = boot.rules.firstOrNull { it.id == (restore?.rule ?: header.rule)?.id }
            val tare = if (rule != null) rule.boxTare() else header.tare
            val tareId = if (rule != null) rule.tareBoxId else header.tareId
            val s = if (restore != null) {
                // 已称的箱保留当时的皮重和净重（0.2.2-1.1）；皮重还能跟着规则换、且是规则的包装箱（或还没有皮重）时，
                // 同新单一样取它此刻的包装箱（FB-5）。称空箱得来的皮重名字对不上，不换
                val fresh = rule?.boxTare()
                val followsRule = rule != null && restore.tareCanFollowRule() &&
                    (restore.tare == null || restore.tare?.name == fresh?.name)
                restore.copy(
                    stdNet = restore.stdNet ?: boot.stdNetOf(restore.spec),
                    tare = if (followsRule) fresh else restore.tare,
                )
            } else {
                val farmer = header.farmer
                val product = header.product
                val spec = header.spec
                val warehouse = header.warehouse
                if (farmer == null || product == null || spec == null || warehouse == null) {
                    throw StartFailure("建单信息不全")
                }
                val w0 = header.stdNetCents?.let(::Jin) ?: boot.stdNetOf(spec)
                Session(
                    batchNo = host.nextBatchNo(),
                    farmer = farmer,
                    product = product,
                    spec = spec,
                    warehouse = warehouse,
                    stdNet = w0,
                    rule = header.rule,
                    tare = tare,
                )
                // 不套用上一单的皮重（v7 APP-04）；皮重取自这一单选的规则打包的包装箱，规则没设包装箱时挡住称重（0.2.2-2.1）
            }
            unbind()
            session = s
            options = opts
            tareSync = unsent()
            scaleLost = false
            wantedTare = s.tare
            // 皮重取自规则时名字对得上（规则没有包装箱时两边都是 null）；恢复的草稿里称空箱得来的皮重对不上
            followRule = rule != null && s.tare?.name == rule.tareName
            if (restore == null && tareId != null) host.lastTareId = tareId
            val m = WeighingMachine(opts, s.stdNet!!)
            machine = m
            // 秤已连上且要下发皮重时，等 bind 里看到“已连接”再下发；否则先放着，连上时会再发
            val viaScale = opts.tareBy == TareBy.SCALE
            if (!viaScale || scale.linkStatus.value != LinkStatus.CONNECTED) {
                s.tare?.let { m.setTare(it) }
            }
            bind()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            startError = if (e is StartFailure) e.message.orEmpty() else e.userMessage()
            return false
        }
    }

    /** 称空箱得来的皮重。记下想要的皮重，`scale.tare-by = scale` 且秤已连接时立刻下发；之后秤重连不再按规则换掉它。 */
    suspend fun chooseTare(t: Tare, id: Long?) {
        wantedTare = t
        followRule = false
        session = session?.withTare(t)
        if (id != null) host.lastTareId = id
        pushTare()
    }

    /**
     * 这一单换了规则，[t] 是新规则的包装箱。皮重还能跟着规则换时（[tareCanFollowRule]）换上它，之后秤重连时跟着新规则走；
     * 新规则也没有包装箱时这一单就没有皮重，状态机锁着不记箱，秤里的旧皮重清掉。皮重已定下来时不动（FB-3）。
     */
    suspend fun followRuleTare(t: Tare?) {
        if (session?.tareCanFollowRule() != true) return
        wantedTare = t
        followRule = true
        session = session?.withTare(t)
        pushTare()
    }

    /** 皮重下发失败后重发（界面“重新设皮重”按钮）。 */
    suspend fun retryTare() {
        pushTare()
    }

    /** 停止听秤，留下 [session]（提交后完成页还要补打）。 */
    fun detach() {
        unbind()
        machine = null
        wantedTare = null
        followRule = false
        tareSync = TareSync.Pending
    }

    /** 回到没有单的状态。 */
    fun reset() {
        detach()
        session = null
        startError = ""
        scaleLost = false
    }

    private fun BootstrapSnapshot.stdNetOf(spec: Pick): Jin {
        val jin = stdNetJinBySpec[spec.id]
            ?: throw StartFailure("取不到规格「${spec.name}」的标准净含量，没法识别箱数")
        return Jin.of(jin)
    }

    /** 这一单还没有皮重、皮重由秤负责：秤里可能留着上一单的数字皮，要先清掉。 */
    private fun needsClear(): Boolean = options.tareBy == TareBy.SCALE && wantedTare == null

    /** 秤上还没有这一单的皮重时的标记；`scale.tare-by = app` 不用下发。 */
    private fun unsent(): TareSync = if (options.tareBy == TareBy.SCALE) TareSync.Pending else TareSync.ByApp

    /**
     * 秤重新连上、手上的皮重已下发之后：皮重仍跟着规则时（[followsRule]），取这条规则此刻的包装箱与皮重（管理员可能刚在 Web 改过），
     * 变了就换上再下发。取规则期间秤按手上的皮重照常称，这时记下的箱保留这个皮重，规则不再换它（0.2.2-1.1）。
     * 秤上有箱时等秤空了再换：秤若先按新皮重回调、后确认，回调在下发期间被丢掉，确认后又不补喂（见 [refeed]），箱子就记不上。
     * 取不到、规则已停用或没设包装箱时不换。
     */
    private suspend fun refreshRuleTare() {
        val id = session?.rule?.id ?: return
        if (!followsRule()) return
        val fresh = try {
            host.rules().firstOrNull { it.id == id }?.boxTare()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return
        if (fresh == wantedTare) return
        scale.readings.first { it == null || !boxOnTaringScale(it) }
        // 取规则、等秤空的这段时间里可能已记了箱，或磅秤员换了皮重
        if (!followsRule()) return
        wantedTare = fresh
        session = session?.withTare(fresh)
        pushTare()
    }

    private fun followsRule(): Boolean = followRule && session?.tareCanFollowRule() == true

    /**
     * 把 [wantedTare] 交给状态机，`scale.tare-by = scale` 且秤已连接时先下发到秤；还没有皮重时改为清掉秤里的旧皮重。
     * 状态机换皮重会扔掉手上的读数，换完由 [refeed] 补喂。秤是负零点时都先不做，消除后由 [watchingZero] 再调一次。
     */
    private suspend fun pushTare() {
        awaitFirstReading()
        tareLock.withLock {
            val m = machine ?: return
            val t = wantedTare
            if (m.checkZeroBeforeTare(scale.readings.value?.let(::reading))) {
                m.setTare(t)
                tareSync = unsent()
                onChange()
                return
            }
            if (t == null) {
                if (m.tare != null) {
                    // 换成了没有包装箱的规则：去掉状态机里原来的皮重；秤里那份由下面清掉，清掉之前读数不喂状态机
                    m.setTare(null)
                    tareSync = unsent()
                    refeed()
                }
                clearStaleTare()
                return
            }
            if (options.tareBy != TareBy.SCALE || scale.linkStatus.value != LinkStatus.CONNECTED) {
                // 不用下发，或秤没连着：先放着，秤连上时 bind 里会再下发一次
                m.setTare(t)
                tareSync = unsent()
                refeed()
                onChange()
                return
            }
            // 下发期间、下发失败后都是未设皮重：不记箱
            tareSync = TareSync.Sending
            m.setTare(null)
            onChange()
            try {
                scale.setDigitalTare(t.unit)
                m.setTare(t)
                if (m.negativeZero) {
                    // 下发途中秤报了负零点：这份皮重扣在跑偏的零点上，去皮状态下又看不出消除没有，先清掉，消除后重发
                    tareSync = unsent()
                    scale.clearTare()
                } else {
                    tareSync = TareSync.Sent
                    refeed()
                }
            } catch (e: TimeoutCancellationException) {
                tareSync = TareSync.Failed("秤没有响应")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                tareSync = TareSync.Failed(e.message?.takeIf { it.isNotBlank() } ?: "秤没有接受皮重")
            }
            onChange()
        }
    }

    /**
     * 清掉秤里上一单留下的皮重（同一台秤连着收第二单，秤里仍是上一单下发的数字皮）。
     * 成功前读数不喂状态机；成功后把秤此刻的读数补喂一次，因为清皮若没让读数变化，秤不会再回调。
     * 在 [tareLock] 里调用。
     */
    private suspend fun clearStaleTare() {
        if (!needsClear() || scale.linkStatus.value != LinkStatus.CONNECTED) return
        tareSync = TareSync.Sending
        try {
            scale.clearTare()
            tareSync = TareSync.Sent
            scale.readings.value?.let(::feed)
        } catch (e: TimeoutCancellationException) {
            tareSync = TareSync.Failed("秤没有响应")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            tareSync = TareSync.Failed(e.message?.takeIf { it.isNotBlank() } ?: "秤没有清掉上一单的皮重")
        }
        onChange()
    }

    /**
     * 换皮重后把秤此刻的读数补喂一次：状态机换皮重时扔掉了读数，秤的读数不变就不会再回调，空秤会一直停在“读数未稳定”。
     * [boxOnTaringScale] 时不补：下发确认了不等于秤已按新皮重回调，这条读数可能还是旧皮重扣的，等秤按新皮重回调。
     */
    private fun refeed() {
        if (scale.linkStatus.value != LinkStatus.CONNECTED) return
        val r = scale.readings.value ?: return
        if (boxOnTaringScale(r)) return
        feed(r)
    }

    /**
     * 秤自己扣皮（`scale.tare-by = scale` 且 `scale.reading-is-net = true`），秤上有箱。换皮重前后这样的读数分不清是按哪个皮重扣的；
     * 空秤的读数低于 `weigh.empty-below-jin`，按哪个皮重算都是空秤，记不了箱。其余情形读数是台面总重，和秤里的皮重无关。
     */
    private fun boxOnTaringScale(r: DeviceScaleReading): Boolean =
        options.tareBy == TareBy.SCALE && options.readingIsNet && r.raw >= options.emptyBelow

    /** 读数交给状态机；锁定（已确认计量）、没有状态机时丢弃。皮重还没确认到秤上时只看负零点，不称重。 */
    private fun feed(r: DeviceScaleReading) {
        if (isLocked()) return
        val m = machine ?: return
        watchingZero(m) {
            // 皮重还没确认下到这条连接上时，读数不是已扣皮的，不能拿来称重；
            // 这一单还没有皮重时，秤里上一单的皮重没清掉前，读数是被旧皮重扣过的
            val unconfirmed = (options.tareBy == TareBy.SCALE && m.tare != null && tareSync != TareSync.Sent) ||
                (needsClear() && tareSync != TareSync.Sent)
            if (unconfirmed) {
                m.watchZero(reading(r), now())
            } else {
                m.onReading(reading(r), now())?.let(onOutcome)
            }
        }
        onChange()
    }

    private fun reading(r: DeviceScaleReading) = ScaleReading(r.raw, r.stable, r.tared)

    /**
     * 跑 [block]（喂读数、定时检查）。负零点因此出现时：秤不在去皮状态，皮重标为待下发，之后的读数只看负零点；
     * 因此消除时：重新下发皮重（还没有皮重时清掉秤里的旧皮重），流程恢复。
     */
    private inline fun watchingZero(m: WeighingMachine, block: () -> Unit) {
        val was = m.negativeZero
        block()
        if (m.negativeZero == was) return
        if (m.negativeZero) tareSync = unsent() else scope.launch { pushTare() }
    }

    /**
     * 扣皮前要看秤的读数（负零点）。秤刚连上、还没回调过读数时等它一会儿；等不到照常下发，
     * 免得不回调的秤一直下不了皮重。真秤连上后多久回调第一个读数未经实物验证。不判负零点时不等。
     */
    private suspend fun awaitFirstReading() {
        if (!options.negativeZeroCheck) return
        if (scale.linkStatus.value != LinkStatus.CONNECTED || scale.readings.value != null) return
        withTimeoutOrNull(FIRST_READING_MS) { scale.readings.first { it != null } }
    }

    private fun bind() {
        val link = scope.launch {
            var atStart = true
            // 连接状态又变了就放弃这一轮的取规则与下发，按新状态重来
            scale.linkStatus.collectLatest { st ->
                // 开始称重时秤已连着：规则刚随 bootstrap 取过，不用再取
                val refetch = !atStart
                atStart = false
                val connected = st == LinkStatus.CONNECTED
                scaleLost = st == LinkStatus.LOST ||
                    (st == LinkStatus.CONNECTING && (session?.boxes?.isNotEmpty() == true))
                if (!connected) {
                    tareSync = unsent()
                    machine?.resetScale()
                }
                onChange()
                // 秤重启或换了实例就没有皮重：每次转为已连接都立刻重发手上的皮重，不等网络；还没有皮重时改为清掉秤里的旧皮重。
                // 发完再看规则此刻的皮重变了没有
                if (connected) {
                    pushTare()
                    if (refetch) refreshRuleTare()
                }
            }
        }
        val readings = scope.launch {
            scale.readings.collect { r ->
                if (r != null) feed(r)
            }
        }
        val tick = scope.launch {
            while (isActive) {
                delay(tickMs)
                if (isLocked()) continue
                val m = machine ?: continue
                var outcome: WeighOutcome? = null
                watchingZero(m) { outcome = m.onTick(now()) }
                outcome?.let(onOutcome)
                if (outcome != null || options.stableBy == StableBy.APP) onChange()
            }
        }
        jobs = listOf(link, readings, tick)
    }

    private fun unbind() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
    }

    private companion object {
        /** 秤连上后等第一个读数最多多久（毫秒），见 [awaitFirstReading]。 */
        const val FIRST_READING_MS = 1500L
    }
}
