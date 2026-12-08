package com.jidan.receiving.ui.weigh

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import kotlin.math.ceil

/**
 * 七段液晶数字（lab/weigh-instrument.html 的 SEG 与 SHAPES）：每位七个斜切多边形，整体前倾 6°。
 * 整数位不足 [intSlots] 时前面补空位，空位和没点亮的笔画按 [ghost] 的不透明度淡淡留着，像真液晶的“8”底。
 * 只管画：字还是原来的“92.00”，读屏、复制都照常。颜色取这一段的字色。
 */
class LcdDigits(private val intSlots: Int = 0, private val ghost: Float = 0f) : ReplacementSpan() {

    private fun scale(paint: Paint) = paint.textSize * DIGIT_HEIGHT / H

    private fun slots(text: CharSequence): Pair<String, String> {
        val s = text.toString()
        val dot = s.indexOf('.')
        val ints = if (dot < 0) s else s.substring(0, dot)
        val decs = if (dot < 0) "" else s.substring(dot + 1)
        return ints.padStart(intSlots) to decs
    }

    private fun widthUnits(ints: Int, decs: Int): Float {
        val n = ints + decs
        if (n == 0) return 0f
        return PAD + n * W + (n - 1) * GAP + (if (decs > 0) DOT else 0f) + PAD_END
    }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val (ints, decs) = slots(text.subSequence(start, end))
        val k = scale(paint)
        if (fm != null) {
            // 行高只按数字本身算（上面留一线），不按整套字体的上下留白：读数紧贴标签行，窗不被撑高
            fm.ascent = -ceil(H * k * 1.08f).toInt()
            fm.top = fm.ascent
            fm.descent = ceil(H * k * 0.04f).toInt()
            fm.bottom = fm.descent
            fm.leading = 0
        }
        return ceil(widthUnits(ints.length, decs.length) * k).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val (ints, decs) = slots(text.subSequence(start, end))
        val k = scale(paint)
        val alpha = paint.alpha
        val ghostAlpha = (alpha * ghost).toInt()
        val style = paint.style
        paint.style = Paint.Style.FILL
        canvas.save()
        canvas.translate(x + PAD * k, y - H * k)
        canvas.scale(k, k)
        canvas.skew(SKEW, 0f)
        val chars = ints + decs
        chars.forEachIndexed { i, ch ->
            val lit = MASKS[ch] ?: 0
            canvas.save()
            canvas.translate(i * (W + GAP) + (if (i >= ints.length) DOT else 0f), 0f)
            SEGMENTS.forEachIndexed { s, path ->
                val on = lit and (1 shl s) != 0
                if (on || ghostAlpha > 0) {
                    paint.alpha = if (on) alpha else ghostAlpha
                    canvas.drawPath(path, paint)
                }
            }
            canvas.restore()
        }
        if (decs.isNotEmpty()) {
            paint.alpha = alpha
            val cx = ints.length * (W + GAP) + (DOT - GAP) / 2
            canvas.drawRoundRect(RectF(cx - T / 2, H - T, cx + T / 2, H), 2f, 2f, paint)
        }
        canvas.restore()
        paint.alpha = alpha
        paint.style = style
    }

    companion object {
        /** 数字高占字号的比例：56 号字的数字约 40dp 高，与概念图里主窗的读数同高。 */
        const val DIGIT_HEIGHT = 0.72f
        private const val W = 56f
        private const val H = 100f
        private const val T = 13f
        private const val G = 1.8f
        private const val GAP = 15f
        private const val DOT = 18f
        private const val PAD = 11f
        private const val PAD_END = 3f
        private const val SKEW = -0.105f // tan 6°

        // 笔画顺序 a b c d e f g
        private val SEGMENTS: List<Path> = run {
            val h = T / 2
            val m = H / 2
            fun poly(vararg p: Float) = Path().apply {
                moveTo(p[0], p[1])
                for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
                close()
            }
            fun hz(y: Float) = poly(h + G, y, T + G, y - h, W - T - G, y - h, W - h - G, y, W - T - G, y + h, T + G, y + h)
            fun vt(x: Float, y0: Float, y1: Float) =
                poly(x, y0 + G, x + h, y0 + h + G, x + h, y1 - h - G, x, y1 - G, x - h, y1 - h - G, x - h, y0 + h + G)
            listOf(hz(h), vt(W - h, h, m), vt(W - h, m, H - h), hz(H - h), vt(h, m, H - h), vt(h, h, m), hz(m))
        }

        private fun mask(segs: String) = segs.fold(0) { acc, c -> acc or (1 shl ("abcdefg".indexOf(c))) }

        private val MASKS: Map<Char, Int> = mapOf(
            '0' to mask("abcdef"), '1' to mask("bc"), '2' to mask("abged"), '3' to mask("abgcd"),
            '4' to mask("fgbc"), '5' to mask("afgcd"), '6' to mask("afgedc"), '7' to mask("abc"),
            '8' to mask("abcdefg"), '9' to mask("abcdfg"), '-' to mask("g"), '−' to mask("g"), '—' to mask("g"),
        )

        /** 把 [text] 开头的 [length] 个字（一串数字，可带“-”和小数点）画成七段。 */
        fun apply(text: CharSequence, length: Int, intSlots: Int = 0, ghost: Float = 0f): CharSequence {
            if (length <= 0) return text
            return SpannableString(text).apply {
                setSpan(LcdDigits(intSlots, ghost), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        /** 开头那串能画成七段的字有多长（遇到别的字就停）。 */
        fun leading(text: CharSequence): Int =
            text.indexOfFirst { !(it.isDigit() || it == '.' || it == '-' || it == '−' || it == '—') }.let { if (it < 0) text.length else it }
    }
}
