package com.jidan.receiving.ui.summary

import com.jidan.receiving.data.QuoteResult
import org.junit.Assert.assertEquals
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
        val line = formulaLine(q)
        // 显示用的文字里夹着不换行空格和零宽连接符；去掉后就是 v7 6.4 的写法
        val plain = line.replace("\u2060", "").replace('\u00A0', ' ')
        assertTrue(plain.contains("基准 180 + 多 1斤 × 1 元 = 181 元/箱"))
        assertTrue("181\u00A0元/\u2060箱" in line)   // 单位不拆开
        assertTrue(line.contains("46.05"))
        assertTrue(line.contains("四舍五入为 46斤"))
        assertTrue(line.contains("基准 180"))
        assertTrue(plain.contains("181 元/箱"))
    }

    @Test
    fun formulaShowsLossPerBox() {
        val q = QuoteResult(
            boxCount = 10, totalJin = 921.0, rawAvgJin = 92.1, lossJin = -1.0, avgJin = 91.0, standardNetJin = 90.0,
            basePrice = 180.0, coefficient = 0.5, tailJin = 1.0, priceDiff = 0.5, unitPrice = 180.5, amount = 1805.0,
            roundMode = "HALF",
        )
        val plain = formulaLine(q).replace("\u2060", "").replace('\u00A0', ' ')
        assertTrue(plain, plain.contains("均重 92.10（每箱 −1 斤） 四舍五入为 91斤"))
    }

    @Test
    fun issuesFlags() {
        val q = QuoteResult(issues = listOf("NO_RULE", "NO_BASE_PRICE"))
        assertTrue(q.noRule)
        assertTrue(q.noBasePrice)
    }
}
