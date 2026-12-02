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
import java.util.concurrent.atomic.AtomicReference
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

    /** 服务器当日；改它就是服务器过了零点。 */
    @Volatile private var serverDay: LocalDate = SERVER_DAY

    /** 管理员停用了 360枚/箱 这个规格：bootstrap 的 specs 里没有它，用它的规则照样下发（带着基准价）。 */
    @Volatile private var spec360Enabled = true

    /** 为 true 时 bootstrap 回 500；[bootstrapDownAfterPut] 为 true 时，基准价一存好就这样。 */
    @Volatile private var bootstrapDown = false
    @Volatile private var bootstrapDownAfterPut = false

    /** 不为空时，下一次 bootstrap 按到达那一刻的数据回复，但压到测试放行才发（慢的那一次）。 */
    private val holdNextBootstrap = AtomicReference<CountDownLatch?>()
    @Volatile private var heldBootstrapArrived = false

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
            if (key == "GET /api/app/bootstrap" && bootstrapDown) {
                holdIfAsked()
                return MockResponse().setResponseCode(500).setBody("""{"code":"INTERNAL","message":"系统出错了，请稍后重试"}""")
            }
            val reply = when (key) {
                "GET /api/app/bootstrap" -> bootstrap()
                "GET /api/farmers/recent" -> "[]"
                else -> saveBasePrice(body).also { if (bootstrapDownAfterPut) bootstrapDown = true }
            }
            contract.checkResponse(method, path, reply)
            if (key == "GET /api/app/bootstrap") {
                holdIfAsked()
                bootstraps.incrementAndGet()
            }
            return MockResponse().setHeader("Content-Type", "application/json").setBody(reply)
        }

        /** 设了 [holdNextBootstrap]：这次 bootstrap 的回复（成功或出错都按到达那一刻定）压到测试放行才发。 */
        private fun holdIfAsked() {
            holdNextBootstrap.getAndSet(null)?.let { gate ->
                heldBootstrapArrived = true
                gate.await(20, TimeUnit.SECONDS)
            }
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

    /** 点“改价”：等弹层里有了今日行情（可以输入、比较）。 */
    private suspend fun TestScope.openSheet(vm: CreateViewModel) {
        vm.editPrice()
        until("弹层取到今日行情") { vm.ui.value.priceEdit?.market != null }
    }

    /** 点“保存”：等弹层里的保存跑完（成功关弹层，失败留着显示原话）。 */
    private suspend fun TestScope.save(vm: CreateViewModel, input: String) {
        vm.onPriceInput(input)
        vm.savePrice()
        until("保存跑完") { vm.ui.value.priceEdit?.saving != true }
    }

    /** 给晚到的回复留出落进界面的时间：界面若错收了它，后面的断言就能看到。 */
    private suspend fun TestScope.settle() {
        repeat(60) {
            runCurrent()
            withContext(Dispatchers.Default) { delay(5) }
        }
    }

    private fun price(json: String): BigDecimal = JsonParser.parseString(json).asJsonObject.get("price").asBigDecimal

    /** 请求体里 price 的原样字面（后端 `@Digits(fraction = 2)` 按字面数小数位）。 */
    private fun priceLiteral(json: String): String = Regex(""""price"\s*:\s*([^,}\s]+)""").find(json)!!.groupValues[1]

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

        openSheet(vm)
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
        openSheet(vm)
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

        openSheet(vm)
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
        // 能存的价一律写成两位小数发出：后端按字面数小数位，185.000 也得是 185.00（问题 1）
        assertEquals(PriceInput.Ok(BigDecimal("180.00")), priceInput("180", null))
        assertEquals(PriceInput.Ok(BigDecimal("185.00")), priceInput("185.000", 180.0))
        assertEquals(PriceInput.Ok(BigDecimal("185.10")), priceInput("185.100", 180.0))
    }

    // ---------------------------------------------------------------- FB-1 第 2 轮：验证与对抗审查证实的问题

    /** 问题 1：输入 185.000、185.500 判可存，发出去的就得是后端认的两位小数，不能原样带着三位。 */
    @Test
    fun trailingZerosGoOutAsTwoDecimalsTheBackendAccepts() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        openSheet(vm)
        vm.onPriceInput("185.000")
        assertTrue(vm.ui.value.priceEdit?.check is PriceInput.Ok)
        save(vm, "185.000")
        openSheet(vm)
        save(vm, "185.500")

        assertEquals(listOf("185.00", "185.50"), basePricePuts.map(::priceLiteral))
        assertNull(vm.ui.value.priceEdit)
        assertEquals(185.5, vm.ui.value.market?.basePrice)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 问题 2：管理员停用了规格、规则还启用。规格不在 bootstrap 的 specs 里，今日行情照样按服务器给这条规则的价。 */
    @Test
    fun ruleOfADisabledSpecShowsItsBasePriceBeforeAndAfterSaving() = runTest {
        spec360Enabled = false
        base360 = 120.0
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()
        assertEquals(120.0, vm.ui.value.market?.basePrice)

        openSheet(vm)
        assertEquals("120", vm.ui.value.priceEdit?.input)
        save(vm, "130")

        assertNull(vm.ui.value.priceEdit)
        assertEquals(130.0, vm.ui.value.market?.basePrice)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /**
     * 第 2 轮问题 3、第 3 轮问题 1：弹层跨过零点开着。点保存时先换成新的一天给人看（日期、现价、按钮都按新的一天），
     * 这次不发；再点一次才存，发出的日期就是弹层上写的那天，不会把昨天的待审核单重算。
     */
    @Test
    fun sheetLeftOpenPastMidnightShowsTheNewDayBeforeSaving() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()
        openSheet(vm)
        assertEquals("180", vm.ui.value.priceEdit?.input)

        serverDay = SERVER_DAY.plusDays(1) // 弹层开着，服务器过了零点；新的一天还没录价
        base360 = null
        save(vm, "185")

        assertEquals(emptyList(), basePricePuts.toList()) // 弹层上写的还是昨天：不发
        val edit = vm.ui.value.priceEdit
        assertEquals(SERVER_DAY.plusDays(1), edit?.market?.date)
        assertNull(edit?.market?.basePrice)
        assertEquals("185", edit?.input) // 输入的字留着
        vm.onPriceInput("180")
        assertEquals(PriceInput.Ok(BigDecimal("180.00")), vm.ui.value.priceEdit?.check) // 按新的一天比：没录，180 可存

        val shown = vm.ui.value.priceEdit?.market?.date
        save(vm, "180")

        val sent = JsonParser.parseString(basePricePuts.single()).asJsonObject
        assertEquals(shown.toString(), sent.get("date").asString)
        assertEquals(SERVER_DAY.plusDays(1).toString(), sent.get("date").asString)
        assertNull(vm.ui.value.priceEdit)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /**
     * 第 3 轮问题 1 的常见走法：弹层开着、屏幕熄了一夜，第二天点亮回到前台。弹层换成新的一天，
     * 想沿用昨天的 180 不会卡在“价格没变”，存的就是弹层上写的那天。
     */
    @Test
    fun sheetLeftOpenOvernightMovesToTheNewDayWhenTheAppComesBack() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()
        openSheet(vm)
        assertEquals(PriceInput.Blocked.UNCHANGED, vm.ui.value.priceEdit?.check)

        serverDay = SERVER_DAY.plusDays(1) // 过了零点，新的一天还没录价
        base360 = null
        comeToForeground(vm) // 第二天早上点亮屏幕

        val edit = vm.ui.value.priceEdit
        assertEquals(SERVER_DAY.plusDays(1), edit?.market?.date)
        assertEquals("180", edit?.input)
        assertEquals(PriceInput.Ok(BigDecimal("180.00")), edit?.check)
        save(vm, "180")

        val sent = JsonParser.parseString(basePricePuts.single()).asJsonObject
        assertEquals(SERVER_DAY.plusDays(1).toString(), sent.get("date").asString)
        assertNull(vm.ui.value.priceEdit)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 第 3 轮问题 2：弹层没取到今日行情时，管理员在 Web 停用了所选规则。回到前台规则没了，弹层跟着关，不留点了没反应的“重试”。 */
    @Test
    fun sheetClosesWhenItsRuleIsGoneFromTheCatalog() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        bootstrapDown = true // 断网
        vm.editPrice()
        until("没取到") { vm.ui.value.priceEdit?.loading == false }
        assertNull(vm.ui.value.priceEdit?.check) // 按钮是“重试，取今日行情”

        rules = rules - LI_SI_RULE // 管理员在 Web 停用了这条规则
        bootstrapDown = false // 网络恢复
        comeToForeground(vm)

        assertNull(vm.ui.value.ruleId)
        assertNull(vm.ui.value.market)
        assertNull(vm.ui.value.priceEdit)
        assertEquals(emptyList(), basePricePuts.toList())
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 第 3 轮问题 3：第一次打开取得很慢，关掉再开。第一次的结果晚到，只算第一次的，不落到新开的弹层上。 */
    @Test
    fun slowFetchOfAClosedSheetDoesNotLandOnTheNextOne() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        bootstrapDown = true // 第一次打开：取得很慢，最后出错
        val first = CountDownLatch(1).also { holdNextBootstrap.set(it) }
        vm.editPrice()
        until("第一次的请求到了服务器") { heldBootstrapArrived }
        vm.closePriceEdit()

        bootstrapDown = false // 再打开：这次能取到，也压着
        heldBootstrapArrived = false
        val second = CountDownLatch(1).also { holdNextBootstrap.set(it) }
        vm.editPrice()
        until("第二次的请求到了服务器") { heldBootstrapArrived }

        first.countDown() // 第一次的出错先回来
        settle()
        assertEquals(true, vm.ui.value.priceEdit?.loading) // 新开的弹层还在等自己的
        assertEquals("", vm.ui.value.priceEdit?.error)

        second.countDown()
        until("第二次取到") { vm.ui.value.priceEdit?.market != null }
        val edit = vm.ui.value.priceEdit
        assertEquals("", edit?.error)
        assertEquals("180", edit?.input)
        assertEquals(PriceInput.Blocked.UNCHANGED, edit?.check)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 问题 4：建单页停着显示 187，管理员在 Web 改成 190。点“改价”，弹层的现价和“价格没变”都按服务器的 190。 */
    @Test
    fun sheetComparesWithTheServersLatestPrice() = runTest {
        base360 = 187.0
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        base360 = 190.0 // 管理员在 Web 改了今日的价，APP 没回过前台
        openSheet(vm)

        assertEquals("190", vm.ui.value.priceEdit?.input)
        vm.onPriceInput("187")
        assertEquals(PriceInput.Ok(BigDecimal("187.00")), vm.ui.value.priceEdit?.check)
        vm.onPriceInput("190")
        assertEquals(PriceInput.Blocked.UNCHANGED, vm.ui.value.priceEdit?.check)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 弹层打开时先取今日行情：取到之前存不了；没取到写明原因，再点一次重取，输入的字留着。 */
    @Test
    fun sheetWaitsForTodaysMarketAndRetriesWhenItCannotGetIt() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        val gate = CountDownLatch(1).also { holdNextBootstrap.set(it) }
        vm.editPrice()
        until("取今日行情的请求到了服务器") { heldBootstrapArrived }
        vm.onPriceInput("185")
        vm.savePrice()
        assertEquals(true, vm.ui.value.priceEdit?.loading)
        assertNull(vm.ui.value.priceEdit?.check) // 还没有现价可比：不存
        gate.countDown()
        until("弹层取到今日行情") { vm.ui.value.priceEdit?.loading == false }
        assertEquals("185", vm.ui.value.priceEdit?.input) // 取到之前输入的字不被现价盖掉
        vm.closePriceEdit()

        bootstrapDown = true // 服务器出了错
        vm.editPrice()
        until("没取到") { vm.ui.value.priceEdit?.loading == false }
        assertNull(vm.ui.value.priceEdit?.market)
        assertEquals("系统出错了，请稍后重试", vm.ui.value.priceEdit?.error)
        vm.onPriceInput("186")
        assertEquals("系统出错了，请稍后重试", vm.ui.value.priceEdit?.error) // 原因留着，按钮仍是重取
        vm.savePrice()

        bootstrapDown = false
        openSheet(vm) // 点“重试，取今日行情”
        assertEquals("", vm.ui.value.priceEdit?.error)
        assertEquals("186", vm.ui.value.priceEdit?.input)
        assertEquals(PriceInput.Ok(BigDecimal("186.00")), vm.ui.value.priceEdit?.check)
        assertEquals(emptyList(), basePricePuts.toList())
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 问题 5：基准价存上了，之后取目录失败。存上了就是存上了：弹层关，建单页显示新价，不报错。 */
    @Test
    fun savedPriceStaysSavedWhenTheCatalogCannotBeFetchedAfterwards() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()
        openSheet(vm)

        bootstrapDownAfterPut = true
        save(vm, "185")

        assertEquals(185.0, base360) // 服务器确实存上了
        assertNull(vm.ui.value.priceEdit)
        assertEquals(185.0, vm.ui.value.market?.basePrice)
        assertEquals("", vm.ui.value.error)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 问题 6：回前台那次取目录很慢，磅秤员趁这时改了价。旧目录晚到，不能把刚存的新价盖回去。 */
    @Test
    fun slowCatalogFromBeforeTheSaveDoesNotOverwriteTheNewPrice() = runTest {
        val vm = CreateViewModel(Deps())
        comeToForeground(vm)
        vm.pickLiSiInWarehouse2()

        val slow = CountDownLatch(1).also { holdNextBootstrap.set(it) }
        val n = bootstraps.get()
        vm.loadCatalog() // 回到前台；这次的回复带着 180，压着
        until("慢的那次到了服务器") { heldBootstrapArrived }
        openSheet(vm)
        save(vm, "185")
        assertEquals(185.0, vm.ui.value.market?.basePrice)

        slow.countDown()
        until("慢的那次回来") { bootstraps.get() > n && !vm.ui.value.loading }
        settle()

        assertEquals(185.0, vm.ui.value.market?.basePrice)
        assertEquals(emptyList(), contract.violations.toList())
    }

    private fun bootstrap(): String {
        val wh = warehouses.joinToString(",") { """{"id":${it.id},"name":"${it.name}"}""" }
        val rules = rules.entries.joinToString(",") { (id, name) ->
            """{"id":$id,"name":"$name","kind":"BUY","productId":21,"productName":"粉蛋",
                "specId":$SPEC_360,"specName":"360枚/箱","stdNetJin":45,"tareBoxId":$BOX2_ID,"tareName":"2号箱",
                "tareJin":$box2Jin,"lossJin":0,"coef":0.5,"enabled":true,
                "basePrice":$base360,"ownPrice":${ownPrices[id]}}"""
        }
        val specs = if (spec360Enabled) """{"id":$SPEC_360,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":$base360}""" else ""
        return """{
            "date":"$serverDay",
            "products":[{"id":21,"name":"粉蛋"}],
            "specs":[$specs],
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
