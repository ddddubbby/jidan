package com.jidan.receiving.ui.weigh

import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.Tare
import com.jidan.receiving.core.WeighOutcome
import com.jidan.receiving.core.WeighPhase
import com.jidan.receiving.data.AppOptions
import com.jidan.receiving.data.OrderHeader
import com.jidan.receiving.data.RuleViewDto
import com.jidan.receiving.data.TareDto
import com.jidan.receiving.device.DeviceScaleReading
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.device.Scale
import com.jidan.receiving.device.fake.FakeScale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private class FakeHost(
    var options: AppOptions = AppOptions.defaults(),
    var specW0: Map<Long, Double> = mapOf(3L to 45.0),
) : WeighHost {
    var failure: Throwable? = null
    var bootstrapCalls = 0
    var batchCalls = 0

    /** 服务器上此刻启用的收购规则（Web 改了包装箱的皮重，这里跟着变）。 */
    var serverRules: List<RuleViewDto> = emptyList()

    /** 非空时取规则失败（服务器连不上）。 */
    var rulesFailure: Throwable? = null

    /** 非空时取规则要等它放行才返回（服务器卡住，不回也不断）。 */
    var rulesGate: CompletableDeferred<Unit>? = null

    override suspend fun loadBootstrap(): BootstrapSnapshot {
        bootstrapCalls++
        failure?.let { throw it }
        return BootstrapSnapshot(options, specW0, serverRules)
    }

    override suspend fun rules(): List<RuleViewDto> {
        rulesGate?.await()
        rulesFailure?.let { throw it }
        return serverRules
    }

    override suspend fun nextBatchNo(): String {
        batchCalls++
        return "SG20261116-$batchCalls"
    }

    override suspend fun tares(): List<TareDto> = listOf(TareDto(1, "2号箱", 2.0))

    override var lastTareId: Long? = null
}

/** 称重页上写的皮重没下发成功的原因；空串是没有失败。 */
private val WeighController.tareError: String
    get() = WeighUiState().withScaleSide(this, scaleConnected = true).tareError

/** 设数字皮时按指令抛异常（如蓝石“秤上已有称重皮，设数字皮失败”），其余照 [inner]。 */
private class FailingTareScale(val inner: FakeScale) : Scale by inner {
    var failWith: Throwable? = IllegalStateException("秤上已有称重皮，设数字皮失败")

    override suspend fun setDigitalTare(jin: Jin) {
        failWith?.let { throw it }
        inner.setDigitalTare(jin)
    }
}

/** 像真秤那样：秤先换上数字皮并回调读数，`setDigitalTare` 要等 [ack] 放行才返回（蓝牙往返）。 */
private class SlowAckTareScale(val inner: FakeScale) : Scale by inner {
    val ack = CompletableDeferred<Unit>()

    override suspend fun setDigitalTare(jin: Jin) {
        inner.setDigitalTare(jin)
        ack.await()
    }
}

/** 和 [SlowAckTareScale] 相反：`setDigitalTare` 立即确认，秤要等 [deliver] 才换上数字皮、按新皮重回调。 */
private class AckFirstTareScale(val inner: FakeScale) : Scale by inner {
    private var pending: Jin? = null

    override suspend fun setDigitalTare(jin: Jin) {
        pending = jin
    }

    suspend fun deliver() {
        pending?.let { inner.setDigitalTare(it) }
        pending = null
    }
}

/** 同 [SlowAckTareScale]，但只有 [holdAcks] 之后的下发才等 [releaseAcks] 确认，之前的立即确认。 */
private class HeldAckTareScale(val inner: FakeScale) : Scale by inner {
    private var gate: CompletableDeferred<Unit>? = null

    fun holdAcks() {
        gate = CompletableDeferred()
    }

    fun releaseAcks() {
        gate?.complete(Unit)
        gate = null
    }

    override suspend fun setDigitalTare(jin: Jin) {
        inner.setDigitalTare(jin)
        gate?.await()
    }
}

/** 数 `clearTare()` 调了几次；[failWith] 非空时抛出（不改秤）。 */
private class CountingClearScale(val inner: FakeScale) : Scale by inner {
    var clears = 0
    var failWith: Throwable? = null

    override suspend fun clearTare() {
        clears++
        failWith?.let { throw it }
        inner.clearTare()
    }
}

/** `setDigitalTare` 等 [release] 之后才把皮重下到秤上、返回：下发途中秤的状态还会变。 */
private class GatedTareScale(val inner: FakeScale) : Scale by inner {
    private val gate = CompletableDeferred<Unit>()

    fun release() {
        gate.complete(Unit)
    }

    override suspend fun setDigitalTare(jin: Jin) {
        gate.await()
        inner.setDigitalTare(jin)
    }
}

/** 连上时还没有读数，[speak] 之后才开始回调（真秤连上后要过一会儿才回调第一个读数）。 */
private class LateReadingScale(val inner: FakeScale, scope: CoroutineScope) : Scale by inner {
    private val late = MutableStateFlow<DeviceScaleReading?>(null)
    private var speaking = false
    override val readings: StateFlow<DeviceScaleReading?> = late

    init {
        scope.launch { inner.readings.collect { if (speaking) late.value = it } }
    }

