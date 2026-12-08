package com.jidan.receiving.ui.summary

import com.jidan.receiving.data.QuoteResult
import com.jidan.receiving.ui.widgets.TextGlue
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 数值展示：去多余小数（原型 `num`）。均重、基准价、单价（181 元/箱）、尾差系数都走这里，不加千分位。
 * 空值显示“—”。
 */
fun formatNum(n: Double?): String {
    if (n == null) return "—"
    val r = (n * 100).roundToLong() / 100.0
    return if (r == r.toLong().toDouble()) {
        r.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", r).trimEnd('0').trimEnd('.')
    }
}

/**
 * 金额（元，一单的合计）展示：数字同 [formatNum]，整数部分每三位加一个逗号（原型 `money`：1810 → 1,810）。
 * 小数、舍入不动，不到 1000 的金额与 [formatNum] 一样。汇总页、完成页的金额都只走这一处。
 */
fun formatMoney(n: Double?): String = groupThousands(formatNum(n))

/** 给“-1234567.5”这样的数字串整数部分加千分位；不是数字（如“—”）原样返回。 */
fun groupThousands(plain: String): String {
    val neg = plain.startsWith("-")
    val body = if (neg) plain.substring(1) else plain
    val dot = body.indexOf('.')
    val int = if (dot < 0) body else body.substring(0, dot)
    val frac = if (dot < 0) "" else body.substring(dot)
    if (int.isEmpty() || !int.all { it in '0'..'9' }) return plain
    val grouped = buildString(int.length + int.length / 3) {
        int.forEachIndexed { i, c ->
            if (i > 0 && (int.length - i) % 3 == 0) append(',')
            append(c)
        }
    }
    return (if (neg) "-" else "") + grouped + frac
}

fun roundModeLabel(mode: String?): String = when (mode?.uppercase(Locale.ROOT)) {
    "HALF" -> "四舍五入"
    "FLOOR" -> "抹零"
    "CEIL" -> "进位"
    else -> "四舍五入"
}

/**
 * 均重行公式（原型 `formulaLine` + `priceLine`）分两段：取整一句、算式。汇总页用 [com.jidan.receiving.ui.widgets.DotLine]
 * 连成一行（v7 APP-08“一行算式”），放不下时在两段之间换行、不画点。
 * 段内只在“=”前可以折行（取整一句另可在“四舍五入为”前）：算式自己也放不下时“= 181 元/箱”整体到下一行，
 * 不会有只剩一个运算符或只剩一个数的行。别处都用不换行空格、WORD JOINER 粘住（[TextGlue]），末行也不会只剩一个“箱”字。
 * 去掉这两种字符、两段用“ · ”连起来就是原型的文字（数字与单位之间按 UI-3 统一加一个空格）。没有单价时是空的。
 */
fun formulaParts(q: QuoteResult): List<String> {
    if (q.unitPrice == null || q.boxCount <= 0) return emptyList()
    val raw = q.rawAvgJin?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
    val avg = formatNum(q.avgJin)
    val round = roundModeLabel(q.roundMode)
    // 规则带每箱损耗时加在称得均重上再取整，与 Web 算式同一写法：均重 92.10 − 每箱损耗 1 = 91.10 四舍五入为 91 斤
    val loss = q.lossJin?.takeIf { abs(it) > 0.000_000_1 }?.let { l ->
        val adjusted = q.rawAvgJin?.let { String.format(Locale.US, "%.2f", it + l) } ?: "—"
        "${op(if (l > 0) "+" else "−")}${TextGlue.noBreak("每箱损耗")}$NB${formatNum(abs(l))}$EQ$adjusted"
    }.orEmpty()
    val rounded = "${TextGlue.noBreak("均重")}$NB$raw$loss ${TextGlue.noBreak("${round}为")}$NB${TextGlue.withUnit(avg, "斤")}"
    return listOf(rounded, priceLine(q))
}

private const val NB = TextGlue.NBSP

/** 算式里的“+ − ×”：两侧都是不换行空格，运算符和两边的项不分开。 */
private fun op(sym: String) = "$NB$sym$NB"

/** “=”：前面是普通空格（段内唯一能折行的地方），后面不断开。 */
private const val EQ = " =$NB"

/**
 * M0 一项，与 Web 的 `m0Text` 同一写法：跟随基准价是“基准 180”，规则今日单独改过是“规则行情 170”。
 * 系数显示到四位小数、去尾零（0.1005 元），单价、均重仍按 [formatNum]。
 */
fun priceLine(q: QuoteResult): String {
    val price = formatNum(q.basePrice)
    val base = TextGlue.noBreak(if (q.basePriceSource == "RULE") "规则行情" else "基准") + NB + price
    val unit = TextGlue.withUnit(formatNum(q.unitPrice), "元/箱")
    val avg = TextGlue.withUnit(formatNum(q.avgJin), "斤")
    val diff = q.priceDiff ?: 0.0
    if (abs(diff) < 0.000_000_1) {
        return "$base${TextGlue.WJ}${TextGlue.noBreak("，均重正好")}$NB$avg$EQ$unit"
    }
    val coefText = q.coefficient?.let {
        BigDecimal.valueOf(it).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    } ?: "—"
    val coef = TextGlue.withUnit(coefText, "元")
    val tail = TextGlue.withUnit(formatNum(abs(q.tailJin ?: 0.0)), "斤")
    val sign = if (diff > 0) op("+") + "多" else op("−") + "少"
    return "$base$sign$NB$tail${op("×")}$coef$EQ$unit"
}
