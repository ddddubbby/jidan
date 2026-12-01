package com.jidan.receiving.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 记住上次设备；登录后自动连；记住的设备没连着（断开了，或登录时就没连上）时，回到附近定时重连
 * （开发规格 9.3，原型 syncLinks/startLinks；FB-6）。秤与打印机各一条 [Link]，规则相同。
 */
class LinkKeeper(
    scale: Scale,
    printer: LabelPrinter,
    private val scope: CoroutineScope,
    isScaleReachable: () -> Boolean,
    isPrinterReachable: () -> Boolean,
    persistScaleId: (String?) -> Unit,
    persistPrinterId: (String?) -> Unit,
    /** 蓝牙已开且已授权才去连（APP-01）；默认总是可以，模拟版与单测不受影响。 */
    private val canConnect: () -> Boolean = { true },
) {
    private var gen = 0
    private var loopJob: Job? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    val scaleLink = Link(scale.linkStatus, scale.pairedId, scale::connect, isScaleReachable, persistScaleId)
    val printerLink = Link(printer.linkStatus, printer.pairedId, printer::connect, isPrinterReachable, persistPrinterId)
    private val links = listOf(scaleLink, printerLink)

    fun start() {
        stop()
        val g = ++gen
        _running.value = true
        loopJob = scope.launch {
            // 登录后立刻连；没连上的之后隔 RECONNECT_MS 再连
            var wait = 0L
            while (isActive && gen == g) {
                links.forEach { it.keep(g, wait) }
                wait = RECONNECT_MS
                delay(TICK_MS)
            }
        }
    }

    fun stop() {
        gen++
        loopJob?.cancel()
        loopJob = null
        links.forEach { it.cancel() }
        _running.value = false
    }

    fun onScaleConnected(id: String) = scaleLink.remember(id)

    fun onPrinterConnected(id: String) = printerLink.remember(id)

    inner class Link internal constructor(
        private val status: StateFlow<LinkStatus>,
        private val pairedId: StateFlow<String?>,
        private val connect: suspend (String) -> Unit,
        private val reachable: () -> Boolean,
        private val persist: (String?) -> Unit,
    ) {
        /** 正在进行的那一次连接（定时重连或点了“连接上次的…”），同一时刻只有一次。 */
        private var job: Job? = null

        private val _stalled = MutableStateFlow(false)

        /** “连接中”已超过 [CONNECT_STALL_MS]：连接按钮不再灰着，点了重连。 */
        val stalled: StateFlow<Boolean> = _stalled.asStateFlow()

        init {
            scope.launch {
                status.collectLatest { st ->
                    _stalled.value = false
                    if (st == LinkStatus.CONNECTING) {
                        delay(CONNECT_STALL_MS)
                        _stalled.value = true
                    }
                }
            }
        }

        /** “连接上次的秤 / 打印机”：立刻连记住的那台。正在进行的那次（包括卡在连接中的）作废重来，不等定时重连。 */
        fun connectNow() {
            val id = pairedId.value ?: return
            val previous = job
            job = scope.launch {
                previous?.cancelAndJoin()
                attempt(id)
            }
        }

        internal fun remember(id: String) = persist(id)

        internal fun cancel() {
            job?.cancel()
            job = null
        }

        /** 该连而没在连：等 [wait] 毫秒再看一眼，仍然该连就连。 */
        internal fun keep(g: Int, wait: Long) {
            if (job?.isActive == true || !wanted()) return
            job = scope.launch {
                delay(wait)
                if (gen != g || !wanted()) return@launch
                attempt(pairedId.value ?: return@launch)
            }
        }

        /** 记住了一台、没连着也没在连、蓝牙就绪、设备在附近。 */
        private fun wanted(): Boolean {
            val st = status.value
            return (st == LinkStatus.DISCONNECTED || st == LinkStatus.LOST) &&
                !pairedId.value.isNullOrBlank() && canConnect() && reachable()
        }

        private suspend fun attempt(id: String) {
            try {
                connect(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return // 没连上：状态流上已是未连接或丢失，下一轮再连
            }
            if (status.value == LinkStatus.CONNECTED) persist(id)
        }
    }

    companion object {
        const val RECONNECT_MS = 1500L

        /** 蓝石适配器连一次最长约 20 秒（等 SDK 初始化 5.5 秒 + 连接超时 15 秒）；连接中超过这么久就让磅秤员能点重连。 */
        const val CONNECT_STALL_MS = 10_000L

        private const val TICK_MS = 500L
    }
}
