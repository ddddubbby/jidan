package com.jidan.receiving.ui.weigh

import com.jidan.receiving.core.Pick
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
 * FB-11 第 2 轮：屏幕旋转、改字号让 Activity 重建时，称重页是新建的，`ReceivingViewModel` 还是原来那个。
 * 新的称重页画出当前状态，不能把上一句再说一遍；新开一单的第一句也不能被上一单吞掉。
 *
 * 真跑 `ReceivingViewModel`、`WeighController`，秤是 `FakeScale`，后端由 MockWebServer 回放。
 * [Page] 照称重页每次重画那样问一次要说什么；建一个新的 [Page] 就是页面重建。未经实物验证。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WeighVoiceRecreateTest {

    private lateinit var server: MockWebServer
    private lateinit var contract: OpenApiContract
    private lateinit var draftDir: File

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        contract = OpenApiContract(File("../../api/openapi.json").also { check(it.exists()) { "找不到 api/openapi.json" } })
        draftDir = Files.createTempDirectory("weigh-voice").toFile()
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
                "GET /api/app/bootstrap" -> BOOTSTRAP
                "GET /api/rules" -> "[$RULE]"
                "POST /api/batches" -> """{"batchNo":"SG20261116-1","date":"2026-11-16"}"""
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

    /** 称重页：每次重画问一次要说什么，说出来的记进 [spoken]（几个页面共用一份，就是磅秤员听到的）。 */
    private class Page(private val vm: ReceivingViewModel, private val spoken: MutableList<String>) {
        fun render() {
            vm.takeSpeech(vm.ui.value)?.let { spoken += it }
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

    /** 建单页选好四项、秤连着，点“开始收蛋”，等进入称重页。 */
    private suspend fun TestScope.startOrder(deps: Deps, vm: ReceivingViewModel) {
        deps.orderDraft.update {
            it.copy(
                farmer = Pick(11, "李四"),
                rule = Pick(RULE_ID, "粉蛋360收购方案"),
                product = Pick(21, "粉蛋"),
                spec = Pick(31, "360枚/箱"),
                stdNetCents = 4500,
                warehouse = Pick(41, "1号仓库"),
            )
        }
        if (deps.scale.linkStatus.value != LinkStatus.CONNECTED) {
            val a = launch { deps.scale.connect(FakeScale.MINE_ID) }
            advanceTimeBy(FakeScale.CONNECT_MS + 1)
            runCurrent()
            a.join()
        }
        vm.startFromDraft()
        until("进入称重") { vm.ui.value.ready && vm.ui.value.tareSync == TareSync.Sent }
        settle(500)
        assertEquals(WeighPhase.EMPTY, vm.ui.value.phase)
    }

    @Test
    fun recreatingThePageDoesNotRepeatWhatWasSaid() = flow { deps, vm ->
        val spoken = mutableListOf<String>()
        var page = Page(vm, spoken)
        startOrder(deps, vm)
        page.render() // 开单时秤本来就空：不说

        deps.scale.placeOneBox(4650)
        settle()
        page.render()
        assertEquals(WeighPhase.RECORDED, vm.ui.value.phase)

        // 箱子还在秤上：转屏、改字号各重建一次
        page = Page(vm, spoken).also { it.render() }
        page = Page(vm, spoken).also { it.render() }
        assertEquals(listOf("第 1 箱已记录"), spoken)

        deps.scale.removeLoad()
        settle()
        page.render()
        page = Page(vm, spoken).also { it.render() } // 空秤时重建

        deps.scale.placeOneBox(4600)
        settle()
        page.render()
        page = Page(vm, spoken).also { it.render() }

        assertEquals(listOf("第 1 箱已记录", "空秤", "第 2 箱已记录"), spoken)
    }

    @Test
    fun aNewOrderStartsWithNothingSaid() = flow { deps, vm ->
        val spoken = mutableListOf<String>()
        val page = Page(vm, spoken)
        startOrder(deps, vm)
        page.render()
        deps.scale.placeOneBox(4650)
        settle()
        page.render()
        // 磅秤员不在称重页时把箱拿下（比如在汇总页），然后放弃这一单
        deps.scale.removeLoad()
        settle()
        vm.abandon()

        // 新开一单：开单时的空秤不说，第一箱照常说
        val next = Page(vm, spoken)
        startOrder(deps, vm)
        next.render()
        deps.scale.placeOneBox(4650)
        settle()
        next.render()

        assertEquals(listOf("第 1 箱已记录", "第 1 箱已记录"), spoken)
    }

    private companion object {
        const val RULE_ID = 61L

        val RULE = """{"id":$RULE_ID,"name":"粉蛋360收购方案","kind":"BUY","productId":21,"productName":"粉蛋",
            "specId":31,"specName":"360枚/箱","stdNetJin":45,"tareBoxId":51,"tareName":"2号包装箱","tareJin":2,
            "lossJin":0,"coef":1,"enabled":true}"""

        val BOOTSTRAP = """{
            "date":"2026-11-16",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[{"id":31,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":180}],
            "warehouses":[{"id":41,"name":"1号仓库"}],
            "tares":[{"id":51,"name":"2号包装箱","tareJin":2}],
            "settings":{"round.mode":"half","print.timing":"per-box"},
            "options":{"scale.tare-by":"scale","scale.reading-is-net":"true","scale.stable-by":"sdk",
                "weigh.record-by":"auto","weigh.merge-detect":"auto","print.enabled":"off"},
            "rules":[$RULE]
        }"""
    }
}
