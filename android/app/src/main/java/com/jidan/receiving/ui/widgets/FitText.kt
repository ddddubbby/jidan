package com.jidan.receiving.ui.widgets

import android.content.Context
import android.text.Layout
import android.text.TextPaint
import android.util.AttributeSet
import android.util.TypedValue
import com.google.android.material.textview.MaterialTextView
import com.jidan.receiving.R

/**
 * 一行放不下就往下缩字号，不省略、不换行：从样式里的字号起，最小 `fitMinTextSize`。单位用相对字号时跟着一起缩。
 */
class FitText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : MaterialTextView(context, attrs, defStyleAttr) {
    private val maxSize = textSize
    private val minSize: Float

    /**
     * 这个位置常见的最宽内容（称重读数“888.88 斤”，排版与真文字相同）：字号按它和眼下的文字里更宽的那个定，
     * 读数从 0.00 跳到 276.40 时字号不跟着变，比它还宽的才再缩。
     */
    var sample: CharSequence? = null
        set(value) {
            field = value
            requestLayout()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.FitText, defStyleAttr, 0)
        minSize = a.getDimension(R.styleable.FitText_fitMinTextSize, maxSize)
        a.recycle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val avail = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            val size = fitSize(avail.toFloat())
            if (size != textSize) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fitSize(avail: Float): Float {
        val probe = TextPaint(paint)
        val step = resources.displayMetrics.density / 2
        fun widest(size: Float): Float {
            probe.textSize = size
            return maxOf(Layout.getDesiredWidth(text, probe), sample?.let { Layout.getDesiredWidth(it, probe) } ?: 0f)
        }
        var size = maxSize
        while (size > minSize && widest(size) > avail) size = maxOf(minSize, size - step)
        return size
    }
}
