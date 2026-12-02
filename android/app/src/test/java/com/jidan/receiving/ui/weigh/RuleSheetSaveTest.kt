package com.jidan.receiving.ui.weigh

import com.google.gson.Gson
import com.google.gson.JsonParser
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
import com.jidan.receiving.data.QuoteRequest
import com.jidan.receiving.data.SessionStore
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.device.fake.FakePrinter
import com.jidan.receiving.device.fake.FakeScale
import com.jidan.receiving.ui.create.PriceInput
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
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
 * FB-4：磅秤员在汇总页的规则弹层里改这条规则的包装箱、换算系数（每斤尾差）与今日行情价，保存到服务器。
 *
 * 真跑 `ReceivingViewModel`、`WeighController`，秤是 `FakeScale`；后端由 MockWebServer 扮演，请求与回复都按 `api/openapi.json` 核对，
 * 计价按 `PricingService` 的口径算（行情价 = 规则今日单独改的价，没有就是基准价；均重四舍五入；价 = 行情价 + 系数 × 尾差）。
 * 秤和后端都是模拟的，未经实物验证。
 *
 * 验收前提：规则 61 用 2号箱（4 斤）、系数 0.5，今日行情跟随基准价 180；标准净含量 45 斤。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RuleSheetSaveTest {

    private lateinit var server: MockWebServer
    private lateinit var contract: OpenApiContract
    private lateinit var draftDir: File

    /** 服务器上规则 61 此刻的样子，与收到的写请求（“方法 路径 请求体”）。 */
    @Volatile private var coef = "0.5"
    @Volatile private var boxId: Long? = BOX2
    @Volatile private var ownPrice: String? = null
    @Volatile private var enabled = true
    @Volatile private var specId = 31L

    /** 服务器当日（bootstrap 的 date）；这张单的批次号是 2026-11-16 的。 */
    @Volatile private var serverDay = "2026-11-16"
    private val writes = CopyOnWriteArrayList<String>()
    private val quotes = CopyOnWriteArrayList<String>()

    /** 有值时 `PUT /rules/61/price` 回 403 和这句话（还没放开规则行情价的后端）。 */
    @Volatile private var priceRefusal: String? = null

    /** 有值时 `PUT /rules/61` 回 400 和这句话。 */
    @Volatile private var ruleRefusal: String? = null

    @Volatile private var quoteDown = false
    @Volatile private var taresDown = false

    /** 有值时下一次 `GET /rules`（或 `GET /tares`）先按此刻的规则备好回复，等它放行才回。 */
    @Volatile private var holdRules: CountDownLatch? = null
    @Volatile private var holdTares: CountDownLatch? = null

    /** 有值时下一次 `PUT /rules/61`（或计价预览）照常存上、算好，等它放行才回。 */
    @Volatile private var holdRuleSave: CountDownLatch? = null
    @Volatile private var holdQuote: CountDownLatch? = null

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        contract = OpenApiContract(File("../../api/openapi.json").also { check(it.exists()) { "找不到 api/openapi.json" } })
        draftDir = Files.createTempDirectory("rule-sheet").toFile()
        server = MockWebServer()
        server.dispatcher = replay
        server.start()
    }

    @AfterTest
    fun tearDown() {
        holdRules?.countDown()
        holdTares?.countDown()
        holdRuleSave?.countDown()
        holdQuote?.countDown()
        server.shutdown()
        draftDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun boxName(id: Long?) = when (id) {
        BOX1 -> "1号箱"
        BOX2 -> "2号箱"
        else -> null
    }

    private fun boxJin(id: Long?) = when (id) {
        BOX1 -> 3
        BOX2 -> 4
        else -> null
    }

    private fun rule(): String {
        val box = boxId?.let { """"tareBoxId":$it,"tareName":"${boxName(it)}","tareJin":${boxJin(it)},""" }.orEmpty()
        val own = ownPrice?.let { ""","ownPrice":$it""" }.orEmpty()
        return """{"id":$RULE_ID,"name":"粉蛋李四收购定价方案","kind":"BUY","productId":21,"productName":"粉蛋",
            "specId":$specId,"specName":"360枚/箱","stdNetJin":45,$box"lossJin":0,"coef":$coef,"enabled":$enabled,
            "basePrice":180$own}"""
    }

    private fun bootstrap() = """{
        "date":"$serverDay",
        "products":[{"id":21,"name":"粉蛋"}],
        "specs":[{"id":31,"name":"360枚/箱","eggCount":360,"stdNetJin":45,"basePrice":180}],
        "warehouses":[{"id":41,"name":"1号仓库"}],
        "tares":[],
        "settings":{"round.mode":"half","print.timing":"per-box"},
        "options":{"scale.tare-by":"scale","scale.reading-is-net":"true","scale.stable-by":"sdk",
            "weigh.record-by":"auto","weigh.merge-detect":"auto","print.enabled":"off"},
        "rules":[${rule()}]
    }"""

    /** 按 `PricingService` 的口径算本单价。 */
    private fun quote(body: String): String {
        val q = Gson().fromJson(body, QuoteRequest::class.java)
        val m0 = BigDecimal(ownPrice ?: "180")
        val c = q.trialCoef?.let(BigDecimal::valueOf) ?: BigDecimal(coef)
        val n = q.boxNetJin.size
        if (n == 0) return """{"boxCount":0,"totalJin":0,"standardNetJin":45,"basePrice":$m0,"ruleId":$RULE_ID,"coefficient":$c,"issues":[]}"""
        val total = q.boxNetJin.map(BigDecimal::valueOf).reduce(BigDecimal::add)
        val avg = total.divide(BigDecimal(n), 0, RoundingMode.HALF_UP)
        val tail = avg - BigDecimal(45)
        val unit = m0 + (c * tail).setScale(2, RoundingMode.HALF_UP)
        val amount = (unit * BigDecimal(n)).setScale(2, RoundingMode.HALF_UP)
        return """{"boxCount":$n,"totalJin":$total,"avgJin":$avg,"standardNetJin":45,"basePrice":$m0,"ruleId":$RULE_ID,
            "ruleName":"粉蛋李四收购定价方案","coefficient":$c,"lossJin":0,"tailJin":$tail,"unitPrice":$unit,"amount":$amount,
            "roundMode":"HALF","issues":[]}"""
    }

    private val replay = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val method = request.method.orEmpty()
            val path = request.path.orEmpty().substringBefore('?')
            val body = request.body.readUtf8()
            val key = "$method ${path.replace("/$RULE_ID", "/{id}")}"
            contract.checkRequest(method, key.substringAfter(' '), body)
            if (method == "PUT") writes += "$method $path $body"
            val reply = when (key) {
                "GET /api/app/bootstrap" -> bootstrap()
                "POST /api/batches" -> """{"batchNo":"SG20261116-1","date":"2026-11-16"}"""
                "POST /api/orders/quote" -> {
                    if (quoteDown) return fail(500, "SERVER_ERROR", "系统出错了")
                    quotes += body
                    quote(body).also { holdQuote?.let { g -> holdQuote = null; g.await(10, TimeUnit.SECONDS) } }
                }
                "GET /api/rules" -> rule().let { "[$it]" }.also { holdRules?.let { g -> holdRules = null; g.await(10, TimeUnit.SECONDS) } }
                "GET /api/tares" -> {
                    if (taresDown) return fail(500, "SERVER_ERROR", "系统出错了")
                    TARES.also { holdTares?.let { g -> holdTares = null; g.await(10, TimeUnit.SECONDS) } }
                }
                "PUT /api/rules/{id}" -> {
                    ruleRefusal?.let { return fail(400, "INVALID", it) }
                    val patch = JsonParser.parseString(body).asJsonObject
                    // 后端按字面数小数位（@Digits fraction = 4）：5.0E-4 读成五位小数，拒收
                    patch.get("coef")?.asBigDecimal?.let { c ->
                        if (c.scale() > 4) return fail(400, "INVALID", "换算系数最多四位小数")
                        coef = c.toPlainString()
                    }
                    patch.get("tareBoxId")?.let { boxId = it.asLong }
                    rule().also { holdRuleSave?.let { g -> holdRuleSave = null; g.await(10, TimeUnit.SECONDS) } }
                }
                "PUT /api/rules/{id}/price" -> {
                    priceRefusal?.let { return fail(403, "WRONG_CLIENT", it) }
                    ownPrice = JsonParser.parseString(body).asJsonObject.get("price")?.asBigDecimal?.toPlainString()
                    val own = ownPrice?.let { ""","ownPrice":$it""" }.orEmpty()
                    """{"ruleId":$RULE_ID,"date":"2026-11-16","basePrice":180$own}"""
                }
                else -> return fail(404, "NOT_FOUND", "没有这个接口：$method $path")
            }
            contract.checkResponse(method, key.substringAfter(' '), reply)
            return MockResponse().setHeader("Content-Type", "application/json").setBody(reply)
        }

        private fun fail(status: Int, code: String, message: String) =
            MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
                .setBody("""{"code":"$code","message":"$message"}""")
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

    /** 真等一会儿再看：证明某个晚到的结果没有落下来。 */
    private suspend fun TestScope.linger() {
        repeat(40) {
            runCurrent()
            withContext(Dispatchers.Default) { delay(5) }
        }
    }

    private fun TestScope.settle(ms: Long = FakeScale.UNSTABLE_MS + 200) {
        advanceTimeBy(ms)
        runCurrent()
    }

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

    /** 建单页选了李四、规则 61，连上秤，开始称重。 */
    private suspend fun TestScope.startOrder(deps: Deps, vm: ReceivingViewModel) {
        deps.orderDraft.update {
            it.copy(
                farmer = Pick(11, "李四"),
                rule = Pick(RULE_ID, "粉蛋李四收购定价方案"),
                product = Pick(21, "粉蛋"),
                spec = Pick(31, "360枚/箱"),
                stdNetCents = 4500,
                warehouse = Pick(41, "1号仓库"),
            )
        }
        val a = launch { deps.scale.connect(FakeScale.MINE_ID) }
        advanceTimeBy(FakeScale.CONNECT_MS + 1)
        runCurrent()
        a.join()
        assertEquals(LinkStatus.CONNECTED, deps.scale.linkStatus.value)
        vm.startFromDraft()
        until("进入称重") { vm.ui.value.ready }
        settle(500)
    }

    /** 放一箱 46.5 斤的蛋（箱子是 [boxTareJin] 斤的那种），拿走，等它记进流水。 */
    private fun TestScope.weighOneBox(deps: Deps, vm: ReceivingViewModel, boxTareJin: Int) {
        val before = vm.ui.value.boxes.size
        deps.scale.placeOneBox(4650, boxTareCenti = boxTareJin * 100)
        settle()
        deps.scale.removeLoad()
        settle()
        assertEquals(before + 1, vm.ui.value.boxes.size, "放上的箱没记上")
    }

    /** 称两箱 46.5 斤（2号箱），确认计量完毕，到汇总页：均重 47，尾差 2 斤。 */
    private suspend fun TestScope.toSummary(deps: Deps, vm: ReceivingViewModel) {
        startOrder(deps, vm)
        weighOneBox(deps, vm, 4)
        weighOneBox(deps, vm, 4)
        vm.onConfirmWeighing()
        until("汇总页计价") { vm.summary.value.quote?.unitPrice != null }
    }

    private suspend fun TestScope.openSheet(vm: ReceivingViewModel) {
        vm.loadRuleSheet()
        until("规则弹层读完") { !vm.ruleSheet.value.loading && vm.ruleSheet.value.rule != null }
    }

    private suspend fun TestScope.pickBox1(vm: ReceivingViewModel) {
        vm.toggleBoxes()
        until("列出包装箱") { vm.ruleSheet.value.boxes is BoxList.Open }
        vm.pickBox((vm.ruleSheet.value.boxes as BoxList.Open).boxes.first { it.id == BOX1 })
    }

    /** 写请求的请求体。 */
    private fun body(write: String): String = write.substring(write.indexOf('{'))

    @Test
    fun scaleChangesBoxCoefAndTodaysPriceFromTheSummary() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        // 180 + 0.5 × 2 = 181 元/箱
        assertEquals(181.0, vm.summary.value.quote?.unitPrice)
        openSheet(vm)
        val shown = vm.ruleSheet.value
        assertEquals("2号箱", shown.boxName)
        assertEquals(4.0, shown.boxJin)
        assertEquals(0, BigDecimal("0.5").compareTo(shown.coef))
        assertEquals("", shown.priceText) // 跟随基准价
        assertTrue(shown.pricedToday) // 批次是服务器今日的：有今日行情这一栏
        assertEquals(180.0, shown.rule?.basePrice)
        assertEquals(181.0, shown.unitPrice)

        pickBox1(vm)
        vm.stepCoef(up = true)
        vm.onRulePriceInput("170")
        assertEquals(PricePreview.AfterSave, vm.ruleSheet.value.preview)
        vm.saveRule()
        until("存完并重算") { !vm.ruleSheet.value.busy && vm.ruleSheet.value.unitPrice == 171.2 }

        // 先存包装箱与系数，再存今日行情价；价不带日期（服务器按它的当日），写成两位小数
        assertEquals(listOf("PUT /api/rules/$RULE_ID", "PUT /api/rules/$RULE_ID/price"), writes.map { it.substringBeforeLast(' ') })
        val patch = JsonParser.parseString(body(writes[0])).asJsonObject
        assertEquals(setOf("coef", "tareBoxId"), patch.keySet())
        assertEquals(0, BigDecimal("0.6").compareTo(patch.get("coef").asBigDecimal))
        assertEquals(BOX1, patch.get("tareBoxId").asLong)
        assertEquals("""{"price":170.00}""", body(writes[1]))

        // 弹层按服务器回的显示，没有剩下没存的
        val after = vm.ruleSheet.value
        assertEquals("", after.error)
        assertFalse(after.dirty)
        assertEquals("1号箱", after.boxName)
        assertEquals("170", after.priceText)
        assertEquals(170.0, after.rule?.ownPrice)
        // 本单按 170 与 0.6 重算：170 + 0.6 × 2 = 171.2 元/箱
        assertEquals(171.2, vm.summary.value.quote?.unitPrice)
        assertEquals(342.4, vm.summary.value.quote?.amount)

        // 已称的箱保留 4 斤皮重；这一单之后按 1号箱 3 斤，下发到了秤（空秤读 −3 斤）
        assertEquals(listOf(Jin.of(4.0), Jin.of(4.0)), vm.ui.value.boxes.map { it.tare })
        assertEquals(Tare(Jin.of(3.0), "1号箱"), vm.ui.value.tare)
        assertEquals(Jin.of(-3.0), deps.scale.readings.value?.raw)
        // 返回计量：秤空着时状态机重新见到空秤，再放 1号箱
        vm.backToWeigh()
        deps.scale.removeLoad()
        settle()
        weighOneBox(deps, vm, 3)
        assertEquals(listOf(Jin.of(4.0), Jin.of(4.0), Jin.of(3.0)), vm.ui.value.boxes.map { it.tare })
        assertEquals(Jin.of(46.5), vm.ui.value.boxes.last().net)

        // 进程被回收后从草稿恢复：仍是 1号箱 3 斤，三箱的皮重不变
        val again = newVm()
        again.startFromDraft()
        until("恢复称重") { again.ui.value.ready }
        assertEquals(Tare(Jin.of(3.0), "1号箱"), again.ui.value.tare)
        assertEquals(listOf(Jin.of(4.0), Jin.of(4.0), Jin.of(3.0)), again.ui.value.boxes.map { it.tare })
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun ruleSavedButPriceRefusedSaysWhatWasSavedAndRetriesOnlyThePrice() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        priceRefusal = "磅秤员账号不能使用这个功能"
        pickBox1(vm)
        vm.stepCoef(up = true)
        vm.onRulePriceInput("170")
        vm.saveRule()
        until("存完") { !vm.ruleSheet.value.busy && writes.size == 2 }

        val st = vm.ruleSheet.value
        assertEquals("规则已保存，今日行情价没存上：磅秤员账号不能使用这个功能", st.error)
        // 包装箱与系数已按服务器回的显示；今日行情的输入留着，再点保存只发价
        assertEquals("1号箱", st.boxName)
        assertEquals(0, BigDecimal("0.6").compareTo(st.rule?.coef?.let(BigDecimal::valueOf)))
        assertEquals("170", st.priceText)
        assertNull(st.rule?.ownPrice)
        assertNull(st.save?.patch)
        assertEquals(RulePriceEntry.Own(BigDecimal("170.00")), st.save?.price)
        // 存上的系数已经算进本单：180 + 0.6 × 2 = 181.2
        until("重算") { vm.ruleSheet.value.unitPrice == 181.2 }

        priceRefusal = null
        vm.saveRule()
        until("只存价") { !vm.ruleSheet.value.busy && writes.size == 3 }
        assertEquals("PUT /api/rules/$RULE_ID/price", writes[2].substringBeforeLast(' '))
        assertEquals("", vm.ruleSheet.value.error)
        assertFalse(vm.ruleSheet.value.dirty)
        until("按 170 重算") { vm.summary.value.quote?.unitPrice == 171.2 }
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun ruleRefusedSendsNoPriceAndKeepsEveryChange() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        ruleRefusal = "换算系数最多四位小数"
        pickBox1(vm)
        vm.stepCoef(up = true)
        vm.onRulePriceInput("170")
        vm.saveRule()
        until("没存上") { !vm.ruleSheet.value.busy && vm.ruleSheet.value.error.isNotEmpty() }

        val st = vm.ruleSheet.value
        assertEquals("换算系数最多四位小数", st.error)
        assertEquals(listOf("PUT /api/rules/$RULE_ID"), writes.map { it.substringBeforeLast(' ') })
        assertEquals("1号箱", st.boxName)
        assertEquals(0, BigDecimal("0.6").compareTo(st.coef))
        assertEquals("170", st.priceText)
        assertEquals(BOX2, st.rule?.tareBoxId)
        // 这一单的皮重没换
        assertEquals(Tare(Jin.of(4.0), "2号箱"), vm.ui.value.tare)
        assertEquals(181.0, vm.summary.value.quote?.unitPrice)
    }

    @Test
    fun savedStaysSavedWhenTheQuoteCannotBeFetchedAfterwards() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        quoteDown = true
        vm.onRulePriceInput("170")
        vm.saveRule()
        until("存完") { !vm.ruleSheet.value.busy && vm.summary.value.error.isNotEmpty() }

        val st = vm.ruleSheet.value
        assertEquals("", st.error)
        assertFalse(st.dirty)
        assertEquals(170.0, st.rule?.ownPrice)
        // 取不到新价时弹层不写旧价，汇总页报它自己的错
        assertNull(st.unitPrice)
        assertEquals("系统出错了", vm.summary.value.error)
    }

    @Test
    fun priceGoesOutAsTwoDecimalsAndEmptyMeansFollowTheBasePrice() = flow { deps, newVm ->
        ownPrice = "170"
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        assertEquals("170", vm.ruleSheet.value.priceText)

        // 三位小数存不了：不发请求，按钮写明
        vm.onRulePriceInput("185.555")
        assertEquals(PriceInput.Blocked.TOO_MANY_DECIMALS, vm.ruleSheet.value.blocked)
        vm.saveRule()
        linger()
        assertTrue(writes.isEmpty())

        // 末尾的 0 不算小数位，发出去是两位
        vm.onRulePriceInput("185.500")
        vm.saveRule()
        until("存上") { !vm.ruleSheet.value.busy && writes.size == 1 }
        assertEquals("""{"price":185.50}""", body(writes[0]))
        assertEquals("185.5", vm.ruleSheet.value.priceText)

        // 清空：改回跟随基准价，price 不发
        vm.followBasePrice()
        vm.saveRule()
        until("改回跟随") { !vm.ruleSheet.value.busy && writes.size == 2 }
        assertEquals("{}", body(writes[1]))
        assertNull(vm.ruleSheet.value.rule?.ownPrice)
        until("按基准价重算") { vm.summary.value.quote?.unitPrice == 181.0 }
        assertEquals(emptyList(), contract.violations.toList())
    }

    @Test
    fun lateResultsOfAnEarlierOpeningDoNotLandOnTheNextOne() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)

        // 第一次打开取规则很慢；管理员此时把系数改成 0.7，第二次打开先回来
        val first = CountDownLatch(1)
        holdRules = first
        vm.loadRuleSheet()
        until("第一次在等") { holdRules == null }
        coef = "0.7"
        openSheet(vm)
        assertEquals(0, BigDecimal("0.7").compareTo(vm.ruleSheet.value.coef))
        first.countDown()
        linger()
        assertEquals(0, BigDecimal("0.7").compareTo(vm.ruleSheet.value.coef))
        assertFalse(vm.ruleSheet.value.loading)

        // 包装箱列表也一样：上一次打开时点的“换”晚到，不出现在新开的弹层上
        val boxes = CountDownLatch(1)
        holdTares = boxes
        vm.toggleBoxes()
        until("包装箱在等") { holdTares == null }
        openSheet(vm)
        boxes.countDown()
        linger()
        assertEquals(BoxList.Closed, vm.ruleSheet.value.boxes)
    }

    @Test
    fun boxListShowsOnlyEnabledBoxesAndRetriesAfterAFailure() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        taresDown = true
        vm.toggleBoxes()
        until("没取到") { vm.ruleSheet.value.boxes is BoxList.Failed }
        assertEquals(BoxList.Failed("系统出错了"), vm.ruleSheet.value.boxes)

        taresDown = false
        vm.toggleBoxes()
        until("取到") { vm.ruleSheet.value.boxes is BoxList.Open }
        assertEquals(listOf("1号箱", "2号箱"), (vm.ruleSheet.value.boxes as BoxList.Open).boxes.map { it.name })
        // 选回原来的包装箱就是没换
        vm.pickBox((vm.ruleSheet.value.boxes as BoxList.Open).boxes.first { it.id == BOX2 })
        assertFalse(vm.ruleSheet.value.dirty)
        assertEquals(BoxList.Closed, vm.ruleSheet.value.boxes)
    }

    @Test
    fun ruleWithoutABoxGetsOneFromTheSheetAndWeighingStarts() = flow { deps, newVm ->
        boxId = null // 改版前建的规则，没有包装箱
        val vm = newVm()
        startOrder(deps, vm)
        assertEquals(TareCard.MISSING_BOX, vm.ui.value.tareCard)
        openSheet(vm)
        assertNull(vm.ruleSheet.value.boxName)
        pickBox1(vm)
        vm.saveRule()
        until("存上") { !vm.ruleSheet.value.busy && vm.ruleSheet.value.rule?.tareBoxId == BOX1 }

        assertEquals(Tare(Jin.of(3.0), "1号箱"), vm.ui.value.tare)
        assertEquals(TareCard.NONE, vm.ui.value.tareCard)
        weighOneBox(deps, vm, 3)
        assertEquals(Jin.of(3.0), vm.ui.value.boxes.single().tare)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /**
     * 弹层上显示的每斤尾差照样存得上：电脑上设的 0.1005 减一步是 0.0005，发出去也是 0.0005。
     * 后端按字面数小数位，写成 5.0E-4 算五位小数，拒收“换算系数最多四位小数”。试算请求同样写普通十进制。
     */
    @Test
    fun coefGoesOutAsThePlainDecimalShownAndSaves() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        for ((onServer, up, shown) in listOf(
            Triple("0.1005", false, "0.0005"),
            Triple("0.1001", false, "0.0001"),
            Triple("9999.8999", true, "9999.9999"),
            Triple("0.5", true, "0.6"),
        )) {
            coef = onServer
            openSheet(vm)
            vm.stepCoef(up)
            assertEquals(shown, vm.ruleSheet.value.coef?.stripTrailingZeros()?.toPlainString())
            until("试算 $shown") { (vm.ruleSheet.value.preview as? PricePreview.Trial)?.quote != null }
            val trial = quotes.last { it.contains("trialCoef") }
            val before = writes.size
            vm.saveRule()
            until("存 $shown") { !vm.ruleSheet.value.busy && writes.size == before + 1 }

            assertEquals("""{"coef":$shown}""", body(writes.last()))
            assertEquals("", vm.ruleSheet.value.error)
            assertEquals(shown, coef)
            assertEquals(shown, vm.ruleSheet.value.coef?.stripTrailingZeros()?.toPlainString())
            assertTrue(""""trialCoef":$shown""" in trial, trial)
        }
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 保存中改不了包装箱：列表收起，保存中点的那一行不算；存上的是点保存时的样子，这一单的皮重不动。 */
    @Test
    fun whileSavingTheBoxListClosesAndAPickDoesNothing() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        vm.stepCoef(up = true)
        vm.toggleBoxes()
        until("列出包装箱") { vm.ruleSheet.value.boxes is BoxList.Open }
        val box1 = (vm.ruleSheet.value.boxes as BoxList.Open).boxes.first { it.id == BOX1 }
        val held = CountDownLatch(1)
        holdRuleSave = held
        vm.saveRule()
        until("保存中") { holdRuleSave == null }

        assertTrue(vm.ruleSheet.value.busy)
        assertEquals(BoxList.Closed, vm.ruleSheet.value.boxes)
        vm.pickBox(box1)
        assertEquals("2号箱", vm.ruleSheet.value.boxName)

        held.countDown()
        until("存完") { !vm.ruleSheet.value.busy }
        assertEquals(listOf("""PUT /api/rules/$RULE_ID {"coef":0.6}"""), writes.toList())
        assertEquals("2号箱", vm.ruleSheet.value.boxName)
        assertFalse(vm.ruleSheet.value.dirty)
        assertEquals(Tare(Jin.of(4.0), "2号箱"), vm.ui.value.tare)
    }

    /**
     * 编辑途中规则在电脑上被停用、或换了规格：`PUT /rules/61` 回来的规则这张单已不能用。弹层同打开时一样只能换一条，
     * 今日行情不再发；这张单的皮重不换成那条规则的新包装箱。
     */
    @Test
    fun ruleDisabledOrMovedWhileEditingLeavesOnlyChangingIt() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        val elsewhere = listOf("停用" to { enabled = false }, "换规格" to { specId = 32L })
        for ((what, change) in elsewhere) {
            enabled = true
            specId = 31L
            boxId = BOX2
            coef = "0.5"
            openSheet(vm)
            pickBox1(vm)
            vm.stepCoef(up = true)
            vm.onRulePriceInput("170")
            change()
            val before = writes.size
            vm.saveRule()
            until("$what：存完") { !vm.ruleSheet.value.busy && writes.size > before }
            linger()

            val st = vm.ruleSheet.value
            assertNull(st.rule, what)
            assertTrue(st.ruleGone, what)
            assertTrue(st.changing, what)
            assertEquals("", st.error, what)
            assertEquals(Tare(Jin.of(4.0), "2号箱"), vm.ui.value.tare, what)
            assertEquals(Jin.of(-4.0), deps.scale.readings.value?.raw, what)
            assertEquals(listOf("PUT /api/rules/$RULE_ID"), writes.drop(before).map { it.substringBeforeLast(' ') }, what)
        }
    }

    /**
     * 昨天开的单今天从草稿接着做：本单按批次日期（昨天）计价，今日行情改的是今天的价，动不了这张单、却会改了今天别的单。
     * 弹层不给改今日行情；包装箱、尾差照常改。服务器当日看 bootstrap 的 date，不看手机日期（测试里的时钟在 1970 年）。
     */
    @Test
    fun anOrderFromYesterdayCannotChangeTodaysPrice() = flow { deps, newVm ->
        val yesterday = newVm()
        startOrder(deps, yesterday)
        weighOneBox(deps, yesterday, 4)
        weighOneBox(deps, yesterday, 4)
        serverDay = "2026-11-17"
        val vm = newVm()
        vm.startFromDraft()
        until("恢复称重") { vm.ui.value.ready }
        vm.onConfirmWeighing()
        until("汇总页计价") { vm.summary.value.quote?.unitPrice != null }
        openSheet(vm)
        assertFalse(vm.ruleSheet.value.pricedToday)

        vm.onRulePriceInput("200")
        assertFalse(vm.ruleSheet.value.dirty)
        pickBox1(vm)
        vm.stepCoef(up = true)
        vm.saveRule()
        until("存完") { !vm.ruleSheet.value.busy && writes.isNotEmpty() }
        linger()

        assertEquals(listOf("PUT /api/rules/$RULE_ID"), writes.map { it.substringBeforeLast(' ') })
        assertEquals("", vm.ruleSheet.value.error)
        assertEquals("1号箱", vm.ruleSheet.value.boxName)
        assertEquals("2026-11-16", JsonParser.parseString(quotes.last()).asJsonObject.get("date").asString)
        assertEquals(emptyList(), contract.violations.toList())
    }

    /** 保存后重取本单报价回来之前，弹层不把保存前的价当作本单收购价；回来后是新价。 */
    @Test
    fun afterSavingTheOldPriceIsNotShownUntilTheNewQuoteArrives() = flow { deps, newVm ->
        val vm = newVm()
        toSummary(deps, vm)
        openSheet(vm)
        assertEquals(181.0, vm.ruleSheet.value.unitPrice)
        vm.onRulePriceInput("170")
        val held = CountDownLatch(1)
        holdQuote = held
        vm.saveRule()
        until("保存完、重取报价在等") { holdQuote == null && !vm.ruleSheet.value.busy }

        assertFalse(vm.ruleSheet.value.dirty)
        assertNotEquals(181.0, vm.ruleSheet.value.unitPrice)
        assertEquals(PricePreview.Repricing, vm.ruleSheet.value.preview)

        held.countDown()
        // 170 + 0.5 × 2 = 171 元/箱
        until("新价") { vm.ruleSheet.value.unitPrice == 171.0 }
        assertEquals(PricePreview.Now, vm.ruleSheet.value.preview)
        assertEquals(171.0, vm.summary.value.quote?.unitPrice)
    }

    private companion object {
        const val RULE_ID = 61L
        const val BOX1 = 50L
        const val BOX2 = 51L

        /** `GET /api/tares`：含一个已停用的。 */
        const val TARES = """[{"id":$BOX1,"name":"1号箱","tareJin":3,"hotkey":true,"enabled":true},
            {"id":$BOX2,"name":"2号箱","tareJin":4,"hotkey":true,"enabled":true},
            {"id":52,"name":"旧款木箱","tareJin":8.4,"hotkey":false,"enabled":false}]"""
    }
}
