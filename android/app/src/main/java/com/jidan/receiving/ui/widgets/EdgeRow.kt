package com.jidan.receiving.ui.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/**
 * 两个子控件的一行：放得下时第一个靠左、第二个靠右，中间至少隔 [gap]；放不下时第二个另起一行，两行都靠左。
 * 称重框左栏上沿的“净重（3 箱）”和阶段词用它：窄屏大字号时阶段词落到第二行，标签不会被挤成好几行。
 */
class EdgeRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {
    private val gap = (8 * resources.displayMetrics.density).toInt()
    private var stacked = false

    private fun shown(): List<View> = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val kids = shown()
        val each = MeasureSpec.makeMeasureSpec(avail.coerceAtLeast(0), MeasureSpec.AT_MOST)
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        kids.forEach { it.measure(each, unbounded) }
        stacked = kids.size == 2 && kids[0].measuredWidth + gap + kids[1].measuredWidth > avail
        val content = when {
            kids.isEmpty() -> 0
            stacked -> kids.sumOf { it.measuredHeight }
            else -> kids.maxOf { it.measuredHeight }
        }
        setMeasuredDimension(
            resolveSize(avail + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(content + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val kids = shown()
        val right = r - l - paddingRight
        var top = paddingTop
        kids.forEachIndexed { i, v ->
            val left = if (i == 0 || stacked) paddingLeft else right - v.measuredWidth
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            if (stacked) top += v.measuredHeight
        }
    }
}
