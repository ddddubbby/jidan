package com.jidan.receiving.device

import com.jidan.receiving.core.Jin
import com.jidan.receiving.device.fake.FakePrinter
import com.jidan.receiving.device.fake.FakeScale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LinkKeeperTest {
    @Test
    fun autoReconnectAfterLostWhenReachableAgain() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val printer = FakePrinter(backgroundScope, FakePrinter.MINE_ID)
        var scaleReach = true
        val keeper = LinkKeeper(
            scale = scale,
            printer = printer,
            scope = backgroundScope,
            isScaleReachable = { scaleReach },
            isPrinterReachable = { true },
            persistScaleId = {},
            persistPrinterId = {},
        )
        val connect = launch { scale.connect(FakeScale.MINE_ID) }
        advanceTimeBy(FakeScale.CONNECT_MS + 1)
        runCurrent()
        connect.join()
        assertEquals(LinkStatus.CONNECTED, scale.linkStatus.value)

        scaleReach = false
        scale.reachable = false
        assertEquals(LinkStatus.LOST, scale.linkStatus.value)

        scaleReach = true
        scale.reachable = true
        keeper.start()
        advanceTimeBy(LinkKeeper.RECONNECT_MS + FakeScale.CONNECT_MS + 200)
        runCurrent()
        assertEquals(LinkStatus.CONNECTED, scale.linkStatus.value)
        keeper.stop()
    }

    /** FB-6：登录时秤不在附近，第一次没连上（未连接，不是丢失）；秤回来后照样定时重连。 */
    @Test
    fun reconnectsARememberedScaleThatNeverConnected() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val printer = FakePrinter(backgroundScope, FakePrinter.MINE_ID)
        var scaleReach = false
        scale.reachable = false
        val keeper = LinkKeeper(
            scale = scale,
            printer = printer,
            scope = backgroundScope,
            isScaleReachable = { scaleReach },
            isPrinterReachable = { true },
            persistScaleId = {},
            persistPrinterId = {},
        )
        keeper.start()
        advanceTimeBy(3000)
        runCurrent()
        assertEquals(LinkStatus.DISCONNECTED, scale.linkStatus.value)

        scaleReach = true
        scale.reachable = true
        advanceTimeBy(LinkKeeper.RECONNECT_MS + FakeScale.CONNECT_MS + 1000)
        runCurrent()
        assertEquals(LinkStatus.CONNECTED, scale.linkStatus.value)
        keeper.stop()
    }

    /** FB-6：“连接上次的秤”点了就连，不等下一轮定时重连；连上后记住这台。 */
    @Test
    fun connectNowDoesNotWaitForTheNextReconnect() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val printer = FakePrinter(backgroundScope, FakePrinter.MINE_ID)
        var scaleReach = false
        scale.reachable = false
        var remembered: String? = null
        val keeper = LinkKeeper(
            scale = scale,
            printer = printer,
            scope = backgroundScope,
            isScaleReachable = { scaleReach },
            isPrinterReachable = { true },
            persistScaleId = { remembered = it },
            persistPrinterId = {},
        )
        keeper.start()
        advanceTimeBy(3000)
        runCurrent()
        assertEquals(LinkStatus.DISCONNECTED, scale.linkStatus.value)

        scaleReach = true
        scale.reachable = true
        keeper.scaleLink.connectNow()
        advanceTimeBy(FakeScale.CONNECT_MS)
        runCurrent()
        assertEquals(LinkStatus.CONNECTED, scale.linkStatus.value)
        assertEquals(FakeScale.MINE_ID, remembered)
        keeper.stop()
    }

    /** FB-6：秤一直不回连接结果，停在连接中。超过 CONNECT_STALL_MS 后按钮可点；点了作废这一次、重新连。 */
    @Test
    fun connectingTooLongCanBeRetried() = runTest {
        val scale = SilentScale()
        val printer = FakePrinter(backgroundScope, FakePrinter.MINE_ID)
        val keeper = LinkKeeper(
            scale = scale,
            printer = printer,
            scope = backgroundScope,
            isScaleReachable = { true },
            isPrinterReachable = { true },
            persistScaleId = {},
            persistPrinterId = {},
        )
        keeper.start()
        runCurrent()
        assertEquals(LinkStatus.CONNECTING, scale.linkStatus.value)
        advanceTimeBy(LinkKeeper.CONNECT_STALL_MS - 1)
        runCurrent()
        assertFalse(keeper.scaleLink.stalled.value)
        assertEquals(1, scale.attempts)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(keeper.scaleLink.stalled.value)

        scale.answers = true
        keeper.scaleLink.connectNow()
        runCurrent()
        assertEquals(2, scale.attempts)
        assertEquals(LinkStatus.CONNECTED, scale.linkStatus.value)
        assertFalse(keeper.scaleLink.stalled.value)
        keeper.stop()
    }

    /** 蓝牙没开 / 没授权时登录不去连；条件满足后补连，APP-01。 */
    @Test
    fun connectsRememberedDevicesOnlyOnceBluetoothIsReady() = runTest {
        val scale = FakeScale(backgroundScope, FakeScale.MINE_ID)
        val printer = FakePrinter(backgroundScope, FakePrinter.MINE_ID)
        var ready = false
        val keeper = LinkKeeper(
            scale = scale,
            printer = printer,
            scope = backgroundScope,
            isScaleReachable = { true },
            isPrinterReachable = { true },
            persistScaleId = {},
            persistPrinterId = {},
            canConnect = { ready },
        )
        keeper.start()
        advanceTimeBy(3000)
        runCurrent()
        assertEquals(LinkStatus.DISCONNECTED, scale.linkStatus.value)
        assertEquals(LinkStatus.DISCONNECTED, printer.linkStatus.value)

        ready = true
        advanceTimeBy(2 * FakeScale.CONNECT_MS + 1000)
        runCurrent()
        assertEquals(LinkStatus.CONNECTED, scale.linkStatus.value)
        assertEquals(LinkStatus.CONNECTED, printer.linkStatus.value)
        keeper.stop()
    }

    /** 连接一直没有结果的秤（[answers] 为假时）；被取消时回到未连接，同 `LanstarScale`。 */
    private class SilentScale : Scale {
        override val linkStatus = MutableStateFlow(LinkStatus.DISCONNECTED)
        override val readings = MutableStateFlow<DeviceScaleReading?>(null)
        override val batteryLow = MutableStateFlow(false)
        override val pairedId = MutableStateFlow<String?>(FakeScale.MINE_ID)
        var answers = false
        var attempts = 0

        override suspend fun search(): List<DiscoveredDevice> = emptyList()

        override suspend fun connect(id: String) {
            attempts++
            linkStatus.value = LinkStatus.CONNECTING
            if (answers) {
                linkStatus.value = LinkStatus.CONNECTED
                return
            }
            try {
                awaitCancellation()
            } finally {
                linkStatus.value = LinkStatus.DISCONNECTED
            }
        }

        override suspend fun disconnect() {
            linkStatus.value = LinkStatus.DISCONNECTED
        }

        override suspend fun setDigitalTare(jin: Jin) = Unit
        override suspend fun tareWeigh() = Unit
        override suspend fun clearTare() = Unit
    }
}
