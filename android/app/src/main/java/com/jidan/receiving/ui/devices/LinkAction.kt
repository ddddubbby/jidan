package com.jidan.receiving.ui.devices

import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.platform.BluetoothGate

/** 原型 linkAction：任何时候每台设备只给一个主操作。 */
enum class LinkActionKind {
    OPEN_BLUETOOTH,
    GRANT_PERMISSION,
    CONNECTING,
    /** 记住了一台、此刻没连着：直接连那台，不用重新搜索（FB-6）。 */
    CONNECT_LAST,
    SEARCH,
    RESEARCH,
    NONE,
}

/**
 * [searchedEmpty]：刚搜过一次、附近没有这类设备。这时即使没配对过，下一步也是“重新搜索”，
 * 不再是“搜索秤”（原型 scanList 空结果分支）。
 *
 * [stalled]：“连接中”已经太久（`LinkKeeper.CONNECT_STALL_MS`）。按钮不再灰着，可以点了重连（FB-6）。
 */
fun linkAction(
    bluetoothOn: Boolean,
    permitted: Boolean,
    status: LinkStatus,
    pairedId: String?,
    searchedEmpty: Boolean = false,
    stalled: Boolean = false,
): LinkActionKind = when {
    !bluetoothOn -> LinkActionKind.OPEN_BLUETOOTH
    !permitted -> LinkActionKind.GRANT_PERMISSION
    status == LinkStatus.CONNECTED -> LinkActionKind.NONE
    status == LinkStatus.CONNECTING && !stalled -> LinkActionKind.CONNECTING
    searchedEmpty -> LinkActionKind.RESEARCH
    pairedId.isNullOrBlank() -> LinkActionKind.SEARCH
    else -> LinkActionKind.CONNECT_LAST
}

fun linkAction(
    gate: BluetoothGate,
    status: LinkStatus,
    pairedId: String?,
    searchedEmpty: Boolean = false,
    stalled: Boolean = false,
): LinkActionKind =
    linkAction(gate.isBluetoothOn(), gate.hasPermission(), status, pairedId, searchedEmpty, stalled)

fun LinkActionKind.label(isScale: Boolean): String = when (this) {
    LinkActionKind.OPEN_BLUETOOTH -> "打开蓝牙"
    LinkActionKind.GRANT_PERMISSION -> "允许使用蓝牙"
    LinkActionKind.CONNECTING -> "连接中"
    LinkActionKind.CONNECT_LAST -> if (isScale) "连接上次的秤" else "连接上次的打印机"
    LinkActionKind.SEARCH -> if (isScale) "搜索秤" else "搜索打印机"
    LinkActionKind.RESEARCH -> "重新搜索"
    LinkActionKind.NONE -> ""
}

/**
 * 设备弹层里那台设备右边的唯一操作：缺什么写什么；已连上、没有缺的时就是“换一台”（原型 devSection），点了去搜索。
 */
fun LinkActionKind.rowLabel(isScale: Boolean): String =
    if (this == LinkActionKind.NONE) "换一台" else label(isScale)
