package com.jidan.receiving.ui.create

import com.jidan.receiving.core.Pick
import com.jidan.receiving.data.ApiClient
import com.jidan.receiving.data.AppVersion
import com.jidan.receiving.data.AuthRepository
import com.jidan.receiving.data.CatalogRepository
import com.jidan.receiving.data.FarmerDto
import com.jidan.receiving.data.NamedDto
import com.jidan.receiving.data.OrderDraftStore
import com.jidan.receiving.ui.weigh.OpenApiContract
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
 * FB-3 第 2 轮：建单页每次回到前台（锁屏、来电、按 Home 再回来）都重新取目录，
 * 只换规则、规格、仓库这些目录数据，磅秤员已选的农户、规则、仓库不变；选中的项不在新目录里了才退回默认。
 *
 * 真跑 `CreateViewModel`，bootstrap 由 MockWebServer 按 `api/openapi.json` 的形状回放。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CreateViewModelTest {

    private lateinit var server: MockWebServer
    private lateinit var contract: OpenApiContract

    /** Web 上此刻下发的仓库、启用的规则（都是粉蛋 360枚/箱、用 2号箱），和 2号箱 的皮重（斤）。 */
    @Volatile private var warehouses = listOf(WH1, WH2)

    @Volatile private var rules = mapOf(LI_SI_RULE to "粉蛋李四收购定价方案", GENERAL_RULE to "粉蛋360通用收购方案")

    @Volatile private var box2Jin = 4
    private val bootstraps = AtomicInteger()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        contract = OpenApiContract(File("../../api/openapi.json").also { check(it.exists()) { "找不到 api/openapi.json" } })
        server = MockWebServer()
        server.dispatcher = replay
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private val replay = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val method = request.method.orEmpty()
            val path = request.path.orEmpty().substringBefore('?')
            val reply = when ("$method $path") {
                "GET /api/app/bootstrap" -> bootstrap()
                "GET /api/farmers/recent" -> "[]"
                // 查新版本：失败时建单页不显示更新入口，与这里要测的无关
                else -> return MockResponse().setResponseCode(404)
                    .setBody("""{"code":"NOT_FOUND","message":"没有这个接口：$method $path"}""")
            }
            contract.checkRequest(method, path, request.body.readUtf8())
            contract.checkResponse(method, path, reply)
            if (path == "/api/app/bootstrap") bootstraps.incrementAndGet()
            return MockResponse().setHeader("Content-Type", "application/json").setBody(reply)
        }
    }

    private inner class Deps : CreateDeps {
        private val client = ApiClient(baseUrl = { server.url("/").toString() }, token = { "test-token" }, onUnauthenticated = {})
        override val operatorName = "张师傅"
        override val catalog = CatalogRepository(client)
        override val orderDraft = OrderDraftStore()
        override var findFarmerByName = false

        /** 上一单用的是 1号仓库。 */
        override var lastWarehouseId: Long? = WH1.id
        override suspend fun appVersion(): AppVersion = AuthRepository(client).appVersion()
    }

    /** 建单页回到前台：`CreateFragment.onResume` 调 [CreateViewModel.loadCatalog]，等这次取到的目录落进界面状态。 */
    private suspend fun TestScope.comeToForeground(vm: CreateViewModel) {
        val n = bootstraps.get() + 1
        vm.loadCatalog()
        until("取到目录") { bootstraps.get() == n && !vm.ui.value.loading }
    }

    /** 接口回放走真的线程：一边跑排好的任务，一边真等一小会儿。 */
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

    /** 选好农户李四、粉蛋李四的规则，把仓库从默认的 1号仓库 改成 2号仓库。 */
    private fun CreateViewModel.pickLiSiInWarehouse2() {
        selectFarmer(FarmerDto(id = 11, name = "李四", phones = listOf("13603511234")))
        selectRule(ui.value.rules.first { it.id == LI_SI_RULE })
        selectWarehouse(WH2)
    }

    @Test
    fun comingBackToTheForegroundKeepsWhatWasPicked() = runTest {
        val deps = Deps()
        val vm = CreateViewModel(deps)
        comeToForeground(vm)
        assertEquals(WH1.id, vm.ui.value.warehouseId) // 没选过仓库：默认上一单的
        vm.pickLiSiInWarehouse2()

        box2Jin = 5 // 管理员在 Web 把 2号箱 改成 5斤
        comeToForeground(vm) // 按 Home 再回到 APP

        val s = vm.ui.value
        assertEquals(CreatePicks(farmerId = 11, ruleId = LI_SI_RULE, warehouseId = WH2.id), s.picks)
        assertEquals(listOf("李四", "13603511234", WH2.name), listOf(s.farmerName, s.farmerPhone, s.warehouseName))
        assertEquals(5.0, s.rule?.tareJin) // 目录照样换成新的
        assertTrue(vm.commitHeader())
        assertEquals(Pick(WH2.id, WH2.name), deps.orderDraft.header.value.warehouse)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun pickGoneFromTheCatalogFallsBackToTheDefault() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        // Web 上停用了这条规则，2号仓库 也不再下发
        rules = rules - LI_SI_RULE
        warehouses = listOf(WH1)
        comeToForeground(vm)

        val s = vm.ui.value
        assertEquals(CreatePicks(farmerId = 11, ruleId = null, warehouseId = WH1.id), s.picks)
        assertEquals(WH1.name, s.warehouseName)
        assertEquals(emptyList(), contract.violations.toList())
    }

    private fun bootstrap(): String {
        val wh = warehouses.joinToString(",") { """{"id":${it.id},"name":"${it.name}"}""" }
        val rules = rules.entries.joinToString(",") { (id, name) ->
            """{"id":$id,"name":"$name","kind":"BUY","productId":21,"productName":"粉蛋",
                "specId":31,"specName":"360枚/箱","stdNetJin":45,"tareBoxId":$BOX2_ID,"tareName":"2号箱",
                "tareJin":$box2Jin,"lossJin":0,"coef":0.5,"enabled":true}"""
        }
        return """{
            "date":"2026-11-16",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[{"id":31,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":180}],
            "warehouses":[$wh],
            "tares":[{"id":$BOX2_ID,"name":"2号箱","tareJin":$box2Jin}],
            "settings":{"round.mode":"half"},
            "options":{},
            "rules":[$rules]
        }"""
    }

    private companion object {
        const val LI_SI_RULE = 61L
        const val GENERAL_RULE = 62L
        const val BOX2_ID = 51L
        val WH1 = NamedDto(41, "1号仓库")
        val WH2 = NamedDto(42, "2号仓库")
    }
}
