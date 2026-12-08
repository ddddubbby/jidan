package com.jidan.receiving.ui.widgets

import android.content.Context
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.util.AttributeSet
import com.google.android.material.textview.MaterialTextView

/**
 * 用“ · ”连起来的一行（规格 · 批次、批次 · 仓库、10 箱 · 460.5 斤、均重 46 斤 · 181 元/箱……）。
 * 一行放得下就连成一行；放不下就在放不下的那个“ · ”处换行，这个点不画，不会挂在行尾、也不会落到行首。
 * 每一段内部不断开；段本身比整行还宽时，才按段里允许的地方折行。
 *
 * 文字用 [setParts] 给，不用 setText：放不放得下要看宽度。onMeasure 里记下这一次能用的宽，按它分行；
 * 之后再给文字时直接按记下的宽分好（宽度不变、行高也不变时 TextView 不会再量一次，不能等 onMeasure）。
 */
class DotLine @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : MaterialTextView(context, attrs, defStyleAttr) {
    private var parts: List<CharSequence> = emptyList()

    /** `joins[i]` 接在 `parts[i]` 前面（`joins[0]` 不用）：默认是“ · ”，[setJoined] 可以换成别的，比如不画点的空格。 */
    private var joins: List<CharSequence> = emptyList()

    /** 上一次量出来能放文字的宽；还没量过是 [UNMEASURED]，先连成一行。 */
    private var avail = UNMEASURED

    /** 空的段不算；只有一段时就是那一段。 */
    fun setParts(vararg parts: CharSequence?) = setJoined(parts.map { SEP to it })

    /**
     * 每段自己给接在它前面的那一截（`join to part`）：一行里照写，换行落在这里时同样不写。
     * 皮重行“2号包装箱 2 斤”与“× 3 = 6 斤”之间是 [SPACE]，与“已下发”之间是 [SEP]。
     */
    fun setJoined(parts: List<Pair<CharSequence, CharSequence?>>) {
        val kept = parts.filter { !it.second.isNullOrEmpty() }
        this.parts = kept.map { it.second!! }
        joins = kept.map { it.first }
        text = shown()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val now = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        }
        if (now != avail) {
            avail = now
            val shown = shown()
            if (!TextUtils.equals(shown, text)) text = shown
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun shown(): CharSequence {
        if (parts.size < 2 || avail == UNMEASURED) return build(listOf(parts.indices))
        return build(dotRows(parts.size, avail) { row -> Layout.getDesiredWidth(build(listOf(row)), paint) })
    }

    private fun build(rows: List<IntRange>): CharSequence = SpannableStringBuilder().apply {
        rows.forEachIndexed { r, row ->
            if (r > 0) append('\n')
            for (i in row) {
                if (i > row.first) append(joins[i])
                append(parts[i])
            }
        }
    }

    companion object {
        private const val UNMEASURED = -1

        /** 同一行里两段之间：“·”前是不换行空格，它跟着前一段。 */
        const val SEP = "${TextGlue.NBSP}· "

        /** 不画点、只隔一个空格（不换行空格：换不换行由分段定）。 */
        const val SPACE = "${TextGlue.NBSP}"
    }
}

/**
 * 把 [count] 段分成若干行（纯函数）：从头往后放，下一段连上去超出 [avail] 就从它另起一行。
 * [width] 量的是一行里这几段连好后的宽。留 1 像素的余量：量出来的宽与排版时的宽差一点点，也不会被挤成两行。
 * 只有一段的行可以比 [avail] 宽（段本身就放不下），交给排版在段内折行。
 */
internal fun dotRows(count: Int, avail: Int, width: (IntRange) -> Float): List<IntRange> {
    if (count <= 0) return emptyList()
    val rows = mutableListOf<IntRange>()
    var start = 0
    for (i in 1 until count) {
        if (width(start..i) > avail - 1) {
            rows += start until i
            start = i
        }
    }
    rows += start until count
    return rows
}
