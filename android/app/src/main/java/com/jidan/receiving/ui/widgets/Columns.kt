package com.jidan.receiving.ui.widgets

import android.text.Layout
import android.widget.TextView
import kotlin.math.ceil

/**
 * 表格式列表（最近几箱、收购流水）里一列的宽度：按这一列可能出现的最宽内容 [sample] 用这个 TextView 的字体量出来，
 * 随系统字号变；各行设成同一个宽度，列的左缘就不随这一行写了几位数而动。
 */
fun TextView.columnWidth(sample: CharSequence): Int =
    ceil(Layout.getDesiredWidth(sample, paint)).toInt() + compoundPaddingLeft + compoundPaddingRight
