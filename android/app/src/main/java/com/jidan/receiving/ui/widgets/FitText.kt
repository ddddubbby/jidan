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
 * `fitKeepHeight` 为 true 时高度按样式字号的一行留足（minHeight），缩字、换成“—”都不改高；文字贴哪边由样式的 gravity 定。
 */
class FitText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : MaterialTextView(context, attrs, defStyleAttr) {
    private val maxSize = textSize
    private val minSize: Float

    /**
     * 字号要一起放得下的别的文字：字号按它们和眼下的文字里最宽的那个定。称重读数给常见最宽的“888.88 斤”，
     * 读数从 0.00 跳到 276.40 时字号不跟着变，比它还宽的才再缩。
     */
    var samples: List<CharSequence> = emptyList()
        set(value) {
            field = value
            requestLayout()
        }

    /**
     * 一起定字号的几格（同宽，含自己）：各自放得下的字号里取最小的，几格同一个字号。右栏的已称、累计、均重。
     * 一格的字变了，几格都重新量。（构造时 TextView 就会给字，那时还没有组，所以可空。）
     */
    var group: List<FitText>? = null

    /**
     * 缩到 [squeezeBelow] 还放不下时改用的写法，给了文字之后再给。右栏均重：两位小数平时不小于 12 号，
     * 数字要缩到 14 号以下才放得下时（窄屏大字号）换成两位小数跟着数字一起缩的写法。
     */
    var squeezed: CharSequence? = null

    /** 缩到这个字号还放不下就换成 [squeezed]；默认是最小字号。 */
    var squeezeBelow: Float = 0f

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.FitText, defStyleAttr, 0)
        minSize = a.getDimension(R.styleable.FitText_fitMinTextSize, maxSize)
        if (a.getBoolean(R.styleable.FitText_fitKeepHeight, false)) {
            val fm = paint.fontMetricsInt
            minHeight = fm.bottom - fm.top + paddingTop + paddingBottom
        }
        a.recycle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val avail = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            val size = (group ?: listOf(this)).minOf { it.ownSize(avail.toFloat()) }
            if (size != textSize) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        group?.forEach { if (it !== this) it.requestLayout() }
    }

    /** 自己的文字放得下的字号；缩到 [squeezeBelow] 也放不下、又有 [squeezed] 时换成它再量。 */
    private fun ownSize(avail: Float): Float {
        val alt = squeezed
        if (alt != null && widest(maxOf(squeezeBelow, minSize)) > avail) {
            squeezed = null
            text = alt
        }
        var size = maxSize
        val step = resources.displayMetrics.density / 2
        while (size > minSize && widest(size) > avail) size = maxOf(minSize, size - step)
        return size
    }

    private fun widest(size: Float): Float {
        val probe = TextPaint(paint).also { it.textSize = size }
        return (samples + text).maxOf { Layout.getDesiredWidth(it, probe) }
    }
}