    fun speak() {
        speaking = true
        late.value = inner.readings.value
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WeighControllerTest {
    private val tare2 = Tare(Jin.of(2.0), "2号箱")
    private val tare3 = Tare(Jin.of(3.0), "3号箱")

    private fun draft(tare: Tare? = tare2, stdNet: Jin? = Jin.of(45.0)) = Session(
        batchNo = "SG20261116-1",
        farmer = Pick(1, "李四"), product = Pick(2, "粉蛋"), spec = Pick(3, "360枚/箱"), warehouse = Pick(4, "一号库"),
        tare = tare,
        stdNet = stdNet,
    )

    private fun header() = OrderHeader(
        farmer = Pick(1, "李四"), product = Pick(2, "粉蛋"), spec = Pick(3, "360枚/箱"),
        stdNetCents = 4500, warehouse = Pick(4, "一号库"),
    )

    private fun TestScope.controller(scale: Scale, host: FakeHost): WeighController {
        lateinit var ctl: WeighController
        ctl = WeighController(
            scope = backgroundScope,
            scale = scale,
            host = host,
            isLocked = { false },
            onChange = {},
            onOutcome = { o ->
                // 与 ReceivingViewModel.applyOutcome 一样把状态机的结果记进流水
                ctl.session = ctl.session!!.apply(o)
            },
            now = { currentTime },
        )
        return ctl
    }

    private suspend fun TestScope.connect(scale: FakeScale) {
        val job = launch { scale.connect(FakeScale.MINE_ID) }
        advanceTimeBy(FakeScale.CONNECT_MS + 1)
        runCurrent()
        job.join()
    }

    private fun TestScope.settle() {
        advanceTimeBy(FakeScale.UNSTABLE_MS + 100)
        runCurrent()
    }

    private fun WeighController.nets() = session!!.boxes.map { it.net.cents }

    // 与 ReceivingViewModel.pressRecord、chooseK 一样把结果记进流水
    private fun WeighController.press() {
        machine!!.press()?.let { session = session!!.apply(it) }
    }

    private fun WeighController.chooseK(k: Int) {
        machine!!.choose(k)?.let { session = session!!.apply(it) }
    }

    // ---- 1. 皮重重新下发 ----

    @Test
    fun restoredDraftSendsTareToANewScaleBeforeRecording() = runTest {
        // 草稿里有 2斤 皮重，进程被回收后换了一个新的秤实例（没有皮重）
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()

        scale.placeOneBox(4650) // 台面 48.5斤 = 46.5 净重 + 2斤 箱皮
        settle()
        assertEquals(listOf(4650), ctl.nets()) // 不是 4850
        assertEquals("", ctl.tareError)
    }

    @Test
    fun scaleLostAndBackSendsTareAgain() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()

        // 模拟台“断开”再“恢复”：秤没有皮重了，APP 要重发
        scale.reachable = false
        runCurrent()
        assertTrue(ctl.scaleLost)
        scale.reachable = true
        connect(scale)
        runCurrent()
        assertFalse(ctl.scaleLost)

        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun emptyScaleShowsEmptyAfterSlowTareAck() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = SlowAckTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()

        // 下发还没确认，秤已按 2斤 皮回调“稳定、空秤”；之后秤面不动，秤不会再回调
        assertEquals(DeviceScaleReading(Jin.of(-2.0), true, tared = true), fake.readings.value)
        scale.ack.complete(Unit)
        runCurrent()
        assertEquals("", ctl.tareError)
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)

        fake.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun tareChosenWhileScaleOffIsSentWhenItConnects() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        connect(scale) // 开始称重时秤还没连上，连上时才下发

        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun tareByAppSendsNothing() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.tare-by" to "app"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()

        // 没下发皮重：读数是台面总重 48.5，APP 自己扣 2.0
        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
        assertEquals(4850, scale.readings.value!!.raw.cents)
        assertEquals(TareSync.ByApp, ctl.tareSync) // 皮重行不标下发状态
    }

    @Test
    fun emptyScaleShowsEmptyAfterChoosingTareByApp() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.tare-by" to "app"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(tare = null), OrderHeader()))
        runCurrent()

