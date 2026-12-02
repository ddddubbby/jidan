package com.jidan.receiving.ui.weigh

import com.jidan.receiving.core.EmptyBoxTare
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.Tare
import com.jidan.receiving.core.WeighPhase
import com.jidan.receiving.data.ApiClient
import com.jidan.receiving.data.AppOptions
import com.jidan.receiving.data.AuthRepository
import com.jidan.receiving.data.BootstrapResponse
import com.jidan.receiving.data.CatalogRepository
import com.jidan.receiving.data.OrderDraftStore
import com.jidan.receiving.data.OrderRepository
import com.jidan.receiving.data.SessionStore
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.device.fake.FakePrinter
import com.jidan.receiving.device.fake.FakeScale
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/**
 * 0.2.2-2.1：称重页不列皮重热键，皮重来自所选规则的包装箱；规则没有包装箱时挡住称重，按钮直达换规则；「称空箱」照旧。
 *
 * 真跑 `ReceivingViewModel`、`WeighController`，秤是 `FakeScale`，后端由 MockWebServer 按 `api/openapi.json` 的形状回放。
 * 秤和后端都是模拟的，未经实物验证。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MissingBoxTest {

    private lateinit var server: MockWebServer
    private lateinit var contract: OpenApiContract
    private lateinit var draftDir: File

    /** 规则 64 此刻有没有包装箱（管理员在 Web 补上之前没有）。 */
    @Volatile
    private var oldRuleHasBox = false

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        contract = OpenApiContract(File("../../api/openapi.json").also { check(it.exists()) { "找不到 api/openapi.json" } })
        draftDir = Files.createTempDirectory("missing-box").toFile()
        server = MockWebServer()
        server.dispatcher = replay
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
        draftDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun rules() = "[${rule(BOX_RULE_ID, "粉蛋360收购方案", box = true)},${rule(OLD_RULE_ID, "粉蛋旧收购方案", oldRuleHasBox)}]"

    private val replay = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val method = request.method.orEmpty()
            val path = request.path.orEmpty().substringBefore('?')
            contract.checkRequest(method, path, request.body.readUtf8())
            val reply = when ("$method $path") {
                "GET /api/app/bootstrap" -> BOOTSTRAP.trimEnd().removeSuffix("}") + ""","rules":${rules()}}"""
                "GET /api/rules" -> rules()
                "POST /api/batches" -> """{"batchNo":"SG20261116-1","date":"2026-11-16"}"""
                // 还没记箱：只回规则与基准价
                "POST /api/orders/quote" -> """{"boxCount":0,"totalJin":0,"standardNetJin":45,"basePrice":180,"issues":[]}"""
                else -> return MockResponse().setResponseCode(404)
                    .setBody("""{"code":"NOT_FOUND","message":"没有这个接口：$method $path"}""")
            }
            contract.checkResponse(method, path, reply)
            return MockResponse().setHeader("Content-Type", "application/json").setBody(reply)
        }
    }

    private inner class Deps(scope: CoroutineScope) : ReceivingDeps {
        val client = ApiClient(baseUrl = { server.url("/").toString() }, token = { "test-token" }, onUnauthenticated = {})
        override val catalog = CatalogRepository(client)
        override val orders = OrderRepository(client)
        override val orderDraft = OrderDraftStore()
        override val sessionStore = SessionStore(File(draftDir, "receiving_draft.json"))
        private val _options = MutableStateFlow(AppOptions.defaults())
        override val options: StateFlow<AppOptions> = _options
        override val scale = FakeScale(scope, FakeScale.MINE_ID)
        override val printer = FakePrinter(scope, FakePrinter.MINE_ID)
        override var lastTareId: Long? = null
        override var resumeSummaryAfterLogin = false

        override suspend fun fetchBootstrap(): BootstrapResponse {
            val b = AuthRepository(client).bootstrap()
            _options.value = AppOptions.from(b.allValues())
            return b
        }
    }

    /** 建单页选了规则 [ruleId]：照 `CreateViewModel.commitHeader` 写下表头（皮重由开始称重时的 bootstrap 定）。 */
    private fun Deps.pickRule(ruleId: Long, name: String) {
        orderDraft.update {
            it.copy(
                farmer = Pick(11, "李四"),
                rule = Pick(ruleId, name),
                product = Pick(21, "粉蛋"),
                spec = Pick(31, "360枚/箱"),
                stdNetCents = 4500,
                warehouse = Pick(41, "1号仓库"),
            )
        }
    }

    private suspend fun TestScope.connectScale(deps: Deps) {
        val a = launch { deps.scale.connect(FakeScale.MINE_ID) }
        advanceTimeBy(FakeScale.CONNECT_MS + 1)
        runCurrent()
        a.join()
        assertEquals(LinkStatus.CONNECTED, deps.scale.linkStatus.value)
    }

    private suspend fun TestScope.until(what: String, cond: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (true) {
            runCurrent()
            if (cond()) return
            check(contract.violations.isEmpty()) { "等 $what 时接口对不上契约：${contract.violations.toList()}" }
            check(System.nanoTime() < deadline) { "等不到：$what" }
            withContext(Dispatchers.Default) { delay(3) }
        }
    }

    private fun TestScope.settle(ms: Long = FakeScale.UNSTABLE_MS + 200) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun flow(block: suspend TestScope.(Deps, ReceivingViewModel) -> Unit) = runTest {
        val deps = Deps(backgroundScope)
        val vm = ReceivingViewModel(deps, clock = { currentTime })
        val store = androidx.lifecycle.ViewModelStore().also { it.put("vm", vm) }
        try {
            block(deps, vm)
        } finally {
            store.clear()
        }
    }

    /** 用规则 [ruleId] 开一单，等进入称重页。 */
    private suspend fun TestScope.start(deps: Deps, vm: ReceivingViewModel, ruleId: Long, name: String) {
        deps.pickRule(ruleId, name)
        connectScale(deps)
        vm.startFromDraft()
        until("进入称重") { vm.ui.value.ready }
        settle(500)
    }

    @Test
    fun ruleWithoutBoxBlocksWeighingAndOffersToChangeTheRule() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        val ui = vm.ui.value
        assertNull(ui.tare)
        assertEquals(TareCard.MISSING_BOX, ui.tareCard)
        assertFalse(ui.showTareRow)

        // 秤上放一箱蛋（台面 48.5斤）：不按零皮重记箱
        deps.scale.placeOneBox(4650)
        settle()
        assertEquals(emptyList(), vm.ui.value.boxes)
        assertEquals(WeighPhase.LOCKED, vm.ui.value.phase)

        // “换规则”打开定价规则弹层：直接列出同商品规格、带包装箱的规则
        vm.loadRuleSheet()
        until("规则弹层读完") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.candidates.isNotEmpty() }
        assertTrue(vm.ruleSheet.value.changing)
        assertEquals(listOf(BOX_RULE_ID), vm.ruleSheet.value.candidates.map { it.rule.id })
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun changingToARuleWithABoxSendsItsTareAndWeighingGoesOn() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        vm.loadRuleSheet()
        until("规则弹层读完") { vm.ruleSheet.value.candidates.isNotEmpty() }

        vm.chooseRule(BOX_RULE_ID)
        until("换上规则的包装箱") { vm.ui.value.tareSync == TareSync.Sent && vm.ui.value.tare != null }
        until("弹层刷新") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.boundRuleId == BOX_RULE_ID }
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)
        assertFalse(vm.ruleSheet.value.changing)
        assertEquals(BOX_RULE_ID, deps.sessionStore.load()?.rule?.id)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), deps.sessionStore.load()?.tare)

        deps.scale.placeOneBox(4650)
        settle()
        deps.scale.removeLoad()
        settle(500)
        val box = vm.ui.value.boxes.single()
        assertEquals(Jin.of(46.5), box.net)
        assertEquals(Jin.of(2.0), box.tare)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun changingBackToARuleWithoutBoxBeforeTheFirstBoxBlocksAgainAndClearsTheScale() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        vm.loadRuleSheet()
        until("规则弹层读完") { vm.ruleSheet.value.candidates.isNotEmpty() }
        vm.chooseRule(BOX_RULE_ID)
        until("换上包装箱") { vm.ui.value.tareSync == TareSync.Sent && vm.ui.value.tare != null }
        until("弹层列出另一条") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.candidates.map { it.rule.id } == listOf(OLD_RULE_ID) }
        assertEquals(-200, deps.scale.readings.value!!.raw.cents) // 秤里是 2斤 数字皮

        vm.chooseRule(OLD_RULE_ID)
        until("又挡住") { vm.ui.value.tareCard == TareCard.MISSING_BOX && deps.scale.readings.value?.raw?.cents == 0 }
        assertNull(deps.sessionStore.load()?.tare)

        deps.scale.placeOneBox(4650)
        settle()
        assertEquals(emptyList(), vm.ui.value.boxes)
        assertEquals(WeighPhase.LOCKED, vm.ui.value.phase)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun weighingAnEmptyBoxStillWorksWhileTheRuleHasNoBox() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        deps.scale.placeEmptyBox(250)
        settle()
        assertTrue(vm.ui.value.emptyBox.available)
        assertEquals("称空箱 · 按 2.5 斤 去皮", EmptyBoxTare.label(vm.ui.value.emptyBox))

        vm.weighEmptyBox()
        settle(500)
        assertEquals(Tare(Jin.of(2.5), EmptyBoxTare.NAME), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        deps.scale.removeLoad()
        settle()
        deps.scale.setLoadCenti(4850)
        settle()
        assertEquals(Jin.of(46.0), vm.ui.value.boxes.single().net)
    }

    @Test
    fun ruleWithABoxHasNoTareCardAndChangeOnlyOffersWeighingAnEmptyBox() = flow { deps, vm ->
        start(deps, vm, BOX_RULE_ID, "粉蛋360收购方案")
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareSync.Sent, vm.ui.value.tareSync)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        // 皮重行的“换”：露出「称空箱」，再点收起
        vm.toggleEmptyBox()
        assertEquals(TareCard.EMPTY_BOX, vm.ui.value.tareCard)
        vm.toggleEmptyBox()
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        // 现场的箱子是 2.5斤：秤里扣的是 2斤，台面按 2斤 还原成 2.5斤，按它去皮
        vm.toggleEmptyBox()
        deps.scale.placeEmptyBox(250)
        settle()
        assertEquals("称空箱 · 按 2.5 斤 去皮", EmptyBoxTare.label(vm.ui.value.emptyBox))
        vm.weighEmptyBox()
        settle(500)
        assertEquals(Tare(Jin.of(2.5), EmptyBoxTare.NAME), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        // 称空箱得来的皮重，秤重连时不被规则换回 2斤（FB-5）
        deps.scale.reachable = false
        runCurrent()
        deps.scale.reachable = true
        connectScale(deps)
        until("重连后下发") { vm.ui.value.tareSync == TareSync.Sent }
        settle(500)
        assertEquals(Tare(Jin.of(2.5), EmptyBoxTare.NAME), vm.ui.value.tare)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun boxAddedToTheRuleInWebIsPickedUpWhenTheScaleReconnects() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        assertEquals(TareCard.MISSING_BOX, vm.ui.value.tareCard)

        // 管理员在 Web 给这条规则补上 2号包装箱；秤断开再连上时取规则
        oldRuleHasBox = true
        deps.scale.reachable = false
        runCurrent()
        deps.scale.reachable = true
        connectScale(deps)
        until("换上补上的包装箱") { vm.ui.value.tare != null && vm.ui.value.tareSync == TareSync.Sent }
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun restoredDraftOfABlockedOrderTakesTheBoxAddedSince() = flow { deps, vm ->
        // 挡住时 APP 被系统回收：草稿里没有皮重；其间管理员给规则补上了包装箱
        deps.sessionStore.save(
            Session(
                batchNo = "SG20261116-1",
                farmer = Pick(11, "李四"), product = Pick(21, "粉蛋"), spec = Pick(31, "360枚/箱"),
                warehouse = Pick(41, "1号仓库"), rule = Pick(OLD_RULE_ID, "粉蛋旧收购方案"),
                tare = null, stdNet = Jin.of(45.0),
            ),
        )
        oldRuleHasBox = true
        connectScale(deps)
        vm.startFromDraft()
        until("恢复称重") { vm.ui.value.ready }
        settle(500)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)
    }

    /** 挡住时秤断开，手工加一箱（净重人录，皮重 0），秤恢复。 */
    private suspend fun TestScope.addManualBoxWhileScaleIsOff(deps: Deps, vm: ReceivingViewModel) {
        deps.scale.reachable = false
        runCurrent()
        vm.addManual(46.5)
        deps.scale.reachable = true
        connectScale(deps)
        until("重连后清掉秤里的旧皮重") { vm.ui.value.tareSync == TareSync.Sent }
        settle(500)
        val manual = vm.ui.value.boxes.single()
        assertTrue(manual.manual)
        assertEquals(Jin.ZERO, manual.tare)
        assertNull(vm.ui.value.tare)
        assertEquals(TareCard.MISSING_BOX, vm.ui.value.tareCard)
    }

    /** 秤上放一箱、拿下：这一箱按 2号包装箱（2斤）扣皮记下，手工那箱不变。 */
    private fun TestScope.weighsOneBoxWithTheRulesBox(deps: Deps, vm: ReceivingViewModel) {
        deps.scale.placeOneBox(4650)
        settle()
        deps.scale.removeLoad()
        settle(500)
        val (manual, weighed) = vm.ui.value.boxes
        assertEquals(Jin.of(46.5), manual.net)
        assertEquals(Jin.ZERO, manual.tare)
        assertEquals(Jin.of(46.5), weighed.net)
        assertEquals(Jin.of(2.0), weighed.tare)
    }

    @Test
    fun changingTheRuleAfterAManualBoxStillTakesTheNewRulesBox() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        addManualBoxWhileScaleIsOff(deps, vm)

        vm.loadRuleSheet()
        until("规则弹层读完") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.candidates.isNotEmpty() }
        vm.chooseRule(BOX_RULE_ID)
        until("弹层刷新") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.boundRuleId == BOX_RULE_ID }
        settle(500)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareSync.Sent, vm.ui.value.tareSync)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), deps.sessionStore.load()?.tare)

        weighsOneBoxWithTheRulesBox(deps, vm)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun boxAddedInWebIsPickedUpOnReconnectEvenAfterAManualBox() = flow { deps, vm ->
        start(deps, vm, OLD_RULE_ID, "粉蛋旧收购方案")
        addManualBoxWhileScaleIsOff(deps, vm)

        oldRuleHasBox = true
        deps.scale.reachable = false
        runCurrent()
        deps.scale.reachable = true
        connectScale(deps)
        until("换上补上的包装箱") { vm.ui.value.tare != null && vm.ui.value.tareSync == TareSync.Sent }
        settle(500)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        weighsOneBoxWithTheRulesBox(deps, vm)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun restoredBlockedDraftWithAManualBoxTakesTheBoxAddedSince() = flow { deps, vm ->
        deps.sessionStore.save(
            Session(
                batchNo = "SG20261116-1",
                farmer = Pick(11, "李四"), product = Pick(21, "粉蛋"), spec = Pick(31, "360枚/箱"),
                warehouse = Pick(41, "1号仓库"), rule = Pick(OLD_RULE_ID, "粉蛋旧收购方案"),
                tare = null, stdNet = Jin.of(45.0),
            ).addManual(Jin.of(46.5)),
        )
        oldRuleHasBox = true
        connectScale(deps)
        vm.startFromDraft()
        until("恢复称重") { vm.ui.value.ready }
        settle(500)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        weighsOneBoxWithTheRulesBox(deps, vm)
    }

    /** FB-3：已经按秤记过箱的单，汇总页换规则不改皮重。 */
    @Test
    fun changingTheRuleAfterAWeighedBoxKeepsTheTare() = flow { deps, vm ->
        start(deps, vm, BOX_RULE_ID, "粉蛋360收购方案")
        deps.scale.placeOneBox(4650)
        settle()
        deps.scale.removeLoad()
        settle(500)
        assertEquals(1, vm.ui.value.boxes.size)

        vm.loadRuleSheet()
        until("规则弹层读完") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.candidates.isNotEmpty() }
        vm.chooseRule(OLD_RULE_ID)
        until("弹层刷新") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.boundRuleId == OLD_RULE_ID }
        settle(500)
        assertEquals(Tare(Jin.of(2.0), "2号包装箱"), vm.ui.value.tare)
        assertEquals(TareSync.Sent, vm.ui.value.tareSync)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)

        deps.scale.placeOneBox(4600)
        settle()
        assertEquals(Jin.of(2.0), vm.ui.value.boxes.last().tare)
        assertEquals(2, vm.ui.value.boxes.size)
        assertEquals(emptyList(), contract.violations.toList())
    }

    private companion object {
        const val BOX_RULE_ID = 61L
        const val OLD_RULE_ID = 64L

        /** 规则视图：[box] 为 true 时引用 2号包装箱（2斤），否则没有包装箱（改版前的旧规则）。 */
        fun rule(id: Long, name: String, box: Boolean) =
            """{"id":$id,"name":"$name","kind":"BUY","productId":21,"productName":"粉蛋","specId":31,"specName":"360枚/箱",
                "stdNetJin":45,${if (box) """"tareBoxId":51,"tareName":"2号包装箱","tareJin":2,""" else ""}"lossJin":0,
                "coef":1,"enabled":true}"""

        val BOOTSTRAP = """{
            "date":"2026-11-16",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[{"id":31,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":180}],
            "warehouses":[{"id":41,"name":"1号仓库"}],
            "tares":[{"id":51,"name":"2号包装箱","tareJin":2}],
            "settings":{"round.mode":"half","print.timing":"per-box"},
            "options":{"scale.tare-by":"scale","scale.reading-is-net":"true","scale.stable-by":"sdk",
                "weigh.record-by":"auto","weigh.merge-detect":"auto","print.enabled":"off"}
        }"""
    }
}
