package com.jidan.receiving.ui.create

import com.jidan.receiving.core.Pick
import com.jidan.receiving.data.ApiClient
import com.jidan.receiving.data.AppVersion
import com.jidan.receiving.data.AuthRepository
import com.jidan.receiving.data.CatalogRepository
import com.jidan.receiving.data.FarmerDto
import com.jidan.receiving.data.NamedDto
import com.jidan.receiving.data.OrderDraftStore
import com.google.gson.JsonParser
import com.jidan.receiving.ui.weigh.OpenApiContract
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
 * FB-1：选好规则后显示今日行情，磅秤员可以改当日这个规格的基准价；日期用服务器下发的当日。
 *
 * 真跑 `CreateViewModel`，bootstrap 与基准价接口由 MockWebServer 按 `api/openapi.json` 的形状回放。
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

    /** 服务器当日 360枚/箱 的基准价（没录为 null）与各规则当日单独改过的行情价；后端存基准价时同规格的单独价复位（0.2.2-1.2）。 */
    @Volatile private var base360: Double? = 180.0
    private val ownPrices = ConcurrentHashMap<Long, Double>()

    /** 收到的 `PUT /api/base-prices` 请求体。 */
    private val basePricePuts = CopyOnWriteArrayList<String>()

    /** 不为空时，`PUT /api/base-prices` 回这个错（状态码与响应体），不改价。 */
    @Volatile private var basePriceRefusal: Pair<Int, String>? = null

    /** 测试放行前，`PUT /api/base-prices` 的回复压着不发（看保存中的样子）。 */
    @Volatile private var basePriceGate: CountDownLatch? = null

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
            val body = request.body.readUtf8()
            val key = "$method $path"
            // 查新版本：失败时建单页不显示更新入口，与这里要测的无关
            if (key !in REPLAYED) {
                return MockResponse().setResponseCode(404)
                    .setBody("""{"code":"NOT_FOUND","message":"没有这个接口：$key"}""")
            }
            contract.checkRequest(method, path, body)
            if (key == "PUT /api/base-prices") {
                basePricePuts += body
                basePriceGate?.await(20, TimeUnit.SECONDS)
                basePriceRefusal?.let { (code, err) -> return MockResponse().setResponseCode(code).setBody(err) }
            }
            val reply = when (key) {
                "GET /api/app/bootstrap" -> bootstrap()
                "GET /api/farmers/recent" -> "[]"
                else -> saveBasePrice(body)
            }
            contract.checkResponse(method, path, reply)
            if (path == "/api/app/bootstrap") bootstraps.incrementAndGet()
            return MockResponse().setHeader("Content-Type", "application/json").setBody(reply)
        }
    }

    /** 后端存基准价：覆盖这一天这个规格的价，同规格规则这一天单独改过的行情价复位（这里的规则都是 360枚/箱）。 */
    private fun saveBasePrice(body: String): String {
        val form = JsonParser.parseString(body).asJsonObject
        check(form.get("specId").asLong == SPEC_360) { "回放只有 360枚/箱" }
        val price = form.get("price").asBigDecimal
        base360 = price.toDouble()
        val reset = ownPrices.size
        ownPrices.clear()
        return """{"specId":$SPEC_360,"specName":"360枚/箱","stdNetJin":45,"price":$price,"prevPrice":178,
            "ruleCount":${rules.size},"resetCount":$reset}"""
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

    // ---------------------------------------------------------------- FB-1 今日行情

    /** 点“改价”：等弹层里的保存跑完（成功关弹层，失败留着显示原话）。 */
    private suspend fun TestScope.save(vm: CreateViewModel, input: String) {
        vm.onPriceInput(input)
        vm.savePrice()
        until("保存跑完") { vm.ui.value.priceEdit?.saving != true }
    }

    private fun price(json: String): BigDecimal = JsonParser.parseString(json).asJsonObject.get("price").asBigDecimal

    @Test
    fun marketAppearsOnlyOnceARuleIsPicked() = runTest {
        ownPrices[LI_SI_RULE] = 170.0 // 管理员在 Web 把这条规则今日单独改成了 170
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)

        assertNull(vm.ui.value.market)
        vm.editPrice()
        assertNull(vm.ui.value.priceEdit) // 没选规则：没有入口，点了也不开

        vm.selectRule(vm.ui.value.rules.first { it.id == LI_SI_RULE })
        assertEquals(Market(SPEC_360, "360枚/箱", SERVER_DAY, 180.0, 170.0), vm.ui.value.market)
        vm.selectRule(vm.ui.value.rules.first { it.id == GENERAL_RULE })
        assertEquals(Market(SPEC_360, "360枚/箱", SERVER_DAY, 180.0, null), vm.ui.value.market)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 验收场景：今日 180，规则 1 单独改为 170；磅秤员改成 185，规则 1 复位到 185。 */
    @Test
    fun raisingTodayTo185SendsTheServersDayAndShowsTheResetPrice() = runTest {
        ownPrices[LI_SI_RULE] = 170.0
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        vm.editPrice()
        assertEquals("180", vm.ui.value.priceEdit?.input) // 打开时填好今日的基准价
        vm.savePrice()
        assertEquals(PriceInput.Blocked.UNCHANGED, vm.ui.value.priceEdit?.check)
        assertEquals(emptyList(), basePricePuts.toList()) // 没改价不存：存一次就会复位规则 1 的 170

        save(vm, "185")

        val sent = JsonParser.parseString(basePricePuts.single()).asJsonObject
        // 日期是 bootstrap 下发的服务器当日，不是手机今天的日期
        assertEquals(SERVER_DAY.toString(), sent.get("date").asString)
        assertEquals(SPEC_360, sent.get("specId").asLong)
        assertEquals(0, BigDecimal("185").compareTo(price(basePricePuts.single())))
        val s = vm.ui.value
        assertNull(s.priceEdit) // 存好了，弹层关
        assertEquals(Market(SPEC_360, "360枚/箱", SERVER_DAY, 185.0, null), s.market) // 规则 1 不再是 170
        assertEquals(CreatePicks(farmerId = 11, ruleId = LI_SI_RULE, warehouseId = WH2.id), s.picks)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 服务器拒绝时弹层留着，把服务器的原话给磅秤员；保存中关不掉弹层，免得这句话没处显示。 */
    @Test
    fun refusedSaveKeepsTheSheetWithTheServersOwnWords() = runTest {
        basePriceRefusal = 403 to """{"code":"WRONG_CLIENT","message":"磅秤员账号不能使用这个功能"}"""
        val gate = CountDownLatch(1).also { basePriceGate = it }
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()
        vm.editPrice()
        vm.onPriceInput("185")
        vm.savePrice()
        until("请求到了服务器") { basePricePuts.size == 1 }

        vm.closePriceEdit()
        assertEquals(true, vm.ui.value.priceEdit?.saving)
        gate.countDown()
        until("保存跑完") { vm.ui.value.priceEdit?.saving == false }

        val edit = vm.ui.value.priceEdit
        assertEquals("磅秤员账号不能使用这个功能", edit?.error)
        assertEquals("185", edit?.input)
        assertEquals(180.0, vm.ui.value.market?.basePrice)
        vm.onPriceInput("186")
        assertEquals("", vm.ui.value.priceEdit?.error) // 改了输入，旧的错就不挂着了
        vm.closePriceEdit()
        assertNull(vm.ui.value.priceEdit)
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun missingBasePriceIsEnteredFromTheSameEntry() = runTest {
        base360 = null
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()
        assertEquals(Market(SPEC_360, "360枚/箱", SERVER_DAY, null, null), vm.ui.value.market)

        vm.editPrice()
        assertEquals("", vm.ui.value.priceEdit?.input)
        vm.savePrice()
        assertEquals(PriceInput.Blocked.EMPTY, vm.ui.value.priceEdit?.check)
        assertEquals(emptyList(), basePricePuts.toList())

        save(vm, "182.5")

        assertEquals(0, BigDecimal("182.5").compareTo(price(basePricePuts.single())))
        assertNull(vm.ui.value.priceEdit)
        assertEquals(182.5, vm.ui.value.market?.basePrice)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 与后端 BasePriceForm 一样：大于 0、最多两位小数、整数最多 9 位；和现价一样不存。 */
    @Test
    fun priceInputIsCheckedLikeTheBackend() {
        assertEquals(PriceInput.Blocked.EMPTY, priceInput("", 180.0))
        assertEquals(PriceInput.Blocked.EMPTY, priceInput(" . ", 180.0))
        assertEquals(PriceInput.Blocked.NOT_POSITIVE, priceInput("0", 180.0))
        assertEquals(PriceInput.Blocked.NOT_POSITIVE, priceInput("0.00", null))
        assertEquals(PriceInput.Blocked.TOO_MANY_DECIMALS, priceInput("185.555", 180.0))
        assertEquals(PriceInput.Blocked.TOO_LARGE, priceInput("1234567890", 180.0))
        assertEquals(PriceInput.Blocked.UNCHANGED, priceInput("180.00", 180.0))
        assertEquals(PriceInput.Ok(BigDecimal("185.50")), priceInput("185.50", 180.0))
        assertEquals(PriceInput.Ok(BigDecimal("123456789.99")), priceInput("123456789.99", null))
        assertEquals(PriceInput.Ok(BigDecimal("180")), priceInput("180", null))
    }

    private fun bootstrap(): String {
        val wh = warehouses.joinToString(",") { """{"id":${it.id},"name":"${it.name}"}""" }
        val rules = rules.entries.joinToString(",") { (id, name) ->
            """{"id":$id,"name":"$name","kind":"BUY","productId":21,"productName":"粉蛋",
                "specId":$SPEC_360,"specName":"360枚/箱","stdNetJin":45,"tareBoxId":$BOX2_ID,"tareName":"2号箱",
                "tareJin":$box2Jin,"lossJin":0,"coef":0.5,"enabled":true,
                "basePrice":$base360,"ownPrice":${ownPrices[id]}}"""
        }
        return """{
            "date":"$SERVER_DAY",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[{"id":$SPEC_360,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":$base360}],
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
        const val SPEC_360 = 31L
        val WH1 = NamedDto(41, "1号仓库")
        val WH2 = NamedDto(42, "2号仓库")

        /** 服务器当日；与跑测试这台机器的日期不同，请求里出现它就说明日期取自服务器。 */
        val SERVER_DAY: LocalDate = LocalDate.of(2026, 11, 16)
        val REPLAYED = setOf("GET /api/app/bootstrap", "GET /api/farmers/recent", "PUT /api/base-prices")
    }
}
