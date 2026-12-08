package com.jidan.receiving.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import com.jidan.receiving.R
import kotlin.math.roundToInt

/**
 * “无基准价”这类琥珀字前的 6dp 琥珀圆点，与 Web `.warnmark .ambdot` 同色（amber）同意义：今日基准价没录，要处理但不阻断。
 * 点落在第一行汉字的竖直中线上，与字之间隔 6dp，中间夹 WORD JOINER，不会单独留在行尾。
 */
object WarnMark {
    private const val DOT_DP = 6f
    private const val GAP_DP = 6f

    fun of(context: Context, text: CharSequence): CharSequence {
        val density = context.resources.displayMetrics.density
        val out = SpannableStringBuilder("￼").append(TextGlue.WJ).append(text)
        out.setSpan(
            DotSpan(ContextCompat.getColor(context, R.color.amber), DOT_DP * density, GAP_DP * density),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return out
    }

    private class DotSpan(@ColorInt private val dotColor: Int, private val size: Float, private val gap: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let { paint.getFontMetricsInt(it) }
            return (size + gap).roundToInt()
        }

        override fun draw(
            canvas: Canvas, text: CharSequence?, start: Int, end: Int,
            x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
        ) {
            val han = Rect()
            paint.getTextBounds("中", 0, 1, han)
            val p = Paint(paint).apply {
                color = dotColor
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            canvas.drawCircle(x + size / 2, y + han.exactCenterY(), size / 2, p)
        }
    }
}
