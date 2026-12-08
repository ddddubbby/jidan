package com.jidan.receiving.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.jidan.receiving.R
import kotlin.math.roundToInt

/**
 * 独占一个位置的“数字 + 单位”：单位缩小、变灰（ink-2；炭黑底上由调用方换成白）、500 字重，与数字之间一条细缝，不用普通空格。
 * 与 Web 同一套数字排版（开发规格附录 E，F4-3）。
 *
 * - 大数字（称重、金额）单位取 [UNIT_SCALE_BIG]（约 0.62 倍），行内数值取 [UNIT_SCALE_ROW]（约 0.85 倍）。
 * - 只管排版，不动数字：位数、舍入由调用方原样给来；均重取整、箱净重保留小数、金额的写法都不在这里改。
 * - 数字所在的 TextView 用 `Text.Num.*` 样式（Inter，等宽数字，只含数字和少数符号）；单位、汉字、字母用系统字体。
 * - 细缝用发丝空格（大数字）或细空格（行内）两侧各夹一个 WORD JOINER，所以数字和单位不会被换行拆开。
 * - 负数的减号显示成 U+2212“−”（与加号同宽，Inter 里有），数字本身不变。
 */
object NumText {
    const val UNIT_SCALE_BIG = 0.62f
    const val UNIT_SCALE_ROW = 0.85f
    const val UNIT_SCALE_STAT = 0.7f

