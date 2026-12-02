package com.jidan.receiving.ui.weigh

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.Tare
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
 * FB-13b：每箱记下称重时间，写进草稿，提交时带上；Web 逐箱流水按它显示。
 *
 * 真跑 `ReceivingViewModel`、`WeighController`，秤是 `FakeScale`，后端由 MockWebServer 按 `api/openapi.json` 的形状回放。
 * 时钟是虚拟的：进入称重页那一刻是北京时间 2026-12-02 08:01:00。秤和后端都是模拟的，未经实物验证。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WeighedAtFlowTest {

    private lateinit var server: MockWebServer
    private lateinit var contract: OpenApiContract
    private lateinit var draftDir: File
    private val submits = java.util.concurrent.CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        contract = OpenApiContract(File("../../api/openapi.json").also { check(it.exists()) { "找不到 api/openapi.json" } })
        draftDir = Files.createTempDirectory("weighed-at").toFile()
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

    private val replay = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val method = request.method.orEmpty()
            val path = request.path.orEmpty().substringBefore('?')
            val body = request.body.readUtf8()
            contract.checkRequest(method, path, body)
            val reply = when ("$method $path") {
                "GET /api/app/bootstrap" -> BOOTSTRAP
                "POST /api/batches" -> """{"batchNo":"SG20261202-1","date":"2026-12-02"}"""
                "POST /api/orders/quote" -> QUOTE
                "POST /api/orders" -> SUBMITTED.also { submits += body }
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

    /**
     * 北京时间 08:01:00 对应的虚拟时间，进入称重页时定下。
     * `until` 真等接口时虚拟时间会往前走，走多少不固定，所以不用虚拟时间 0 对齐。
     */
    private var zero = 0L

    /** 走到北京时间 08:01:00 之后 [ms] 毫秒。 */
    private fun TestScope.at(ms: Long) {
        check(zero + ms > currentTime) { "已过 08:01:00 之后 $ms 毫秒：${currentTime - zero}" }
        settle(zero + ms - currentTime)
    }

    private fun flow(block: suspend TestScope.(Deps, ReceivingViewModel, List<ReceivingNav>) -> Unit) = runTest {
        val deps = Deps(backgroundScope)
        val vm = ReceivingViewModel(deps, clock = { T0 + currentTime - zero })
        val store = androidx.lifecycle.ViewModelStore().also { it.put("vm", vm) }
        val navs = java.util.concurrent.CopyOnWriteArrayList<ReceivingNav>()
        backgroundScope.launch { vm.nav.collect { navs += it } }
        runCurrent()
        try {
            block(deps, vm, navs)
        } finally {
            store.clear()
        }
    }

    /** 连上秤，开单（新单按建单页写的表头，恢复草稿时表头为空），等进入称重页、皮重下发；此刻是北京时间 08:01:00。 */
    private suspend fun TestScope.start(deps: Deps, vm: ReceivingViewModel) {
        val a = launch { deps.scale.connect(FakeScale.MINE_ID) }
        advanceTimeBy(FakeScale.CONNECT_MS + 1)
        runCurrent()
        a.join()
        assertEquals(LinkStatus.CONNECTED, deps.scale.linkStatus.value)
        vm.startFromDraft()
        until("进入称重") { vm.ui.value.ready }
        settle(500)
        assertEquals(TareSync.Sent, vm.ui.value.tareSync)
        zero = currentTime
    }

    private fun Deps.pickRule() = orderDraft.update {
        it.copy(
            farmer = Pick(11, "李四"),
            rule = Pick(RULE_ID, "粉蛋360收购方案"),
            product = Pick(21, "粉蛋"),
            spec = Pick(31, "360枚/箱"),
            stdNetCents = 4500,
            warehouse = Pick(41, "1号仓库"),
        )
    }

    /** 秤上放 [nets]（一次放几箱就几个），等记下，再拿下。 */
    private fun TestScope.weigh(deps: Deps, vararg nets: Int) {
        deps.scale.placeBoxes(nets.toList())
        settle()
        deps.scale.removeLoad()
        settle(500)
    }

    /** 确认计量、等计价，提交，返回提交接口收到的每箱。 */
    private suspend fun TestScope.submit(vm: ReceivingViewModel, navs: List<ReceivingNav>): List<JsonObject> {
        vm.onConfirmWeighing()
        until("计价回来") { vm.summary.value.quote != null }
        assertTrue(vm.summary.value.canSubmit)
        vm.submitOrder()
        until("提交完成") { navs.contains(ReceivingNav.ToDone) }
        assertEquals(emptyList(), contract.violations.toList())
        return JsonParser.parseString(submits.single()).asJsonObject.getAsJsonArray("boxes").map { it.asJsonObject }
    }

    private fun List<JsonObject>.weighedAt() = map { if (it.has("weighedAt")) it.get("weighedAt").asString else null }

    @Test
    fun threeBoxesSecondsApartGoUpWithTheirBeijingTimes() = flow { deps, vm, navs ->
        deps.pickRule()
        start(deps, vm)
        at(10_000)
        weigh(deps, 4650)
        at(15_000)
        weigh(deps, 4600)
        at(20_000)
        weigh(deps, 4580)
        assertEquals(3, vm.ui.value.boxes.size)

        val boxes = submit(vm, navs)
        // 秤读数稳定（放上后 0.9 秒）那一刻记下
        assertEquals(listOf("2026-12-02T08:01:10", "2026-12-02T08:01:15", "2026-12-02T08:01:20"), boxes.weighedAt())
        // 皮重名与皮重值是规则的包装箱
        assertEquals(List(3) { "2号包装箱" }, boxes.map { it.get("tareName").asString })
        assertEquals(List(3) { 2.0 }, boxes.map { it.get("tareJin").asDouble })
    }

    @Test
    fun boxesTogetherManualAddAndReweighEachTakeTheirOwnMoment() = flow { deps, vm, navs ->
        deps.pickRule()
        start(deps, vm)
        // 一次放两箱：两箱是同一次称重
        at(10_000)
        weigh(deps, 4650, 4650)
        assertEquals(listOf(1, 1), vm.ui.value.boxes.map { it.group })
        // 手工加一箱：录入那一刻
        at(30_000)
        vm.addManual(46.0)
        // 重称第 1 箱：重称那一刻，同组的第 2 箱不变
        at(40_000)
        vm.startReweigh(1)
        weigh(deps, 4600)
        assertEquals(Jin.of(46.0), vm.ui.value.boxes[0].net)

        val boxes = submit(vm, navs)
        assertEquals(listOf("2026-12-02T08:01:40", "2026-12-02T08:01:10", "2026-12-02T08:01:30"), boxes.weighedAt())
    }

    @Test
    fun draftFromBeforeWeighingTimesStillSubmitsAndNewBoxesGetTimes() = flow { deps, vm, navs ->
        // 改版前写的草稿：两箱，没有 weighedAt 键
        val old = Session(
            batchNo = "SG20261202-1",
            farmer = Pick(11, "李四"), product = Pick(21, "粉蛋"), spec = Pick(31, "360枚/箱"), warehouse = Pick(41, "1号仓库"),
            tare = Tare(Jin.of(2.0), "2号包装箱"), stdNet = Jin.of(45.0), rule = Pick(RULE_ID, "粉蛋360收购方案"),
        ).addManual(Jin.of(46.5)).addManual(Jin.of(46.0)).toJson().replace(",\"weighedAt\":null", "")
        check("weighedAt" !in old)
        File(draftDir, "receiving_draft.json").writeText(old)

        start(deps, vm)
        assertEquals(2, vm.ui.value.boxes.size)
        at(10_000)
        weigh(deps, 4650)

        val boxes = submit(vm, navs)
        assertEquals(listOf(1, 2, 3), boxes.map { it.get("seq").asInt })
        assertEquals(listOf(null, null, "2026-12-02T08:01:10"), boxes.weighedAt())
    }

    private companion object {
        /** 北京时间 2026-12-02 08:01:00（UTC 00:01:00）。 */
        const val T0 = 1_796_169_660_000L
        const val RULE_ID = 61L

        val BOOTSTRAP = """{
            "date":"2026-12-02",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[{"id":31,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":180}],
            "warehouses":[{"id":41,"name":"1号仓库"}],
            "tares":[{"id":51,"name":"2号包装箱","tareJin":2}],
            "settings":{"round.mode":"half","print.timing":"per-box"},
            "options":{"scale.tare-by":"scale","scale.reading-is-net":"true","scale.stable-by":"sdk",
                "weigh.record-by":"auto","weigh.merge-detect":"auto","print.enabled":"off"},
            "rules":[{"id":61,"name":"粉蛋360收购方案","kind":"BUY","productId":21,"productName":"粉蛋","specId":31,
                "specName":"360枚/箱","stdNetJin":45,"tareBoxId":51,"tareName":"2号包装箱","tareJin":2,"lossJin":0,
                "coef":1,"enabled":true}]
        }"""

        // 计价与提交结果只为走完流程，数字不在本测试的范围
        val QUOTE = """{"boxCount":3,"totalJin":138.3,"rawAvgJin":46.1,"avgJin":46,"standardNetJin":45,
            "basePrice":180,"ruleId":61,"ruleName":"粉蛋360收购方案","coefficient":1,"tailJin":1,"priceDiff":1,
            "unitPrice":181,"amount":543,"roundMode":"HALF","issues":[]}"""

        val SUBMITTED = """{"id":1001,"code":"RK20261202001","batchNo":"SG20261202-1","status":"PENDING","source":"APP",
            "boxCount":3,"totalNetJin":138.3,"avgJin":46,"submittedPrice":181,"submittedAmount":543}"""
    }
}
