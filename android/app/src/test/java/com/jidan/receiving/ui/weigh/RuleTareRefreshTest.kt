package com.jidan.receiving.ui.weigh

import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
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
 * FB-3：管理员在 Web 改了包装箱的皮重，APP 不重启，新开的单按新皮重称；没提交的单仍按当时的皮重（0.2.2-1.1）。
 *
 * 真跑 `ReceivingViewModel`、`WeighController`，秤是 `FakeScale`，bootstrap 由 MockWebServer 按 `api/openapi.json` 的形状回放。
 * 秤和后端都是模拟的，未经实物验证。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RuleTareRefreshTest {

    private lateinit var server: MockWebServer
    private lateinit var contract: OpenApiContract
    private lateinit var draftDir: File

    /** Web「规格与皮重」里 2号箱 此刻的皮重（斤）。 */
    @Volatile
    private var box2Jin = 4

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        contract = OpenApiContract(File("../../api/openapi.json").also { check(it.exists()) { "找不到 api/openapi.json" } })
        draftDir = Files.createTempDirectory("rule-tare").toFile()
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
            contract.checkRequest(method, path, request.body.readUtf8())
            val reply = when ("$method $path") {
                "GET /api/app/bootstrap" -> bootstrap(box2Jin)
                "POST /api/batches" -> """{"batchNo":"SG20261116-1","date":"2026-11-16"}"""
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

    /** 建单页在 2号箱 还是 4斤 时选了规则：照 `CreateViewModel.commitHeader` 写下的表头。 */
    private fun Deps.pickRuleWhileBox2Was4() {
        orderDraft.update {
            it.copy(
                farmer = Pick(11, "李四"),
                farmerPhone = "13603511234",
                rule = Pick(RULE_ID, "粉蛋李四收购定价方案"),
                tare = Tare(Jin.of(4.0), "2号箱"),
                tareId = BOX2_ID,
                product = Pick(21, "粉蛋"),
                spec = Pick(31, "360枚/箱"),
                stdNetCents = 4500,
                warehouse = Pick(41, "1号仓库"),
            )
        }
    }

    private suspend fun TestScope.connectDevices(deps: Deps) {
        val a = launch { deps.scale.connect(FakeScale.MINE_ID) }
        val b = launch { deps.printer.connect(FakePrinter.MINE_ID) }
        advanceTimeBy(FakeScale.CONNECT_MS + 1)
        runCurrent()
        a.join()
        b.join()
        assertEquals(LinkStatus.CONNECTED, deps.scale.linkStatus.value)
    }

    /** 接口回放走真的线程：一边跑虚拟时间里排好的任务，一边真等一小会儿。 */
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

    /** 放一箱 46.5斤 的蛋，箱子是 Web 上此刻登记的 2号箱，拿走，等它记进流水。 */
    private fun TestScope.weighOneBox(deps: Deps) {
        deps.scale.placeOneBox(4650, boxTareCenti = box2Jin * 100)
        settle()
        deps.scale.removeLoad()
        settle(500)
    }

    /** 每个 ViewModel 在测试结束时清掉：viewModelScope 里有 tick，不取消的话 `runTest` 收尾会空转。 */
    private fun flow(block: suspend TestScope.(Deps, () -> ReceivingViewModel) -> Unit) = runTest {
        val deps = Deps(backgroundScope)
        val stores = mutableListOf<androidx.lifecycle.ViewModelStore>()
        val newVm = {
            stores.forEach { it.clear() }
            ReceivingViewModel(deps, clock = { currentTime }).also { vm ->
                stores += androidx.lifecycle.ViewModelStore().also { it.put("vm", vm) }
            }
        }
        try {
            block(deps, newVm)
        } finally {
            stores.forEach { it.clear() }
        }
    }

    @Test
    fun newOrderUsesTheTareTheRuleHasNowNotTheOneSeenOnTheCreatePage() = flow { deps, newVm ->
        deps.pickRuleWhileBox2Was4()
        box2Jin = 5 // 管理员在 Web 把 2号箱 改成 5斤；APP 没重启
        connectDevices(deps)
        val vm = newVm()
        vm.startFromDraft()
        until("进入称重") { vm.ui.value.ready }

        assertEquals(Tare(Jin.of(5.0), "2号箱"), vm.ui.value.tare)
        weighOneBox(deps)
        val box = vm.ui.value.boxes.single()
        assertEquals(Jin.of(5.0), box.tare)
        assertEquals(Jin.of(46.5), box.net)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun unsubmittedOrderKeepsTheTareItWasWeighedWith() = flow { deps, newVm ->
        deps.pickRuleWhileBox2Was4()
        box2Jin = 5
        connectDevices(deps)
        val first = newVm()
        first.startFromDraft()
        until("进入称重") { first.ui.value.ready }
        weighOneBox(deps)
        assertEquals(1, first.ui.value.boxes.size)

        // 管理员把 2号箱 改回 4斤；APP 重启后继续刚才那张未提交的单（从本地草稿恢复）
        box2Jin = 4
        val again = newVm()
        again.startFromDraft()
        until("恢复称重") { again.ui.value.ready }

        assertEquals(Tare(Jin.of(5.0), "2号箱"), again.ui.value.tare)
        val box = again.ui.value.boxes.single()
        assertEquals(Jin.of(5.0), box.tare)
        assertEquals(Jin.of(46.5), box.net)
        assertEquals(emptyList(), contract.violations.toList())
    }

    private companion object {
        const val RULE_ID = 61L
        const val BOX2_ID = 51L

        /** 规则 61 引用 2号箱；规则视图里的皮重是后端现读的包装箱皮重（`RuleService`）。 */
        fun bootstrap(box2Jin: Int) = """{
            "date":"2026-11-16",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[{"id":31,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":180}],
            "warehouses":[{"id":41,"name":"1号仓库"}],
            "tares":[{"id":$BOX2_ID,"name":"2号箱","tareJin":$box2Jin}],
            "settings":{"round.mode":"half","print.timing":"per-box"},
            "options":{"scale.tare-by":"scale","scale.reading-is-net":"true","scale.stable-by":"sdk",
                "weigh.record-by":"auto","weigh.merge-detect":"auto","print.enabled":"on"},
            "rules":[{"id":$RULE_ID,"name":"粉蛋李四收购定价方案","kind":"BUY","productId":21,"productName":"粉蛋",
                "specId":31,"specName":"360枚/箱","stdNetJin":45,"tareBoxId":$BOX2_ID,"tareName":"2号箱",
                "tareJin":$box2Jin,"lossJin":0,"coef":1,"enabled":true}]
        }"""
    }
}