    /** 单位在 Web 里是系统字体 500 字重（Inter 只管数字），这里同样用系统的 medium。 */
    private val UNIT_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /**
     * 文字里要加粗的一段（名称、关键数值）用的 600：与样式里的 `sans-serif-medium` + `textFontWeight 600` 同一个字重，
     * API 28 以下落到 500；不用 700（字阶只有 400 / 500 / 600 三档）。
     */
    val SEMIBOLD: Typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(Typeface.SANS_SERIF, 600, false)
    } else {
        Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private const val HAIR = '\u200A'   // 约 0.09em：大数字旁
    private const val THIN = '\u2009'   // 约 0.17em：行内

    /** 称重、金额那种大数字，如 `NumText.big(ctx, "46.5", "斤")`。 */
    fun big(context: Context, number: CharSequence, unit: CharSequence): CharSequence =
        format(context, number, unit, RelativeSizeSpan(UNIT_SCALE_BIG), HAIR)

    /**
     * 称重框左栏 56 号的读数：单位不跟着数字走 0.62 倍，固定取字阶的中档 16sp（随系统字号缩放；读数放不下往下缩时它不缩），
     * 灰色、500 字重、细缝、不拆行照旧。
     */
    fun weight(context: Context, number: CharSequence, unit: CharSequence, @ColorRes unitColor: Int = R.color.ink_2): CharSequence =
        format(
            context, number, unit,
            AbsoluteSizeSpan(context.resources.getDimensionPixelSize(R.dimen.text_16)), HAIR, unitColor,
        )

    /** 称重框右栏的统计数（20 号）：单位约 14 号（0.7 倍），数缩小时一起缩，但不小于 12 号。 */
    fun stat(context: Context, number: CharSequence, unit: CharSequence): CharSequence =
        format(context, number, unit, AtLeastSizeSpan(UNIT_SCALE_STAT, context.resources.getDimension(R.dimen.type_label)), THIN)

    /** 相对字号，但不小于 [minPx]：随数字一起缩的单位、小字缩到 12 号就停。 */
    class AtLeastSizeSpan(proportion: Float, private val minPx: Float) : RelativeSizeSpan(proportion) {
        override fun updateDrawState(ds: TextPaint) { ds.textSize = maxOf(ds.textSize * sizeChange, minPx) }
        override fun updateMeasureState(ds: TextPaint) { ds.textSize = maxOf(ds.textSize * sizeChange, minPx) }
    }

    /** 行内数值，如 `NumText.row(ctx, "46", "斤")`。 */
    fun row(context: Context, number: CharSequence, unit: CharSequence, @ColorRes unitColor: Int = R.color.ink_2): CharSequence =
        format(context, number, unit, RelativeSizeSpan(UNIT_SCALE_ROW), THIN, unitColor)

    private fun format(
        context: Context,
        number: CharSequence,
        unit: CharSequence,
        sizeSpan: Any,
        gap: Char,
        @ColorRes unitColor: Int = R.color.ink_2,
    ): CharSequence {
        val shown = minus(number)
        if (unit.isEmpty()) return shown
        val out = SpannableStringBuilder(shown)
        val start = out.length
        // 细缝本身也在“单位”这段里，缝宽随单位字号走
        out.append(TextGlue.WJ).append(gap).append(TextGlue.WJ).append(TextGlue.noBreak(unit.toString()))
        val end = out.length
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        out.setSpan(sizeSpan, start, end, flags)
        out.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, unitColor)), start, end, flags)
        out.setSpan(TypefaceSpanCompat(UNIT_TYPEFACE), start, end, flags)
        return out
    }

    /** 空值占位“—”：Inter 的长横、次级灰，不像汉字“一”（见 [DashSpan]）。 */
    fun dash(context: Context): CharSequence = dashes(context, PLACEHOLDER.toString())

    /** 文字里夹着的每个空值“—”（汇总页算式、完成页一行里的空值）都换成 Inter 的长横、次级灰。 */
    fun dashes(context: Context, text: CharSequence): CharSequence {
        if (text.indexOf(PLACEHOLDER) < 0) return text
        val inter = ResourcesCompat.getFont(context, R.font.inter_medium) ?: return text
        val color = ContextCompat.getColor(context, R.color.ink_2)
        val out = SpannableStringBuilder(text)
        out.forEachIndexed { i, c ->
            if (c == PLACEHOLDER) out.setSpan(DashSpan(inter, color), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private const val PLACEHOLDER = '\u2014'

    /**
     * 画 Inter 的 em dash：Inter 4.0 里它宽 1em、两侧不留白，和连字符同高同粗。
     * 随包的 Inter 只裁了数字和几个符号（android/app/third-party/inter/README.md），没有“—”，交给系统就落到中文字体，看着像“一”；
     * 这里取 Inter 连字符的上下沿画这一横。文字本身仍是“—”，复制、读屏不变。
     */
    private class DashSpan(private val inter: Typeface, @ColorInt private val dashColor: Int) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let { paint.getFontMetricsInt(it) }
            return (paint.textSize * (end - start)).roundToInt()
        }

        override fun draw(
            canvas: Canvas, text: CharSequence?, start: Int, end: Int,
            x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
        ) {
            val p = Paint(paint).apply {
                typeface = inter
                color = dashColor
                style = Paint.Style.FILL
            }
            val bar = Rect()
            p.getTextBounds("-", 0, 1, bar)
            canvas.drawRect(x, (y + bar.top).toFloat(), x + p.textSize * (end - start), (y + bar.bottom).toFloat(), p)
        }
    }

    /**
     * “批次 SG20261208-8”：批次号读作一串，不用等宽数字。Inter 的 tnum 连“-”也排成数字宽，看着像“SG20261208 - 8”。
     * 只关批次号这一段，同一行里别的数字照旧等宽；批次号中间不断开。
     */
    fun batch(context: Context, batchNo: String): CharSequence {
        val code = SpannableString(TextGlue.noBreak(batchNo))
        code.setSpan(DigitWidth(TNUM_OFF), 0, code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return TextUtils.expandTemplate(context.getText(R.string.batch_no), code)
    }

    /**
     * 不在 `Text.Num.*` 里的一串数字（建单页的手机号“136 0351 1234”）也用等宽数字：Inter 默认的“1”窄，三段间距看着不匀。
     */
    fun tabular(text: CharSequence): CharSequence =
        SpannableString(text).apply { setSpan(DigitWidth(TNUM_ON), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /** 只管这一段数字等不等宽（`fontFeatureSettings`），字体、字号不动。 */
    private class DigitWidth(private val features: String) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) { paint.fontFeatureSettings = features }
        override fun updateMeasureState(paint: TextPaint) { paint.fontFeatureSettings = features }
    }

    private const val TNUM_ON = "\"tnum\" 1"
    private const val TNUM_OFF = "\"tnum\" 0"

    /** 负数开头的 ASCII 减号换成 U+2212“−”：“-4.00” 显示为 “−4.00”；占位的“--.--”不动。 */
    fun minus(number: CharSequence): CharSequence =
        if (number.length > 1 && number[0] == '-' && number[1].isDigit()) "\u2212" + number.subSequence(1, number.length) else number

    /** `TypefaceSpan(Typeface)` 要 API 28，这里最低 26。 */
    internal class TypefaceSpanCompat(private val typeface: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) { paint.typeface = typeface }
        override fun updateMeasureState(paint: TextPaint) { paint.typeface = typeface }
    }
}
