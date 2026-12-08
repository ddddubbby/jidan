package com.jidan.receiving.ui.widgets

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import kotlin.math.ceil

/**
 * 行尾的全角“？”“！”画在字框左半边，右边空着：靠右对齐时这一行的右缘比别的行缩进去一截（“几箱？”）。
 * 这里把最后一个字占的宽收到它笔画的右缘，字照常画，文字本身不变。
 */
fun inkEnd(text: CharSequence): CharSequence {
    if (text.isEmpty() || text.last() !in "？！") return text
    return SpannableString(text).apply { setSpan(InkWidthSpan(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
}

private class InkWidthSpan : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        fm?.let { paint.getFontMetricsInt(it) }
        val s = text?.toString() ?: return 0
        val ink = Rect().also { paint.getTextBounds(s, start, end, it) }
        return minOf(ink.right, ceil(paint.measureText(s, start, end)).toInt())
    }

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        if (text != null) canvas.drawText(text, start, end, x, y.toFloat(), paint)
    }
}
