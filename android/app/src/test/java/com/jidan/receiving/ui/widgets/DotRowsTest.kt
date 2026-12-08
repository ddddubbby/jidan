package com.jidan.receiving.ui.widgets

import kotlin.test.Test
import kotlin.test.assertEquals

/** “ · ”连起来的一行怎么分行（[dotRows]）：量宽用字数代替，每段之间的“ · ”算 3。 */
class DotRowsTest {
    private val parts = listOf("粉蛋 360枚/箱", "批次 SG20261208-8", "1号仓库")

    private fun rows(avail: Int, ps: List<String> = parts): List<String> =
        dotRows(ps.size, avail) { row -> row.sumOf { ps[it].length }.toFloat() + 3 * (row.last - row.first) }
            .map { row -> row.joinToString(" · ") { ps[it] } }

    @Test
    fun fitsOnOneLine() {
        assertEquals(listOf("粉蛋 360枚/箱 · 批次 SG20261208-8 · 1号仓库"), rows(100))
    }

    @Test
    fun breaksAtTheSeparatorThatDoesNotFit() {
        // 三段各宽 9、15、4：前两段连上是 27，三段连上是 34
        assertEquals(listOf("粉蛋 360枚/箱 · 批次 SG20261208-8", "1号仓库"), rows(30))
        // 后两段连上（22）也放不下：每段一行，点都不画
        assertEquals(parts, rows(20))
    }

    @Test
    fun keepsOnePixelSpare() {
        // 前两段连上正好 27：不算放得下（量的宽与排版时差一点点，也不会被挤成两行），从第二段另起一行，后两段连上放得下
        assertEquals(listOf("粉蛋 360枚/箱", "批次 SG20261208-8 · 1号仓库"), rows(27))
        assertEquals(listOf("粉蛋 360枚/箱 · 批次 SG20261208-8", "1号仓库"), rows(28))
    }

    @Test
    fun segmentWiderThanTheLineStandsAlone() {
        // 第二段比整行还宽：自己占一行（段内由排版折行），后面的段另起一行
        assertEquals(parts, rows(12))
        assertEquals(listOf("a · b", "一段很长很长很长很长的文字", "c · d"), rows(6, listOf("a", "b", "一段很长很长很长很长的文字", "c", "d")))
    }

    @Test
    fun oneOrNoPart() {
        assertEquals(listOf("粉蛋 360枚/箱"), rows(5, parts.take(1)))
        assertEquals(emptyList<IntRange>(), dotRows(0, 100) { 0f })
    }
}
