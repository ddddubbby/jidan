package com.jidan.receiving.device.fake

import com.jidan.receiving.core.Jin
import com.jidan.receiving.device.DeviceScaleReading
import com.jidan.receiving.device.DiscoveredDevice
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.device.Scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 模拟秤（对照 lab/app-sim.html）。未经实物验证。
 * 异常开关供第 4 章选项走查：读数未扣皮 / 稳定标志失灵 / 去皮指令无效。
 *
 * 断开、丢失、重新连接都会清掉内部数字皮，APP 须重新下发（真秤重启后同样没有皮重）。
 *
 * 读数口径（对照真秤“设皮后回调的是已扣皮读数”，v7 7.2）：正常情况下回报 台面总重 − 数字皮，
 * 空秤时为负数（设 2斤 皮后空秤读 −2斤）；“读数未扣皮”打开时回报台面总重。有数字皮时去皮标志亮着。
 */
class FakeScale(
    private val scope: CoroutineScope,
    initialPairedId: String? = MINE_ID,
) : Scale {
    private val _link = MutableStateFlow(LinkStatus.DISCONNECTED)
    private val _readings = MutableStateFlow<DeviceScaleReading?>(null)
    private val _batteryLow = MutableStateFlow(false)
    private val _paired = MutableStateFlow(initialPairedId)

    override val linkStatus: StateFlow<LinkStatus> = _link.asStateFlow()
    override val readings: StateFlow<DeviceScaleReading?> = _readings.asStateFlow()
    override val batteryLow: StateFlow<Boolean> = _batteryLow.asStateFlow()
    override val pairedId: StateFlow<String?> = _paired.asStateFlow()

    /** 设备是否在手机附近（模拟台「断开/恢复」）。 */
    var reachable: Boolean = true
        set(value) {
            field = value
            if (!value && _link.value == LinkStatus.CONNECTED) {
                _link.value = LinkStatus.LOST
                _readings.value = null
                // 真秤断电或离开手机后没有 APP 下发的皮重，恢复连接后要重新下发（F1-3）
                digitalTareCenti = 0
            }
        }

    var batteryLowFlag: Boolean
        get() = _batteryLow.value
        set(value) { _batteryLow.value = value }

    /** 读数未扣皮：设了数字皮也照报台面总重（不减皮重）。 */
    var anomalyReadingNotNet: Boolean = false

    /** 稳定标志失灵：stable 恒为 false。 */
    var anomalyStableBroken: Boolean = false

    /** 去皮指令无效：忽略 SDK 去皮调用。 */
    var anomalyTareIgnored: Boolean = false

    /**
     * 负零点（模拟台「负零点」，0.2.2-2.3）：像秤盘上压着东西开机、开机后拿掉，零点落在负数上，读数比台面重量少
     * [NEGATIVE_ZERO_C]；重新开机也清掉了数字皮，去皮标志灭。关掉是磅秤员在秤上归了零，数字皮仍要 APP 重新下发。
     */
    var negativeZero: Boolean = false
        set(value) {
            field = value
            if (value) digitalTareCenti = 0
            reemit()
        }

    /** 内部台面目标重量（0.01斤），模拟放箱。 */
    private var targetCenti: Int = 0
    private var settleJob: Job? = null
    private var connectJob: Job? = null

    /** 当前数字皮（0.01斤）；仅 Fake 内部记，真正换算在 :core。 */
    private var digitalTareCenti: Int = 0
    private var lastStable: Boolean = true

    val catalog: List<DiscoveredDevice> = listOf(
        DiscoveredDevice(MINE_ID, "LS-S2", 3),
        DiscoveredDevice("B812", "LS-S2", 2),
        DiscoveredDevice("0C47", "LS-S1", 1),
    )

    override suspend fun search(): List<DiscoveredDevice> =
        if (reachable) catalog else emptyList()

    override suspend fun connect(id: String) {
        connectJob?.cancel()
        settleJob?.cancel()
        // 新建一条连接：之前下发的数字皮不带过来，由 APP 重新下发
        digitalTareCenti = 0
        if (!reachable || catalog.none { it.id == id }) {
            _link.value = LinkStatus.DISCONNECTED
            return
        }
        _paired.value = id
        _link.value = LinkStatus.CONNECTING
        val job = scope.launch {
            delay(CONNECT_MS)
            if (!reachable) {
                _link.value = LinkStatus.LOST
                return@launch
            }
            _link.value = LinkStatus.CONNECTED
            emitReading(stable = targetCenti == 0)
        }
        connectJob = job
        job.join()
    }

    override suspend fun disconnect() {
        connectJob?.cancel()
        settleJob?.cancel()
        _link.value = LinkStatus.DISCONNECTED
        _readings.value = null
        digitalTareCenti = 0
    }

    override suspend fun setDigitalTare(jin: Jin) {
        if (anomalyTareIgnored) return
        digitalTareCenti = jin.cents
        reemit()
    }

    override suspend fun tareWeigh() {
        if (anomalyTareIgnored) return
        // 空箱称重皮：取当时台面重
        digitalTareCenti = targetCenti.coerceAtLeast(0)
        reemit()
    }

    override suspend fun clearTare() {
        if (anomalyTareIgnored) return
        digitalTareCenti = 0
        reemit()
    }

    /** 模拟台：设置台面重量（0.01斤）。先不稳定再稳定。 */
    fun setLoadCenti(centi: Int) {
        targetCenti = centi.coerceAtLeast(0)
        settleJob?.cancel()
        if (_link.value != LinkStatus.CONNECTED) return
        settleJob = scope.launch {
            emitReading(stable = false)
            delay(UNSTABLE_MS)
            emitReading(stable = true)
        }
    }

    fun placeOneBox(netCenti: Int, boxTareCenti: Int = BOX_TARE_C) {
        setLoadCenti(netCenti + boxTareCenti)
    }

    fun placeBoxes(netCentis: List<Int>, boxTareCenti: Int = BOX_TARE_C) {
        setLoadCenti(netCentis.sum() + boxTareCenti * netCentis.size)
    }

    fun placeEmptyBox(boxTareCenti: Int = BOX_TARE_C) {
        setLoadCenti(boxTareCenti)
    }

    fun removeLoad() {
        setLoadCenti(0)
    }

    /** 皮重变了，真秤会立刻按新皮重回调一次读数。 */
    private fun reemit() {
        if (_link.value == LinkStatus.CONNECTED) emitReading(lastStable)
    }

    private fun emitReading(stable: Boolean) {
        lastStable = stable
        if (_link.value != LinkStatus.CONNECTED) {
            _readings.value = null
            return
        }
        // 正常：已扣皮（空秤为负）；读数未扣皮异常：台面总重。负零点时整体少一截
        val shown = targetCenti - if (negativeZero) NEGATIVE_ZERO_C else 0
        val raw = if (anomalyReadingNotNet) shown else shown - digitalTareCenti
        val s = if (anomalyStableBroken) false else stable
        _readings.value = DeviceScaleReading(Jin(raw), s, tared = digitalTareCenti > 0)
    }

    companion object {
        const val MINE_ID = "A3F1"
        const val CONNECT_MS = 1000L
        const val UNSTABLE_MS = 900L
        /** 单测用的每箱皮重（0.01 斤）。单测的数沿用改单位前的算例，按斤读，只验逻辑。 */
        const val BOX_TARE_C = 200

        /** 负零点时零点偏下多少（0.01 斤）：空秤读 −0.6 斤。 */
        const val NEGATIVE_ZERO_C = 60

        /** 单测用的 10 箱净重（0.01 斤），沿用原型 CASE_NETS_C 的数。 */
        val CASE_NETS_C = intArrayOf(4650, 4580, 4600, 4600, 4600, 4560, 4560, 4560, 4560, 4780)

        /** 模拟台与演示版的包装箱皮重：2号包装箱 4 斤（同演示数据）。 */
        const val DEMO_BOX_TARE_C = 400

        /** 模拟台与演示版的李四 10 箱净重（0.01 斤），与 fixtures/pricing.json 的李四算例一致（合计 921 斤）。 */
        val LISI_NETS_C = intArrayOf(9300, 9160, 9200, 9200, 9200, 9120, 9120, 9120, 9120, 9560)
    }
}
