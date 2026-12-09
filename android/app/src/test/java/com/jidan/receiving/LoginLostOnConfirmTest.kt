package com.jidan.receiving

import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.Tare
import com.jidan.receiving.data.SessionUser
import com.jidan.receiving.screens.ScreenFixtures
import com.jidan.receiving.ui.weigh.ReceivingViewModel
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * 点“确认计量完毕”后拉计价时登录失效（公司被停用、账号被停用或密码被重置，多租户方案 8.2）。
 * 真跑 MainActivity（模拟版），后端用 MockWebServer 回放（数据同 [ScreenFixtures]），公司停用时每个请求都回 401。
 * 不闪退，回到登录页写明“登录已失效”；停用期间再登录给后端原话；恢复后同一账号登录回到汇总页，草稿还在，能提交。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LoginLostOnConfirmTest {
    private lateinit var server: MockWebServer
    private lateinit var controller: ActivityController<MainActivity>

    @Volatile private var companyDisabled = false
    private val submitted = CopyOnWriteArrayList<String>()

    /** 主线程上没接住的异常：真机上就是闪退。Robolectric 只把它打印出来，这里记下，等的时候一有就算失败。 */
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    private val backend = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val key = "${request.method} ${request.path.orEmpty().substringBefore('?')}"
            if (companyDisabled && key != "GET /api/app/version") {
                // 后端 AuthService：登录时密码对但公司停用是 BAD_CREDENTIALS，带令牌的请求是 UNAUTHENTICATED，原话相同
                val code = if (key == "POST /api/auth/login") "BAD_CREDENTIALS" else "UNAUTHENTICATED"
                return MockResponse().setResponseCode(401).setHeader("Content-Type", "application/json")
                    .setBody("""{"code":"$code","message":"$DISABLED"}""")
            }
            if (key == "POST /api/orders") submitted += request.body.clone().readUtf8()
            return ScreenFixtures.dispatcher.dispatch(request)
        }
    }

    @Before
    fun setUp() {
        // 实机版的设备是真蓝牙，Robolectric 里连不上；演示版没有登录页，失效后立刻以演示账号重登
        Assume.assumeTrue(DeviceFactory.isSim && !DemoMode.enabled)
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        server = MockWebServer().apply { dispatcher = backend; start() }
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        if (::server.isInitialized) server.shutdown()
    }

    @Test
    fun companyDisabledWhileConfirmingGoesBackToLoginAndTheDraftIsSubmittedAfterRestore() {
        // 孙师傅已登录，本机有一张称了 3 箱的单
        val c = ApplicationProvider.getApplicationContext<ReceivingApp>().container
        c.prefs.serverUrl = server.url("/").toString()
        c.prefs.lastPhone = PHONE
        c.setSession(SessionUser(ScreenFixtures.TOKEN, "孙师傅", PHONE, "SCALE"))
        c.sessionStore.save(draft())
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitFor("草稿恢复到称重页") { at(R.id.weighFragment) && vm().ui.value.ready }
        assertEquals(3, vm().ui.value.boxes.size)

        // 公司被停用，这时点“确认计量完毕”：拉计价回 401
        companyDisabled = true
        view<View>(R.id.finish).performClick()
        waitFor("回到登录页并写明登录已失效") { at(R.id.loginFragment) && text(R.id.error) == "登录已失效" }
        settle()
        assertEquals(R.id.loginFragment, destination())

        // 停用期间再登录：后端原话
        login()
        waitFor("公司停用的原话") { text(R.id.error) == DISABLED }

        // 恢复公司后同一账号登录：回到汇总页，那张单接着提交
        companyDisabled = false
        login()
        waitFor("回到汇总页且计价回来") { at(R.id.summaryFragment) && vm().summary.value.canSubmit }
        assertEquals("李四", vm().summary.value.farmerName)
        view<View>(R.id.primary).performClick()
        waitFor("提交完成") { at(R.id.doneFragment) }
        val body = JsonParser.parseString(submitted.single()).asJsonObject
        assertEquals(11L, body.get("vendorId").asLong)
        assertEquals(3, body.getAsJsonArray("boxes").size())
    }

    private fun draft(): Session {
        var s = Session(
            batchNo = ScreenFixtures.BATCH_NO,
            farmer = Pick(11, "李四"),
            product = Pick(21, "粉蛋"),
            spec = Pick(31, "360枚/箱"),
            warehouse = Pick(41, "1号仓库"),
            tare = Tare(Jin.of(2.0), "2号包装箱"),
            stdNet = Jin.of(45.0),
            rule = Pick(61, "粉蛋李四收购定价方案"),
        )
        listOf(46.5, 45.8, 46.0).forEach { s = s.addManual(Jin.of(it)) }
        return s
    }

    private fun login() {
        view<EditText>(R.id.password).setText("scale-demo-1234")
        settle()
        view<View>(R.id.action).performClick()
    }

    private fun navHost() =
        controller.get().supportFragmentManager.findFragmentById(R.id.nav_host) as NavHostFragment

    private fun destination(): Int? = navHost().navController.currentDestination?.id

    /** 当前页已经换成 [id]（导航已到，页面也已建好）。 */
    private fun at(id: Int): Boolean =
        destination() == id && navHost().childFragmentManager.primaryNavigationFragment?.view != null

    /** 当前页里的控件：几个页面有同名 id（error、action），只在当前页里找。 */
    private fun <T : View> view(id: Int): T =
        navHost().childFragmentManager.primaryNavigationFragment!!.requireView().findViewById(id)

    private fun text(id: Int): String = view<TextView>(id).text.toString()

    private fun vm(): ReceivingViewModel =
        ViewModelProvider(controller.get(), ReceivingViewModel.Factory(controller.get().appContainer()))[ReceivingViewModel::class.java]

    private fun settle() {
        repeat(20) {
            idle()
            Thread.sleep(2)
        }
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        crashes.firstOrNull()?.let { throw AssertionError("闪退", it) }
    }

    /** 等条件成立：虚拟时间每次走 10ms，接口回放在别的线程上，所以真时间也让一点，最多等 20 秒。 */
    private fun waitFor(what: String, cond: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (true) {
            idle()
            if (cond()) return
            check(System.nanoTime() < deadline) { "等不到：$what（当前页 ${destination()?.let { controller.get().resources.getResourceEntryName(it) }}）" }
            Thread.sleep(5)
        }
    }

    private companion object {
        const val PHONE = "13700001111"
        const val DISABLED = "公司账号已停用，请联系软件服务商"
    }
}
