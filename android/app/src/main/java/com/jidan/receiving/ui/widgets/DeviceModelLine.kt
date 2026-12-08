package com.jidan.receiving.ui.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 设备行里的“型号 ··尾号”（原型 devLine）：型号、尾号是两个单行 TextView（第一个子视图是型号，第二个是尾号），
 * 尾号紧跟在型号后面、永远完整。地方不够时只省略型号的末尾；连“一个字 + …”都放不下就不写型号；
 * 尾号本身也放不下时两段都不写。所以任何宽度下都不会出现“…··”或半截尾号。
 */
class DeviceModelLine @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    /** 型号与尾号之间的空隙，相当于原来那一个空格。 */
    private val gap = (4 * resources.displayMetrics.density).toInt()
    private var showModel = true
    private var showTail = true

    private val model get() = getChildAt(0) as TextView
    private val tail get() = getChildAt(1) as TextView

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        model.measure(natural, natural)
        tail.measure(natural, natural)
        val room = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        }
        val hasModel = model.text.isNotEmpty()
        val hasTail = tail.text.isNotEmpty()
        showTail = hasTail && tail.measuredWidth <= room
        val tailSpace = if (showTail) tail.measuredWidth else 0
        val modelRoom = room - tailSpace - if (showTail) gap else 0
        showModel = hasModel && modelRoom >= shortestModel()
        if (showModel && model.measuredWidth > modelRoom) {
            // 量到省略后的实际字宽为止，尾号紧贴在“…”后面，中间不留空白
            model.measure(MeasureSpec.makeMeasureSpec(ellipsizedWidth(modelRoom), MeasureSpec.EXACTLY), natural)
        }
        val modelSpace = if (showModel) model.measuredWidth + (if (showTail) gap else 0) else 0
        val height = max(if (showModel) model.measuredHeight else 0, if (showTail) tail.measuredHeight else 0)
        setMeasuredDimension(
            resolveSize(modelSpace + tailSpace + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(max(height + paddingTop + paddingBottom, suggestedMinimumHeight), heightMeasureSpec),
        )
    }

    /** 型号省略成“前几个字 + …”后实际占的宽：取放得下的最长前缀。 */
    private fun ellipsizedWidth(room: Int): Int {
        var n = model.text.length - 1
        while (n > 1 && clippedWidth(n) > room) n--
        return min(room, clippedWidth(n))
    }

    /** 型号至少要放得下第一个字加省略号，不然只剩一个“…”。 */
    private fun shortestModel(): Int = clippedWidth(1)

    /** 型号前 [n] 个字加“…”的宽，含内边距。 */
    private fun clippedWidth(n: Int): Int =
        ceil(model.paint.measureText(model.text.take(n).toString() + ELLIPSIS)).toInt() +
            model.compoundPaddingLeft + model.compoundPaddingRight

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var x = paddingLeft
        val h = b - t
        fun place(v: TextView, shown: Boolean) {
            if (!shown) {
                v.layout(0, 0, 0, 0)
                return
            }
            val top = (h - v.measuredHeight) / 2
            v.layout(x, top, x + v.measuredWidth, top + v.measuredHeight)
            x += v.measuredWidth + gap
        }
        place(model, showModel)
        place(tail, showTail)
    }
}

private const val ELLIPSIS = "\u2026"