        // 皮重不下发，秤的读数不变，秤也就不再回调
        ctl.chooseTare(tare2, 1)
        runCurrent()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
    }

    @Test
    fun boxPlacedBeforeChoosingTareByAppIsRecorded() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.tare-by" to "app"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(tare = null), OrderHeader()))
        runCurrent()

        // 读数一直是台面总重，和皮重无关：选了皮重就按它扣
        scale.placeOneBox(4650)
        settle()
        ctl.chooseTare(tare2, 1)
        runCurrent()
        assertEquals(listOf(4650), ctl.nets())
    }

    // ---- 1b. 秤先确认下发、后按新皮重回调 ----

    @Test
    fun emptyScaleShowsEmptyOnceTareIsAckedBeforeTheScaleCallsBack() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = AckFirstTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(tare = null), OrderHeader()))
        runCurrent()

        // 秤确认了、还没回调；读数不变的秤不会再回调，空秤不能等它
        ctl.chooseTare(tare2, 1)
        runCurrent()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)

        scale.deliver()
        runCurrent()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
        fake.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun boxPlacedBeforeChoosingTareIsRecordedWithTheNewTareWhenScaleAcksFirst() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = AckFirstTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(tare = null), OrderHeader()))
        runCurrent()

        // 规则没有包装箱：先放一箱（台面 48.5斤），再选 2斤 皮重
        fake.placeOneBox(4650)
        settle()
        ctl.chooseTare(tare2, 1)
        runCurrent()
        scale.deliver()
        settle()
        assertEquals(listOf(4650), ctl.nets()) // 不是 4850
    }

    @Test
    fun switchingTareWhileAskingBoxCountWaitsForTheNewTareReading() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = AckFirstTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        scale.deliver()
        runCurrent()

        // 5 箱合称，箱子其实是 3斤 的：按 2斤 皮重 5 箱、6 箱都说得通，问“几箱？”
        fake.placeBoxes(List(5) { 4820 }, boxTareCenti = 300)
        settle()
        assertEquals(WeighPhase.ASK, ctl.machine!!.phase)

        // 改选 3斤 皮重；秤确认了、还没按新皮重回调时就点了“5 箱”
        ctl.chooseTare(tare3, null)
        runCurrent()
        ctl.chooseK(5)
        scale.deliver()
        settle()
        assertEquals(List(5) { 4820 }, ctl.nets())
    }

    @Test
    fun pressingRecordBeforeTheScaleAppliesTheNewTareRecordsNothing() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = AckFirstTareScale(fake)
        connect(fake)
        val opts = AppOptions.from(mapOf("weigh.record-by" to "button"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        scale.deliver()
        runCurrent()

        // 按 2斤 皮重称好、等按“记录”时，发现箱子是 3斤 的
        fake.placeOneBox(4550, boxTareCenti = 300)
        settle()
        assertEquals(WeighPhase.READY, ctl.machine!!.phase)
        ctl.chooseTare(tare3, null)
        runCurrent()
        ctl.press()
        assertEquals(emptyList(), ctl.nets())

        scale.deliver()
        settle()
        ctl.press()
        assertEquals(listOf(4550), ctl.nets())
    }

    @Test
    fun recordedBoxStillOnScaleIsNotRecordedAgainAfterReconnectWhenScaleAcksFirst() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = AckFirstTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        scale.deliver()
        runCurrent()
        fake.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())

        // 箱子没拿下就断开、恢复；秤先确认皮重、后回调，读数随后稳定
        fake.reachable = false
        runCurrent()
        fake.reachable = true
        connect(fake)
        runCurrent()
        scale.deliver()
        fake.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
        assertEquals(WeighPhase.HOLD, ctl.machine!!.phase)

        fake.removeLoad()
        settle()
        fake.placeOneBox(4580)
        settle()
        assertEquals(listOf(4650, 4580), ctl.nets())
    }

    // ---- 2. 下发失败 ----

    @Test
    fun tareFailureKeepsLockedAndDoesNotRecord() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = FailingTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()

        assertEquals("秤上已有称重皮，设数字皮失败", ctl.tareError)
        assertNull(ctl.machine!!.tare)
        assertEquals(WeighPhase.LOCKED, ctl.machine!!.phase)

        fake.placeOneBox(4650)
        settle()
        assertEquals(emptyList(), ctl.nets())

        // 界面状态里带着失败原因，皮重行仍显示已选的那只皮重，按钮据此直达重新设皮重
        val ui = com.jidan.receiving.ui.weigh.WeighUiState().withScaleSide(ctl, scaleConnected = true)
        assertEquals("秤上已有称重皮，设数字皮失败", ui.tareError)
        assertEquals(WeighPhase.LOCKED, ui.phase)
        assertEquals(tare2, ui.tare)
        assertTrue(ui.showTareRow)
        assertEquals(TareSync.Failed("秤上已有称重皮，设数字皮失败"), ui.tareSync)

        // 排除原因后点“重新设皮重”：下发成功，称重放行
        scale.failWith = null
        ctl.retryTare()
        runCurrent()
        assertEquals("", ctl.tareError)
        assertEquals(tare2, ctl.machine!!.tare)
        settle()
        // 箱子一直在秤上：设好皮重后按已扣皮的读数记一次，不会记成毛重
        assertEquals(listOf(4650), ctl.nets())
        fake.removeLoad()
        settle()
        fake.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650, 4650), ctl.nets())
    }

    @Test
    fun failureWithoutMessageStillShowsAReason() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = FailingTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        scale.failWith = RuntimeException("")
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals("秤没有接受皮重", ctl.tareError)
    }

    @Test
    fun choosingTareFailsThenRetries() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = FailingTareScale(fake)
        scale.failWith = null
        connect(fake)
        val host = FakeHost()
        val ctl = controller(scale, host)
        assertTrue(ctl.start(draft(tare = null), OrderHeader()))
        runCurrent()
        assertNull(ctl.machine!!.tare)
        assertEquals("", ctl.tareError) // 还没选皮重，不算失败

        scale.failWith = IllegalStateException("秤没有接受皮重")
        ctl.chooseTare(tare2, 1)
        assertEquals("秤没有接受皮重", ctl.tareError)
        assertEquals(tare2, ctl.session!!.tare) // 选的皮重记进草稿，重发或恢复时用
        assertEquals(1L, host.lastTareId)
        assertNull(ctl.machine!!.tare)

        scale.failWith = null
        ctl.retryTare()
        assertEquals("", ctl.tareError)
        assertEquals(tare2, ctl.machine!!.tare)
    }

    // ---- 3. W0 ----

    @Test
    fun w0FromDraftDecidesBoxCount() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost(specW0 = mapOf(3L to 36.0)))
        // 草稿里的 W0 是 45：以它为准，bootstrap 里的 36 不用
        assertTrue(ctl.start(draft(stdNet = Jin.of(45.0)), OrderHeader()))
        runCurrent()

        scale.placeBoxes(listOf(4600, 4600, 4600)) // 台面 144斤，每箱皮 2斤
        settle()
        assertEquals(listOf(4600, 4600, 4600), ctl.nets())
        assertEquals(Jin.of(45.0), ctl.session!!.stdNet)
    }

    @Test
    fun oldDraftWithoutW0TakesItFromBootstrapSpec() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost(specW0 = mapOf(3L to 45.0)))
        assertTrue(ctl.start(draft(stdNet = null), OrderHeader()))
        runCurrent()
        assertEquals(Jin.of(45.0), ctl.session!!.stdNet) // 补上，下次存草稿就有了

        scale.placeBoxes(listOf(4600, 4600, 4600))
        settle()
        assertEquals(listOf(4600, 4600, 4600), ctl.nets())
    }

    @Test
    fun noW0AnywhereRefusesToWeighInsteadOfGuessing() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost(specW0 = emptyMap()))
        assertFalse(ctl.start(draft(stdNet = null), OrderHeader()))
        assertTrue("标准净含量" in ctl.startError, ctl.startError)
        assertNull(ctl.machine)
        assertNull(ctl.session)
    }

    @Test
    fun newOrderWritesW0IntoTheDraft() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost()
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, header()))
        runCurrent()
        assertEquals(Jin.of(45.0), ctl.session!!.stdNet)
        assertEquals(Jin.of(45.0), Session.fromJson(ctl.session!!.toJson()).stdNet)
        assertEquals("SG20261116-1", ctl.session!!.batchNo)
    }

    @Test
    fun newOrderTakesW0FromBootstrapWhenHeaderHasNone() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost(specW0 = mapOf(3L to 42.0)))
        assertTrue(ctl.start(null, header().copy(stdNetCents = null)))
        assertEquals(Jin.of(42.0), ctl.session!!.stdNet)
    }

    // ---- 3b. 新开一单的皮重（规则此刻引用的包装箱见 RuleTareRefreshTest） ----

    @Test
    fun ruleDisabledSincePickingKeepsTheTareFromTheCreatePage() = runTest {
        // 建单页选的规则在开始称重前被停用：这次 bootstrap 里没有它，皮重用建单页带来的 3号箱
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost()
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, header().copy(rule = Pick(61, "粉蛋李四收购定价方案"), tare = tare3, tareId = 9)))
        runCurrent()
        assertEquals(tare3, ctl.session!!.tare)
        assertEquals(9L, host.lastTareId)

        scale.placeOneBox(4650, boxTareCenti = 300)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    // ---- 4. bootstrap ----

    @Test
    fun bootstrapFailureBlocksWeighingUntilRetrySucceeds() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost()
        host.failure = RuntimeException("连不上")
        val ctl = controller(scale, host)

        assertFalse(ctl.start(draft(), OrderHeader()))
        assertTrue(ctl.startError.isNotBlank())
        assertNull(ctl.machine)
        assertNull(ctl.session)
        scale.placeBoxes(listOf(4600))
        settle()
        assertNull(ctl.session) // 没有状态机，什么也不记
        val ui = WeighUiState().withScaleSide(ctl, scaleConnected = true)
        assertFalse(ui.ready)

        host.failure = null
        assertTrue(ctl.start(draft(), OrderHeader()))
        assertEquals("", ctl.startError)
        assertEquals(2, host.bootstrapCalls)
        runCurrent()
        scale.removeLoad()
        settle()
        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun newOrderBootstrapFailureDoesNotTakeABatchNumber() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost()
        host.failure = RuntimeException("连不上")
        val ctl = controller(scale, host)
        assertFalse(ctl.start(null, header()))
        assertEquals(0, host.batchCalls)
        assertNull(ctl.session)
    }

    @Test
    fun restoredMachineUsesTheOptionsBootstrapJustDelivered() = runTest {
        // 现场把 scale.reading-is-net 改成 false：这台秤读数是台面总重（用模拟秤的“读数未扣皮”开关）
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        scale.anomalyReadingNotNet = true
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.reading-is-net" to "false"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertFalse(ctl.options.readingIsNet)

        scale.placeOneBox(4650)
        settle()
        assertEquals(4850, scale.readings.value!!.raw.cents)
        assertEquals(listOf(4650), ctl.nets()) // 按 false 换算：读数就是台面 48.5，减皮 2.0；按默认值 true 会多加一份皮重
    }

    @Test
    fun optionsAreFixedForTheOrderOnceStarted() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost()
        val ctl = controller(scale, host)
        assertTrue(ctl.start(draft(), OrderHeader()))
        // 之后 bootstrap 变了，这一单不变（下一次建单才生效）
        host.options = AppOptions.from(mapOf("scale.reading-is-net" to "false"))
        runCurrent()
        assertTrue(ctl.options.readingIsNet)
        assertNotNull(ctl.machine)
    }

    // ---- 5. 新一单开始时清掉秤里上一单的皮重 ----

    private fun WeighController.emptyBox() = com.jidan.receiving.core.EmptyBoxState(
        connected = true,
        platform = machine!!.platformNow,
        stable = machine!!.isStable,
    )

    @Test
    fun newOrderWithoutTareClearsTheTareLeftOnTheScale() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = CountingClearScale(fake)
        connect(fake)
        fake.setDigitalTare(Jin.of(2.0)) // 上一单下发的 2斤 数字皮
        assertEquals(-200, fake.readings.value!!.raw.cents)

        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(null, header()))
        runCurrent()

        assertEquals(1, scale.clears)
        assertEquals("", ctl.tareError)
        assertEquals(0, fake.readings.value!!.raw.cents)
        assertEquals(Jin(0), ctl.machine!!.displayNet)

        // 选了皮重之后不再清（setDigitalTare 会覆盖）
        ctl.chooseTare(tare2, 1)
        assertEquals(1, scale.clears)
    }

    @Test
    fun clearIsRepeatedEachTimeTheScaleConnectsAgain() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = CountingClearScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(null, header()))
        runCurrent()
        assertEquals(1, scale.clears)

        fake.reachable = false
        runCurrent()
        fake.reachable = true
        connect(fake)
        assertEquals(2, scale.clears)
    }

    @Test
    fun clearFailureBlocksWeighingEmptyBoxAndRetryClears() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = CountingClearScale(fake)
        connect(fake)
        fake.setDigitalTare(Jin.of(2.0))
        scale.failWith = IllegalStateException("秤没有响应清皮指令")

        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(null, header()))
        runCurrent()

        // 界面状态里有原因；没有已选皮重，所以按钮直达重试清皮
        assertEquals("秤没有响应清皮指令", ctl.tareError)
        val ui = WeighUiState().withScaleSide(ctl, scaleConnected = true)
        assertTrue(ui.ready)
        assertEquals("秤没有响应清皮指令", ui.tareError)
        assertNull(ui.tare)

        // 放一只 2.5斤 的空箱：读数不喂状态机，“记为皮重”不可按
        fake.placeEmptyBox(250)
        settle()
        assertNull(ctl.machine!!.platformNow)
        assertFalse(ctl.emptyBox().available)
        assertEquals(WeighPhase.LOCKED, ctl.machine!!.phase)

        // 原因排除后重试：清掉旧皮重，读数放行，空箱按台面 2.5斤 去皮
        scale.failWith = null
        ctl.retryTare()
        runCurrent()
        assertEquals("", ctl.tareError)
        assertEquals(2, scale.clears)
        assertEquals(Jin.of(2.5), ctl.machine!!.platformNow)
        assertTrue(ctl.emptyBox().available)
    }

    @Test
    fun clearTimeoutShowsNoResponse() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = CountingClearScale(fake)
        connect(fake)
        scale.failWith = runCatching { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(10) } }
            .exceptionOrNull()
        assertTrue(scale.failWith is kotlinx.coroutines.TimeoutCancellationException)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(null, header()))
        runCurrent()
        assertEquals("秤没有响应", ctl.tareError)
    }

    @Test
    fun tareByAppNeverClears() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = CountingClearScale(fake)
        connect(fake)
        val opts = AppOptions.from(mapOf("scale.tare-by" to "app"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(null, header()))
        runCurrent()
        fake.placeOneBox(4650)
        settle()
        assertEquals(0, scale.clears)
        assertEquals("", ctl.tareError)
    }

    @Test
    fun restoredDraftWithTareDoesNotClear() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = CountingClearScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(0, scale.clears)
    }

    // ---- 6. 秤每次连上，按规则此刻的包装箱下发（FB-5） ----

    private val box4 = Tare(Jin.of(4.0), "2号箱")
    private val box5 = Tare(Jin.of(5.0), "2号箱")

    /** 规则 61 引用 2号箱；[boxJin] 是 Web「规格与皮重」里 2号箱 此刻的皮重。 */
    private fun rule61(boxJin: Double) = RuleViewDto(
        id = 61, name = "粉蛋李四收购定价方案", kind = "BUY", productId = 2, specId = 3,
        tareBoxId = 51, tareName = "2号箱", tareJin = boxJin,
    )

    /** 建单页在 2号箱 还是 4斤 时选了规则 61。 */
    private fun ruleHeader() = header().copy(rule = Pick(61, "粉蛋李四收购定价方案"), tare = box4, tareId = 51)

    private fun WeighController.ui() = WeighUiState().withScaleSide(this, scaleConnected = true)

    @Test
    fun reconnectBeforeTheFirstBoxSendsTheTareTheRuleHasNow() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()
        assertEquals(box4, ctl.ui().tare)

        // 秤断开期间，管理员在 Web 把 2号箱 改成 5斤；秤恢复后，称重页与秤上都是 5斤
        scale.reachable = false
        runCurrent()
        host.serverRules = listOf(rule61(5.0))
        scale.reachable = true
        connect(scale)
        runCurrent()
        assertEquals(box5, ctl.ui().tare)

        scale.placeOneBox(4650, boxTareCenti = 500) // 台面 51.5斤
        settle()
        assertEquals(listOf(4650), ctl.nets()) // 秤上若还是 4斤 皮，会记成 47.5
        assertEquals(Jin.of(5.0), ctl.session!!.boxes.single().tare)
    }

    private suspend fun TestScope.reconnect(scale: FakeScale) {
        scale.reachable = false
        runCurrent()
        scale.reachable = true
        connect(scale)
        runCurrent()
    }

    @Test
    fun tareRowStaysInEveryLinkStateAndSaysWhetherTheScaleHasIt() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = SlowAckTareScale(fake)
        connect(fake)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 秤还没确认
        var ui = ctl.ui()
        assertTrue(ui.showTareRow)
        assertEquals(box4, ui.tare)
        assertEquals(TareSync.Sending, ui.tareSync)
        scale.ack.complete(Unit)
        runCurrent()
        assertEquals(TareSync.Sent, ctl.ui().tareSync)

        // 断开：连接卡片顶替称重框，皮重行还在，等连上再下发
        fake.reachable = false
        runCurrent()
        ui = WeighUiState().withScaleSide(ctl, scaleConnected = false)
        assertTrue(ui.showScaleCard)
        assertTrue(ui.showTareRow)
        assertEquals(box4, ui.tare)
        assertEquals(TareSync.Pending, ui.tareSync)

        fake.reachable = true
        connect(fake)
        runCurrent()
        ui = ctl.ui()
        assertTrue(ui.showTareRow)
        assertEquals(TareSync.Sent, ui.tareSync)
    }

    @Test
    fun reconnectAfterTheFirstBoxKeepsTheTareItWasWeighedWith() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()
        scale.placeOneBox(4650, boxTareCenti = 400)
        settle()
        scale.removeLoad()
        settle()

        // 已记过箱：Web 改成 5斤 后秤重连，这一单仍按 4斤（已称的箱保留当时的皮重，0.2.2-1.1）
        host.serverRules = listOf(rule61(5.0))
        reconnect(scale)
        assertEquals(box4, ctl.ui().tare)
        assertEquals(TareSync.Sent, ctl.ui().tareSync)
        scale.placeOneBox(4580, boxTareCenti = 400)
        settle()
        assertEquals(listOf(4650, 4580), ctl.nets())
    }

    @Test
    fun reconnectKeepsATarePickedOnTheWeighPage() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()
        // 现场的箱子不是规则的 2号箱：磅秤员在称重页换成 3号箱
        ctl.chooseTare(tare3, null)
        runCurrent()

        host.serverRules = listOf(rule61(5.0))
        reconnect(scale)
        assertEquals(tare3, ctl.ui().tare)
        scale.placeOneBox(4650, boxTareCenti = 300)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun reconnectWhenTheServerIsUnreachableSendsTheTareItHas() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 取不到规则不挡收蛋：按手上的 4斤 下发
        host.rulesFailure = RuntimeException("连不上服务器")
        reconnect(scale)
        assertEquals(box4, ctl.ui().tare)
        assertEquals(TareSync.Sent, ctl.ui().tareSync)
        scale.placeOneBox(4650, boxTareCenti = 400)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun reconnectWhileTheServerHangsWeighsRightAway() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 服务器卡住、一直不回（APP 要等 30 秒才超时）：秤一连上就按手上的 4斤 下发，和不取规则时一样快
        host.rulesGate = CompletableDeferred()
        reconnect(scale)
        assertEquals(TareSync.Sent, ctl.ui().tareSync)
        assertEquals(box4, ctl.ui().tare)
        scale.placeOneBox(4650, boxTareCenti = 400)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun boxPlacedWhileTheRuleIsStillLoadingAfterReconnectIsRecorded() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 服务器卡住：断开、恢复秤后取规则一直没回来，这期间放上一箱；过一会儿服务器恢复
        val server = CompletableDeferred<Unit>()
        host.rulesGate = server
        reconnect(scale)
        scale.placeOneBox(4650, boxTareCenti = 400)
        settle()
        server.complete(Unit)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun boxRecordedWhileTheRuleIsStillLoadingKeepsTheTareItWasWeighedWith() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 断开期间 Web 把 2号箱 改成 5斤，服务器又慢：规则回来之前，按手上的 4斤 称了一箱
        val server = CompletableDeferred<Unit>()
        host.rulesGate = server
        host.serverRules = listOf(rule61(5.0))
        reconnect(scale)
        scale.placeOneBox(4650, boxTareCenti = 400)
        settle()
        server.complete(Unit)
        runCurrent()
        scale.removeLoad()
        settle()

        // 已记过箱：这一单仍按 4斤，规则不再换它（已称的箱保留当时的皮重，0.2.2-1.1）
        assertEquals(listOf(4650), ctl.nets())
        assertEquals(box4, ctl.ui().tare)
        scale.placeOneBox(4580, boxTareCenti = 400)
        settle()
        assertEquals(listOf(4650, 4580), ctl.nets())
    }

    @Test
    fun boxOnTheScaleWhenAChangedRuleTareArrivesIsStillRecorded() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = HeldAckTareScale(fake)
        connect(fake)
        val opts = AppOptions.from(mapOf("weigh.record-by" to "button"))
        val host = FakeHost(options = opts).apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 断开期间 Web 改成 5斤，服务器慢：恢复后按 4斤 称好一箱、还没按“记录”，规则才回来。
        // 秤此后先按新皮重回调、后确认（蓝牙慢）
        val server = CompletableDeferred<Unit>()
        host.rulesGate = server
        host.serverRules = listOf(rule61(5.0))
        reconnect(fake)
        fake.placeOneBox(4650, boxTareCenti = 400)
        settle()
        scale.holdAcks()
        server.complete(Unit)
        runCurrent()
        scale.releaseAcks()
        settle()

        // 这一箱照样能记，按秤上扣的 4斤
        ctl.press()
        assertEquals(listOf(4650), ctl.nets())
        assertEquals(Jin.of(4.0), ctl.session!!.boxes.single().tare)
    }

    @Test
    fun changedRuleTareIsSentOnceTheScaleIsEmptyIfNoBoxWasRecorded() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("weigh.record-by" to "button"))
        val host = FakeHost(options = opts).apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        assertTrue(ctl.start(null, ruleHeader()))
        runCurrent()

        // 规则回来、已是 5斤 时秤上有箱，先不换
        val server = CompletableDeferred<Unit>()
        host.rulesGate = server
        host.serverRules = listOf(rule61(5.0))
        reconnect(scale)
        scale.placeOneBox(4650, boxTareCenti = 400)
        settle()
        server.complete(Unit)
        runCurrent()
        assertEquals(box4, ctl.ui().tare)

        // 没记就拿下来：秤空了，换成 5斤 下发
        scale.removeLoad()
        settle()
        assertEquals(box5, ctl.ui().tare)
        assertEquals(TareSync.Sent, ctl.ui().tareSync)
        scale.placeOneBox(4650, boxTareCenti = 500)
        settle()
        ctl.press()
        assertEquals(listOf(4650), ctl.nets())
        assertEquals(Jin.of(5.0), ctl.session!!.boxes.single().tare)
    }

    @Test
    fun restoredDraftWithoutBoxesTakesTheTareTheRuleHasNow() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(5.0)) }
        val ctl = controller(scale, host)
        // 还没记箱就被系统回收的单，草稿里是 2号箱 4斤；其间 Web 改成了 5斤。重新进入 APP，同新开一单
        val saved = draft(tare = box4).copy(rule = Pick(61, "粉蛋李四收购定价方案"))
        assertTrue(ctl.start(saved, OrderHeader()))
        runCurrent()
        assertEquals(box5, ctl.ui().tare)
        assertEquals(TareSync.Sent, ctl.ui().tareSync)

        scale.placeOneBox(4650, boxTareCenti = 500)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun restoredDraftWithABoxPickedOnTheWeighPageKeepsIt() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val host = FakeHost().apply { serverRules = listOf(rule61(4.0)) }
        val ctl = controller(scale, host)
        // 磅秤员在称重页换成了 3号箱，还没记箱就被系统回收
        val saved = draft(tare = tare3).copy(rule = Pick(61, "粉蛋李四收购定价方案"))
        assertTrue(ctl.start(saved, OrderHeader()))
        runCurrent()
        assertEquals(tare3, ctl.ui().tare)

        host.serverRules = listOf(rule61(5.0))
        reconnect(scale)
        assertEquals(tare3, ctl.ui().tare)
    }

    // ---- 负零点（0.2.2-2.3）：秤不在去皮状态、读数为负。暂停下发皮重与记箱，消除后重新下发 ----

    @Test
    fun negativeZeroPausesTareAndRecordingUntilTheEmptyScaleReadsZero() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        // 已下发皮重：空秤读 −2.0、去皮标志亮，是空秤，不是负零点
        assertEquals(TareSync.Sent, ctl.tareSync)
        assertEquals(-200, scale.readings.value!!.raw.cents)
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)

        // 模拟台打开“负零点”：称重框转为负零点，皮重标为待下发
        scale.negativeZero = true
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        assertEquals(TareSync.Pending, ctl.tareSync)

        // 放一箱：不记
        scale.placeOneBox(4650)
        settle()
        assertEquals(emptyList(), ctl.nets())
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)

        // 关掉“负零点”（在秤上归零），箱子还在：不是空秤，仍不算消除，皮重也还没下发
        scale.negativeZero = false
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        assertFalse(scale.readings.value!!.tared)

        // 拿下：空秤读 0，消除，皮重重新下发；归零本身不记箱
        scale.removeLoad()
        settle()
        assertTrue(scale.readings.value!!.tared)
        assertEquals(TareSync.Sent, ctl.tareSync)
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
        assertEquals(emptyList(), ctl.nets())

        // 再放一箱：正常记录
        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun tareIsNotSentToAScaleAtNegativeZero() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        scale.negativeZero = true // 秤开机时盘上压着东西，拿掉后零点为负
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        assertFalse(scale.readings.value!!.tared) // 皮重没下发
        assertEquals(TareSync.Pending, ctl.tareSync)

        scale.negativeZero = false
        runCurrent()
        assertTrue(scale.readings.value!!.tared)
        assertEquals(TareSync.Sent, ctl.tareSync)
        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun scaleReconnectingAtNegativeZeroGetsNoTare() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(TareSync.Sent, ctl.tareSync)

        // 秤断电重启，开机时盘上压着东西：重连后零点为负，不能把皮重扣在它上面
        scale.reachable = false
        runCurrent()
        scale.negativeZero = true
        scale.reachable = true
        connect(scale)
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        assertFalse(scale.readings.value!!.tared)

        scale.negativeZero = false
        runCurrent()
        assertEquals(TareSync.Sent, ctl.tareSync)
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
    }

    @Test
    fun tareWaitsForTheFirstReadingBeforeChecking() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = LateReadingScale(fake, backgroundScope)
        connect(fake)
        fake.negativeZero = true
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        // 秤还没回调读数：先不下发
        assertFalse(fake.readings.value!!.tared)
        assertEquals(TareSync.Pending, ctl.tareSync)

        scale.speak()
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        assertFalse(fake.readings.value!!.tared)
    }

    @Test
    fun tareIsSentAnywayWhenTheScaleNeverCallsBack() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = LateReadingScale(fake, backgroundScope)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(TareSync.Pending, ctl.tareSync)

        advanceTimeBy(2000)
        runCurrent()
        assertTrue(fake.readings.value!!.tared)
        assertEquals(TareSync.Sent, ctl.tareSync)
    }

    @Test
    fun negativeZeroSeenWhileTheTareIsOnItsWayTakesTheTareOffAgain() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = GatedTareScale(fake)
        connect(fake)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(TareSync.Sending, ctl.tareSync)

        // 下发途中秤报了负零点，之后皮重才落到秤上
        fake.negativeZero = true
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        scale.release()
        runCurrent()
        // 这份皮重扣在跑偏的零点上：清掉，等消除
        assertFalse(fake.readings.value!!.tared)
        assertEquals(TareSync.Pending, ctl.tareSync)
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)

        fake.negativeZero = false
        runCurrent()
        assertTrue(fake.readings.value!!.tared)
        assertEquals(TareSync.Sent, ctl.tareSync)
        fake.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun negativeZeroCheckOffNeitherAlarmsNorPauses() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.negative-zero-check" to "off"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(TareSync.Sent, ctl.tareSync)

        scale.negativeZero = true
        runCurrent()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
        assertEquals(TareSync.Sent, ctl.tareSync)
        scale.placeOneBox(4650)
        settle()
        assertEquals(1, ctl.nets().size) // 照常记箱
    }

    @Test
    fun negativeZeroCheckOffSendsTheTareWithoutWaitingForAReading() = runTest {
        val fake = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val scale = LateReadingScale(fake, backgroundScope)
        connect(fake)
        val opts = AppOptions.from(mapOf("scale.negative-zero-check" to "off"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertTrue(fake.readings.value!!.tared)
        assertEquals(TareSync.Sent, ctl.tareSync)
    }

    @Test
    fun negativeZeroWithTareByAppStopsRecordingAndResumes() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.tare-by" to "app"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)

        // 秤不去皮，空秤本该读 0；读到 −0.6 就是零点落到了负数上
        scale.negativeZero = true
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        scale.placeOneBox(4650)
        settle()
        assertEquals(emptyList(), ctl.nets())

        scale.negativeZero = false
        scale.removeLoad()
        settle()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
        assertEquals(TareSync.ByApp, ctl.tareSync)
        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    /** 验证者的复现：负零点时放一只空箱、拿走、放一箱。都不消除，皮重不下发，不记箱；秤回到零点后才照常。 */
    private fun TestScope.emptyBoxThenBoxThenZero(scale: FakeScale, ctl: WeighController, resumed: TareSync) {
        scale.negativeZero = true
        runCurrent()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)

        // 放一只空箱：读数 1.4、未去皮。零点没归正，仍是负零点，皮重不下发，“记为皮重”不可按
        scale.placeEmptyBox()
        settle()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)
        assertFalse(scale.readings.value!!.tared)
        assertFalse(ctl.emptyBox().available)

        // 拿走：仍是负零点
        scale.removeLoad()
        settle()
        assertEquals(WeighPhase.NEGATIVE_ZERO, ctl.machine!!.phase)

        // 放一箱：不记
        scale.placeOneBox(4650)
        settle()
        assertEquals(emptyList(), ctl.nets())
        scale.removeLoad()
        settle()

        // 秤上归零（模拟台取消“负零点”），空秤读 0：消除，皮重照常，下一箱按原净重记
        scale.negativeZero = false
        runCurrent()
        assertEquals(WeighPhase.EMPTY, ctl.machine!!.phase)
        assertEquals(resumed, ctl.tareSync)
        scale.placeOneBox(4650)
        settle()
        assertEquals(listOf(4650), ctl.nets())
    }

    @Test
    fun anEmptyBoxDoesNotClearNegativeZeroAndBoxesAreNotShortWeighed() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val ctl = controller(scale, FakeHost())
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()
        assertEquals(TareSync.Sent, ctl.tareSync)

        emptyBoxThenBoxThenZero(scale, ctl, resumed = TareSync.Sent)
        assertTrue(scale.readings.value!!.tared)
    }

    @Test
    fun appTareEmptyBoxDoesNotClearNegativeZero() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        connect(scale)
        val opts = AppOptions.from(mapOf("scale.tare-by" to "app"))
        val ctl = controller(scale, FakeHost(options = opts))
        assertTrue(ctl.start(draft(), OrderHeader()))
        runCurrent()

        emptyBoxThenBoxThenZero(scale, ctl, resumed = TareSync.ByApp)
    }
}
