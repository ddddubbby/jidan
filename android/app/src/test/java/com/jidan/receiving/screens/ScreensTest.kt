package com.jidan.receiving.screens

import android.text.Layout
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.jidan.receiving.ui.weigh.LcdDigits
import androidx.lifecycle.ViewModelProvider
import com.jidan.receiving.DeviceFactory
import com.jidan.receiving.MainActivity
import com.jidan.receiving.R
import com.jidan.receiving.appContainer
import com.jidan.receiving.device.fake.FakeScale
import com.jidan.receiving.ui.weigh.ReceivingViewModel
import com.jidan.receiving.ui.weigh.TareSync
import com.jidan.receiving.ui.weigh.WeighController
import com.jidan.receiving.ui.widgets.NumText
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 渲染截图（F4-1）：真跑 MainActivity（模拟版），后端用 MockWebServer 回放，秤和打印机是 FakeScale / FakePrinter，
 * 走一遍登录 → 建单 → 称重 → 汇总 → 完成，每个状态存一张 PNG。
 * 只由 `./gradlew :app:screens` 运行；默认的单测验收不跑。渲染在 Robolectric 原生图形（L1）下，不是真机，字体可能略有差别。
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScreensTest(private val widthDp: Int, private val fontScale: Float) {
    private lateinit var server: MockWebServer
    private lateinit var controller: ActivityController<MainActivity>
    private var h: ScreenHarness? = null

    /** 为 true 时 bootstrap 连不上（改价弹层打开时取今日行情失败的样子）。 */
    @Volatile private var bootstrapDown = false

    private val config = "$widthDp-${String.format(Locale.ROOT, "%.1f", fontScale)}"

    @Before
    fun setUp() {
        // 只在 :app:screens 里跑（它会设 screens.run）；默认的单测验收即使扫到这个类也跳过
        Assume.assumeTrue(RUN)
        server = MockWebServer().apply { dispatcher = withOldRule; start() }
        RuntimeEnvironment.setQualifiers("+w${widthDp}dp-h${HEIGHT_DP}dp-port-xxhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        h = ScreenHarness({ controller.get() }, config, File(OUT_ROOT, config), ONLY)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun allowList(): OrphanAllowList =
        File("screens-orphan-allow.tsv").takeIf { it.exists() }?.let { OrphanAllowList.parse(it.readText()) }
            ?: OrphanAllowList.EMPTY

    private fun text(id: Int) = controller.get().findViewById<EditText>(id)

    /** 顶栏的秤正常时只剩图标，“秤已连接”写在它的无障碍说明里。 */
    private fun scaleConnected() = controller.get().findViewById<TextView>(R.id.chipScale)?.contentDescription == "秤已连接"

    /** 控件上显示的字，只留字、数字和小数点（不计数字与单位之间的各种空格）：右栏统计“10 箱”读作“10箱”。 */
    private fun shown(id: Int): String =
        controller.get().findViewById<TextView>(id).text.filter { it.isLetterOrDigit() || it == '.' }.toString()

    /** 称重框各状态的高（dp）：整框、分栏、皮重区，收尾时写进 panel-heights.tsv。 */
    private val panelHeights = linkedMapOf<String, List<Int>>()

    private fun measurePanel(name: String) {
        val act = controller.get()
        val dp = act.resources.displayMetrics.density
        panelHeights[name] = listOf(R.id.scalePanel, R.id.scaleSplit, R.id.tareRegion)
            .map { (act.findViewById<View>(it).height / dp).roundToInt() }
    }

    /** 做一步、拍图，再量称重框。 */
    private fun weighStep(name: String, body: () -> Unit) {
        h!!.step(name, body)
        h!!.run("量 $name") { measurePanel(name) }
    }

    private fun vm(): ReceivingViewModel =
        ViewModelProvider(controller.get(), ReceivingViewModel.Factory(controller.get().appContainer()))[ReceivingViewModel::class.java]

    /**
     * 只为截图：把这一单的皮重状态改成“下发失败”（模拟秤的 setDigitalTare 不会失败，走不到这个状态）。
     * 与 WeighController.pushTare 失败时一样：状态机里去掉皮重（不记箱），tareSync 记成失败，再发布界面。
     */
    private fun failTareForScreens(vm: ReceivingViewModel) {
        val ctl = ReceivingViewModel::class.java.getDeclaredField("ctl").apply { isAccessible = true }.get(vm) as WeighController
        ctl.machine?.setTare(null)
        WeighController::class.java.getDeclaredField("tareSync").apply { isAccessible = true }
            .set(ctl, TareSync.Failed("秤没有响应"))
        ReceivingViewModel::class.java.getDeclaredMethod("publish").apply { isAccessible = true }.invoke(vm)
    }

    @Test
    fun renderAllScreens() {
        val h = h!!
        val act = { controller.get() }

        // 登录
        h.step("01-login-empty") { }
        h.step("02-login-filled") {
            val url = server.url("/").toString()
            act().appContainer().prefs.serverUrl = url
            text(R.id.serverUrl).setText(url)
            text(R.id.phone).setText("13900001111")
            text(R.id.password).setText("egg123")
            h.advance(100)
        }
        h.run("登录") {
            h.clickId(R.id.action)
            h.waitFor("进入建单页") { act().findViewById<android.view.View>(R.id.tail)?.isShown == true }
            h.waitFor("建单页数据") { h.hasText("最近") }
            h.advance(1500) // 设备卡片上秤与打印机连上
        }

        // 建单
        h.step("03-create-empty") { }
        h.step("04-create-1234") {
            text(R.id.tail).setText("1234")
            h.waitFor("尾号 1234 的农户") { h.hasText("王秀英") }
        }
        h.step("05-create-lisi") {
            h.click("李四")
            // 规则不绑农户：按名称选，选了就带出商品、规格与包装箱
            h.waitFor("列出收购规则") { h.hasText("粉蛋李四收购定价方案") }
            h.click("粉蛋李四收购定价方案")
        }
        h.step("06-create-ready") {
            h.click("1号仓库")
            h.waitFor("三步齐了") { h.hasText("开始收蛋") }
        }
        // FB-1：规则下面是今日行情，点“改价”改服务器当日这个规格的基准价；回放的后端还没放开给磅秤员，拒绝的原话照登
        h.step("06a-create-price-sheet") {
            h.waitFor("今日基准价") { h.hasText("今日基准价 180") }
            h.click("改价")
            h.waitFor("改价弹层") { h.hasDialogText("基准价（元/箱）") && h.hasDialogText("价格没变") }
        }
        h.step("06b-create-price-refused") {
            val sheet = h.dialogs().last()
            sheet.findViewById<EditText>(R.id.priceInput).setText("185")
            h.waitFor("能保存") { sheet.findViewById<TextView>(R.id.priceSave).text.toString() == "保存" }
            h.clickExact("保存")
            h.waitFor("拒绝的原话") { h.hasDialogText(REFUSED) }
        }
        h.run("关掉改价弹层") {
            h.click("关闭")
            h.waitFor("弹层关了") { h.dialogs().isEmpty() }
        }
        // 弹层打开时先向服务器取今日行情：连不上就写明原因，按钮是重取
        h.step("06c-create-price-retry") {
            bootstrapDown = true
            h.click("改价")
            h.waitFor("没取到基准价") { h.hasDialogText("重新获取基准价") }
        }
        h.run("重取今日行情") {
            bootstrapDown = false
            h.clickExact("重新获取基准价")
            h.waitFor("取到了") { h.hasDialogText("价格没变") }
            h.click("关闭")
            h.waitFor("弹层关了") { h.dialogs().isEmpty() }
        }
        // 点磅秤员名字：与“放弃这一单？”同一种底部弹层，按钮是应用自己的“取消”
        h.step("06d-create-logout-sheet") {
            h.clickId(R.id.account)
            h.waitFor("退出登录弹层") { h.hasDialogText("退出登录？") && h.hasDialogText("取消") }
        }
        h.run("不退出") {
            h.clickExact("取消")
            h.waitFor("弹层关了") { h.dialogs().isEmpty() }
        }

        // 称重
        h.run("开始收蛋") {
            h.click("开始收蛋")
            // 皮重已取自规则打包的 2号包装箱
            h.waitFor("进入称重页") { h.hasText("2号包装箱") }
            h.advance(1500)
        }
        weighStep("07-weigh-tare") { h.waitFor("皮重已下发") { h.hasText("已下发") } }
        // 仪表主窗：七段的“276.40 斤”“−4.00 斤”（整数补到 4 位）按此刻的字号放得进一行，字号不低于 36（随系统字号）
        h.run("读数放得进左栏") {
            val weight = act().findViewById<TextView>(R.id.weight)
            val avail = weight.width - weight.compoundPaddingLeft - weight.compoundPaddingRight
            for (reading in listOf("276.40", "-4.00")) {
                val w = Layout.getDesiredWidth(LcdDigits.apply(NumText.weight(act(), reading, "斤"), reading.length, intSlots = 4), weight.paint)
                check(w <= avail) { "$reading 斤放不下：$w > $avail" }
            }
            val min = act().resources.getDimension(R.dimen.type_weight_min)
            check(weight.textSize >= min) { "读数字号 ${weight.textSize} 低于 $min" }
        }
        val scale = DeviceFactory.fakeScale
        // FB-5、0.2.2-2.2：秤断开时称重框左栏换成连接按钮，右栏与皮重行仍在、皮重标“待下发”；恢复后重新下发皮重
        weighStep("07a-weigh-scale-lost") {
            scale.reachable = false
            h.waitFor("秤断开") { h.hasText("秤断开了") }
            h.waitFor("断开时仍显示皮重") { h.hasText("2号包装箱") }
            h.waitFor("断开时皮重待下发") { h.hasText("待下发") }
        }
        h.run("恢复秤") {
            scale.reachable = true
            h.waitFor("秤重新连上") { scaleConnected() }
            h.waitFor("重连后皮重已下发") { h.hasText("已下发") }
            h.advance(600)
        }
        // 0.2.2-2.1：不列皮重热键；皮重行的「称空箱」露出“记为皮重”那张卡，按钮改写“收起”，再点收起
        h.step("07b-weigh-empty-box") {
            h.clickId(R.id.changeTare)
            h.waitFor("露出记为皮重") { h.hasText("记为皮重") && h.hasText("收起") }
        }
        h.run("收起称空箱") {
            h.clickId(R.id.changeTare)
            h.waitFor("称空箱收起") { !h.hasText("记为皮重") && h.hasText("称空箱") }
            h.advance(600)
        }
        weighStep("08-weigh-settling") {
            scale.placeOneBox(FakeScale.CASE_NETS_C[0])
            h.advance(300)
        }
        weighStep("09-weigh-recorded") { h.advance(1800) }
        h.step("10-weigh-10boxes") {
            for (i in 1 until FakeScale.CASE_NETS_C.size) {
                scale.removeLoad()
                h.advance(1800)
                scale.placeOneBox(FakeScale.CASE_NETS_C[i])
                h.advance(1800)
            }
            h.waitFor("记满 10 箱") { shown(R.id.countValue) == "10箱" }
            // 右栏的数字比它的单位大（单位小一号，次级色）
            val count = act().findViewById<TextView>(R.id.countValue)
            val text = count.text as Spanned
            val at = text.indexOf("箱")
            val unit = text.getSpans(at, at + 1, RelativeSizeSpan::class.java).single().sizeChange
            check(unit < 1f) { "箱数的单位没有缩小：$unit" }
        }

        // 弹层
        h.step("11-ledger-sheet") { h.click("全部") }
        h.step("12-box-sheet") {
            h.dismissDialogs()
            h.clickExact("第 10 箱")
        }
        h.step("13-box-manual") { h.click("手工录入") }
        h.step("14-devices-sheet") {
            h.dismissDialogs()
            h.clickId(R.id.chipScale)
        }
        h.step("15-leave-dialog") {
            h.dismissDialogs()
            h.clickId(R.id.back)
            h.waitFor("放弃提示") { h.hasText("放弃这一单？") }
        }

        // 汇总、规则、完成
        h.step("16-summary") {
            h.click("继续称")
            h.dismissDialogs()
            h.click("确认计量完毕")
            h.waitFor("汇总页出金额") { h.hasText("提交单据") }
        }
        h.step("17-rule-sheet") {
            h.clickId(R.id.factRule)
            h.waitFor("规则弹层读完") { h.hasDialogText("尾差") }
        }
        // FB-4：规则弹层里改这条规则的包装箱、每斤尾差、今日行情。点“换”列出启用的包装箱，现在用的那个绿底
        h.step("17a-rule-sheet-boxes") {
            h.clickExact("换")
            h.waitFor("列出包装箱") { h.hasDialogText("3号包装箱") && h.hasDialogText("收起") }
        }
        // 换了包装箱、尾差加一步、今日行情填 170：计价预览试算不了行情价，本单价写“保存后重算”
        h.step("17b-rule-sheet-edited") {
            h.clickExact("1号包装箱")
            // 加号是 Lucide 图标，按钮上没有字：按 id 点
            h.dialogs().last().findViewById<android.view.View>(R.id.coefPlus).performClick()
            h.advance(50)
            h.dialogs().last().findViewById<EditText>(R.id.priceInput).setText("170")
            h.waitFor("三项都改了") { h.hasDialogText("保存后重算") && h.hasDialogText("改回跟随基准价") }
        }
        // 今日行情填得存不了：保存按钮写明缺什么
        h.step("17c-rule-sheet-blocked") {
            h.dialogs().last().findViewById<EditText>(R.id.priceInput).setText("170.555")
            h.waitFor("按钮写明") { h.hasDialogText("最多两位小数") }
        }
        h.run("还原") {
            h.clickExact("还原")
            h.waitFor("改动丢掉") { !h.hasDialogText("保存后重算") && h.hasDialogText("更换规则") }
        }
        h.step("18-done") {
            h.dismissDialogs()
            h.click("提交单据")
            h.waitFor("完成页") { h.hasText("再收一单") }
        }

        // 0.2.2-2.1：选了没设包装箱的旧规则，称重页挡住，标题写明缺包装箱，“更换规则”点了直接列出可换的规则
        h.run("再收一单，选旧规则") {
            scale.removeLoad()
            h.advance(600)
            // 完成页防连点（提交后 500ms 内点“再收一单”不算），按真时间算：没跳走就再点
            h.waitFor("回到建单页") {
                if (h.hasText("再收一单")) h.click("再收一单")
                act().findViewById<android.view.View>(R.id.tail)?.isShown == true
            }
            text(R.id.tail).setText("1234")
            h.waitFor("尾号 1234 的农户") { h.hasText("王秀英") }
            h.click("李四")
            h.waitFor("列出收购规则") { h.hasText(OLD_RULE_NAME) }
            h.click(OLD_RULE_NAME)
            if (!h.hasText("开始收蛋")) h.click("1号仓库")
            h.waitFor("三步齐了") { h.hasText("开始收蛋") }
            h.click("开始收蛋")
            h.waitFor("称重页挡住") { h.hasText("这条规则没有包装箱") }
        }
        weighStep("19-weigh-missing-box") {
            scale.placeOneBox(FakeScale.CASE_NETS_C[0])
            h.advance(1800)
            check(shown(R.id.countValue) == "0箱") { "缺包装箱时记了箱" }
        }
        h.step("20-rule-sheet-change") {
            h.clickExact("更换规则")
            h.waitFor("直接列出可换的规则") { h.hasDialogText("粉蛋360通用收购方案") }
        }
        h.step("21-weigh-rule-changed") {
            scale.removeLoad()
            h.advance(1800)
            h.click("粉蛋360通用收购方案")
            h.waitFor("换上规则的包装箱") { !h.hasText("这条规则没有包装箱") && h.hasText("已下发") }
            h.dismissDialogs()
        }

        // 称重框的其余状态（方案 C 逐个看）：一次放 3 箱、待拿下、几箱？、重称、负零点、皮重下发失败、手录箱
        weighStep("21a-weigh-merged3") {
            scale.placeBoxes(FakeScale.CASE_NETS_C.take(3).toList())
            h.advance(1800)
            h.waitFor("一次记 3 箱") { shown(R.id.countValue) == "3箱" && h.hasText("净重（3 箱）") }
        }
        // 秤断开再连上时 3 箱还在秤上：要先拿下。模拟秤重连后报的是不稳定读数，再放一次同样的重量让它稳下来
        weighStep("21b-weigh-hold") {
            scale.reachable = false
            h.waitFor("秤断开") { h.hasText("秤断开了") }
            scale.reachable = true
            h.waitFor("秤重新连上") { scaleConnected() && h.hasText("已下发") }
            scale.placeBoxes(FakeScale.CASE_NETS_C.take(3).toList())
            h.advance(1800)
            h.waitFor("待拿下") { h.hasText("待拿下") }
        }
        // 5 箱比标准重、按 6 箱又偏轻：两种都在容差里，等磅秤员点
        weighStep("21c-weigh-ask") {
            scale.removeLoad()
            h.advance(1800)
            scale.placeBoxes(List(5) { 4820 }, boxTareCenti = 300)
            h.advance(1800)
            h.waitFor("问几箱") { h.hasText("几箱？") && h.hasText("6 箱") }
        }
        // 点“5 箱”记成一组；再手工加一箱，最近几箱里那一行带“手录”
        weighStep("21d-weigh-manual") {
            h.clickExact("5 箱")
            h.waitFor("记成 5 箱") { shown(R.id.countValue) == "8箱" }
            scale.removeLoad()
            h.advance(1800)
            vm().addManual(46.0)
            h.advance(600)
            h.waitFor("手录的一箱") { shown(R.id.countValue) == "9箱" && h.hasText("手录") }
        }
        // 只有单独记的一箱能重称（一组的没有“重称”）
        weighStep("21e-weigh-reweigh") {
            h.clickExact("第 9 箱")
            h.click("重称")
            h.dismissDialogs()
            h.waitFor("重称第 9 箱") { h.hasText("净重（重称第 9 箱）") }
        }
        weighStep("21f-weigh-negative-zero") {
            h.clickId(R.id.cancelReweigh)
            scale.negativeZero = true
            h.advance(1800)
            h.waitFor("负零点") { h.hasText("请消除负零点") }
        }
        // 模拟秤不会拒收皮重：测试里把这一单的皮重状态直接改成“下发失败”，画出来的样子与真秤没响应时相同
        weighStep("21g-weigh-tare-failed") {
            scale.negativeZero = false
            h.advance(1800)
            h.waitFor("负零点消除后皮重重新下发") { !h.hasText("请消除负零点") && h.hasText("已下发") }
            failTareForScreens(vm())
            h.waitFor("皮重下发失败") { h.hasText("下发失败") && h.hasText("重新设皮重") }
        }
        h.run("重新设皮重") {
            h.clickId(R.id.retryTare)
            h.waitFor("重新设上皮重") { h.hasText("已下发") && !h.hasText("下发失败") }
            h.advance(600)
        }
        // FB-14：三位数箱数加五位数总重，右栏最长的样子：数字往下缩，不省略、不断行
        weighStep("22-weigh-104boxes") {
            val vm = vm()
            // 大重量放在前面，最近几箱仍是常见的 46 斤上下
            vm.addManual(5000.0)
            val big = vm.ui.value.count
            vm.seedAdaptBoxes(104)
            vm.editManual(big, 5000.0 + 10424.7 - vm.ui.value.totalNet.toDouble())
            h.advance(600)
            h.waitFor("104 箱、五位数总重") { shown(R.id.countValue) == "104箱" && shown(R.id.totalValue) == "10424.7斤" }
        }

        // 同一尺寸下，称重仪表在空秤、已记录、合并 3 箱、待拿下、断开这几个状态下一样高。
        // 几箱？不在内：主窗里展开两颗选箱键，仪表长高（UI-4，概念图八态）
        h.run("称重框同高") {
            File(OUT_ROOT, config).resolve("panel-heights.tsv").writeText(
                "step\tpanel\tsplit\ttare\n" + panelHeights.entries.joinToString("") { (k, v) -> "$k\t${v.joinToString("\t")}\n" },
            )
            val same = listOf("07-weigh-tare", "07a-weigh-scale-lost", "09-weigh-recorded", "21a-weigh-merged3", "21b-weigh-hold")
                .mapNotNull { panelHeights[it]?.first()?.let { v -> it to v } }
            check(same.map { it.second }.distinct().size <= 1) { "称重框高度随状态变：$same" }
        }
        h.finish(OUT_ROOT, allowList())
    }

    /** 回放里加一条没设包装箱的旧规则（改版前留下的那种），并回放还没记箱时的计价。 */
    private val withOldRule = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val key = "${request.method} ${request.path.orEmpty().substringBefore('?')}"
            if (key == "POST /api/orders/quote" && request.body.clone().readUtf8().contains("\"boxNetJin\":[]")) {
                return json("""{"boxCount":0,"totalJin":0,"standardNetJin":45,"basePrice":180,"issues":[]}""")
            }
            if (key == "PUT /api/base-prices") {
                return MockResponse().setResponseCode(403).setBody("""{"code":"WRONG_CLIENT","message":"$REFUSED"}""")
            }
            if (key == "GET /api/app/bootstrap" && bootstrapDown) {
                return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
            }
            val res = ScreenFixtures.dispatcher.dispatch(request)
            return when (key) {
                "GET /api/app/bootstrap" -> json(res.getBody()!!.readUtf8().replace("\"rules\":[", "\"rules\":[$OLD_RULE,"))
                "GET /api/rules" -> json("[$OLD_RULE," + res.getBody()!!.readUtf8().trim().removePrefix("["))
                else -> res
            }
        }

        private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    }

    companion object {
        const val OLD_RULE_NAME = "粉蛋旧收购方案"

        /** 还没放开基准价给磅秤员的后端回的话（AuthConfig）。 */
        const val REFUSED = "磅秤员账号不能使用这个功能"
        const val OLD_RULE = """{"id":64,"name":"$OLD_RULE_NAME","kind":"BUY","productId":21,"productName":"粉蛋","specId":31,
            "specName":"360枚/箱","stdNetJin":45,"lossJin":0,"coef":1,"enabled":true}"""

        val RUN: Boolean = System.getProperty("screens.run") != null
        val HEIGHT_DP: Int = System.getProperty("screens.height")?.toIntOrNull() ?: 852
        val OUT_ROOT = File("build/screens")
        val ONLY: Set<String> = System.getProperty("screens.only").orEmpty().split(',').filter { it.isNotBlank() }.toSet()

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun matrix(): Collection<Array<Any>> {
            val spec = System.getProperty("screens.matrix")
                ?: if (System.getProperty("screens.full") != null) {
                    "360:1.0,360:1.3,393:1.0,393:1.3,411:1.0,411:1.3"
                } else {
                    "393:1.0"
                }
            return spec.split(',').filter { it.isNotBlank() }.map {
                val (w, f) = it.trim().split(':')
                arrayOf<Any>(w.toInt(), f.toFloat())
            }
        }
    }
}
