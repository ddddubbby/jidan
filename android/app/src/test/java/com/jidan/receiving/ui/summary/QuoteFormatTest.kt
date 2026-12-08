package com.jidan.receiving.ui.summary

import com.google.gson.Gson
import com.jidan.receiving.data.QuoteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteFormatTest {
    @Test
    fun numDropsTrailingZeros() {
        assertEquals("1810", formatNum(1810.0))
        assertEquals("181", formatNum(181.0))
        assertEquals("181.5", formatNum(181.5))
        assertEquals("1.25", formatNum(1.25))
        assertEquals("—", formatNum(null))
    }

    /** 基准价最大 999999999.99（后端整数 9 位、小数 2 位）：显示与库里一致，不在 21474836.47 封顶。 */
    @Test
    fun numShowsLargePricesAsStored() {
        assertEquals("21474836.48", formatNum(21474836.48))
        assertEquals("999999999.99", formatNum(999999999.99))
        assertEquals("999999999", formatNum(999999999.0))
    }

    @Test
    fun moneyGroupsThousandsOnly() {
        // 金额 1810 → 1,810（原型 money）；不到 1000 的与不加千分位时一样，小数、舍入不动
        assertEquals("1,810", formatMoney(1810.0))
        assertEquals("1,000", formatMoney(1000.0))
        assertEquals("999", formatMoney(999.0))
        assertEquals("181", formatMoney(181.0))
        assertEquals("181.5", formatMoney(181.5))
        assertEquals("1,234.5", formatMoney(1234.5))
        assertEquals("12,345.68", formatMoney(12345.678))
        assertEquals("1,234,567", formatMoney(1234567.0))
        assertEquals("-1,500", formatMoney(-1500.0))
        assertEquals("0", formatMoney(0.0))
        assertEquals("—", formatMoney(null))
    }

    @Test
    fun groupThousandsLeavesNonNumbersAlone() {
        assertEquals("—", groupThousands("—"))
        assertEquals("", groupThousands(""))
        assertEquals("1,000.25", groupThousands("1000.25"))
    }

    @Test
    fun acceptanceFormulaMatchesV7_6_4() {
        val q = QuoteResult(
            boxCount = 10,
            totalJin = 460.5,
            rawAvgJin = 46.05,
            avgJin = 46.0,
            standardNetJin = 45.0,
            basePrice = 180.0,
            ruleId = 1,
            ruleName = "粉蛋收购",
            coefficient = 1.0,
            tailJin = 1.0,
            priceDiff = 1.0,
            unitPrice = 181.0,
            amount = 1810.0,
            roundMode = "HALF",
        )
        assertEquals("1,810", formatMoney(q.amount))
        assertEquals("181", formatNum(q.unitPrice))
        assertEquals("46", formatNum(q.avgJin))
        val (rounded, price) = formulaParts(q)
        // 显示用的文字里夹着不换行空格和零宽连接符；去掉后是 v7 6.4 的写法（数字与单位之间按 UI-3 加一个空格），
        // 两段用原型的“ · ”连成一行
        assertEquals("均重 46.05 四舍五入为 46 斤 · 基准 180 + 多 1 斤 × 1 元 = 181 元/箱", plain(q))
        assertTrue("181\u00A0元/\u2060箱" in price)   // 单位不拆开
        // 算式放不下时只在“=”前折行：“= 181 元/箱”整体到下一行，不会只剩一个运算符或一个数
        assertEquals(listOf(price.indexOf(" =") + 1), breaks(price))
        // 取整一句只在“四舍五入为”前折行
        assertEquals(listOf(rounded.indexOf("四")), breaks(rounded))
    }

    @Test
    fun exactAverageBreaksOnlyBeforeEquals() {
        val q = QuoteResult(
            boxCount = 10, rawAvgJin = 45.0, avgJin = 45.0, basePrice = 180.0, coefficient = 1.0,
            tailJin = 0.0, priceDiff = 0.0, unitPrice = 180.0, roundMode = "HALF",
        )
        val price = formulaParts(q)[1]
        assertEquals("基准 180，均重正好 45 斤 = 180 元/箱", price.replace("\u2060", "").replace('\u00A0', ' '))
        assertEquals(listOf(price.indexOf(" =") + 1), breaks(price))
    }

    @Test
    fun noFormulaWithoutUnitPrice() {
        assertEquals(emptyList<String>(), formulaParts(QuoteResult(boxCount = 10, avgJin = 46.0)))
        assertEquals(emptyList<String>(), formulaParts(QuoteResult(boxCount = 0, unitPrice = 181.0)))
    }

    /**
     * 一段文字里排版可能折行的位置（宁多勿少地估）：普通空格之后；汉字、全角标点、“/”“-”“—”的前后，
     * 除非那里夹着不换行空格或 WORD JOINER；“/”和收尾的标点前面不折（UAX #14 LB13）。
     */
    private fun breaks(s: String): List<Int> = (1 until s.length).filter { i ->
        val a = s[i - 1]
        val b = s[i]
        when {
            a == ' ' -> true
            b == ' ' || a in GLUE || b in GLUE || b in NO_BREAK_BEFORE -> false
            else -> a.isWide() || b.isWide() || a in "/-—"
        }
    }

    private fun Char.isWide() =
        Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN || this in '\u3000'..'\u303F' || this in '\uFF00'..'\uFFEF'

    private companion object {
        const val GLUE = "\u00A0\u2060"
        const val NO_BREAK_BEFORE = "/，。、；：）)"
    }

    @Test
    fun formulaShowsLossPerBox() {
        val q = QuoteResult(
            boxCount = 10, totalJin = 921.0, rawAvgJin = 92.1, lossJin = -1.0, avgJin = 91.0, standardNetJin = 90.0,
            basePrice = 180.0, coefficient = 0.5, tailJin = 1.0, priceDiff = 0.5, unitPrice = 180.5, amount = 1805.0,
            roundMode = "HALF",
        )
        val (rounded, _) = formulaParts(q)
        assertTrue(plain(q), plain(q).contains("均重 92.10 − 每箱损耗 1 = 91.10 四舍五入为 91 斤"))
        // 带损耗的取整一句放不下时，只在“=”前或“四舍五入为”前折行，“−”不会落到行首
        assertEquals(listOf(rounded.indexOf(" =") + 1, rounded.indexOf("四")), breaks(rounded))
    }

    private fun plain(q: QuoteResult) =
        formulaParts(q).joinToString(" · ").replace("\u2060", "").replace('\u00A0', ' ')

    /** 后端 `POST /api/pricing/quote` 的 Result 形状（api/openapi.json）：M0 来自规则单独改过的行情价 */
    private val ruleQuoteJson = """
        {"boxCount":10,"totalJin":460.5,"rawAvgJin":46.05,"lossJin":0,"avgJin":46,"standardNetJin":45,
         "basePrice":170,"basePriceSource":"RULE","ruleId":1,"ruleName":"粉蛋收购","coefficient":1,
         "tailJin":1,"priceDiff":1,"unitPrice":171,"amount":1710,"roundMode":"HALF","issues":[]}
    """.trimIndent()

    @Test
    fun ruleOwnPriceIsNamedLikeWeb() {
        // 与 Web 的 m0Text 同一写法：规则行情 170
        val q = Gson().fromJson(ruleQuoteJson, QuoteResult::class.java)
        assertTrue(plain(q), plain(q).contains("规则行情 170 + 多 1 斤 × 1 元 = 171 元/箱"))
        assertFalse(plain(q), plain(q).contains("基准"))
    }

    @Test
    fun ruleOwnPriceExactAverageIsNamedLikeWeb() {
        val q = Gson().fromJson(ruleQuoteJson, QuoteResult::class.java)
            .copy(rawAvgJin = 45.0, avgJin = 45.0, tailJin = 0.0, priceDiff = 0.0, unitPrice = 170.0)
        assertTrue(plain(q), plain(q).contains("规则行情 170，均重正好 45 斤 = 170 元/箱"))
    }

    @Test
    fun basePriceOrUnknownSourceStaysBase() {
        val rule = Gson().fromJson(ruleQuoteJson, QuoteResult::class.java)
        for (q in listOf(rule.copy(basePriceSource = "BASE"), rule.copy(basePriceSource = null))) {
            assertTrue(plain(q), plain(q).contains("基准 170 + 多 1 斤 × 1 元 = 171 元/箱"))
            assertTrue(plain(q.copy(tailJin = 0.0, priceDiff = 0.0, unitPrice = 170.0))
                .contains("基准 170，均重正好 46 斤 = 170 元/箱"))
        }
    }

    @Test
    fun coefficientShowsUpToFourDecimals() {
        val q = QuoteResult(
            boxCount = 10, rawAvgJin = 46.05, avgJin = 46.0, basePrice = 180.0, coefficient = 0.1005,
            tailJin = 1.0, priceDiff = 0.1, unitPrice = 180.1, roundMode = "HALF",
        )
        assertTrue(plain(q), plain(q).contains("× 0.1005 元 = 180.1 元/箱"))
        assertTrue(plain(q.copy(coefficient = 0.6)).contains("× 0.6 元"))
        assertTrue(plain(q.copy(coefficient = 0.5)).contains("× 0.5 元"))
        assertTrue(plain(q.copy(coefficient = 1.0)).contains("× 1 元"))
        // 单价、均重仍是两位小数
        assertEquals("0.1", formatNum(0.1005))
    }

    @Test
    fun issuesFlags() {
        val q = QuoteResult(issues = listOf("NO_RULE", "NO_BASE_PRICE"))
        assertTrue(q.noRule)
        assertTrue(q.noBasePrice)
    }
}
