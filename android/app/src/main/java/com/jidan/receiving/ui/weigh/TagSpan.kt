package com.jidan.receiving.ui.weigh

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.style.ReplacementSpan
import kotlin.math.ceil

/**
 * 顶栏的只读小标签（商品、规格）：一块浅暖灰圆角底，字炭黑 500。整枚不断开，放不下时整枚换到下一行。
 */
class TagSpan(
    private val fill: Int,
    private val ink: Int,
    private val padH: Float,
    private val padV: Float,
    private val radius: Float,
    private val gapEnd: Float,
) : ReplacementSpan() {

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return ceil(paint.measureText(text, start, end) + padH * 2 + gapEnd).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val color = paint.color
        val bold = paint.isFakeBoldText
        val fm = paint.fontMetrics
        val w = paint.measureText(text, start, end)
        paint.color = fill
        canvas.drawRoundRect(RectF(x, y + fm.ascent - padV, x + w + padH * 2, y + fm.descent + padV), radius, radius, paint)
        paint.color = ink
        canvas.drawText(text, start, end, x + padH, y.toFloat(), paint)
        paint.color = color
        paint.isFakeBoldText = bold
    }
}
