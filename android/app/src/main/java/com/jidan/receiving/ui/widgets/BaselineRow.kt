package com.jidan.receiving.ui.widgets

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout

/**
 * 横排、各项按第一行的基线对齐（靠上）。LinearLayout 高度自适应时只取最高的那一项，
 * 没算对齐后往下错开的那一截：多行文字跟着按钮的基线往下挪，最后一行就被裁掉。这里把它补上。
 * 称重框的皮重行用它：“皮重”、皮重说明的第一行、“称空箱”在同一条基线上，说明折成两行也完整。
 */
class BaselineRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val kids = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }
        val ascent = kids.maxOfOrNull { it.baseline } ?: return
        val content = kids.maxOf { v ->
            val lp = v.layoutParams as LayoutParams
            val drop = if (v.baseline >= 0) ascent - v.baseline else 0
            lp.topMargin + drop + v.measuredHeight + lp.bottomMargin
        }
        val need = content + paddingTop + paddingBottom
        if (need > measuredHeight) setMeasuredDimension(measuredWidthAndState, resolveSize(need, heightMeasureSpec))
    }
}
