package com.jidan.receiving.screens

/**
 * 孤字行判定（F4-1）：多行文字的最后一行去掉空白后只剩一个字，或一个字加标点，视为孤字行。
 * 另查每一行有没有折坏（[isBadBreak]），记在同一张表里。
 * 纯 JVM，不依赖 Android；扫描 View 树的部分在 [ScreenHarness]。
 */
object OrphanLine {
    private val punctTypes = setOf(
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
        Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
    ).map { it.toInt() }.toSet()

    /** 空白，以及零宽的格式字符（WORD JOINER 等，F4-3 拿它把数字和单位粘在一起），都不算“一个字”。 */
    private fun isSpace(cp: Int) =
        Character.isWhitespace(cp) || Character.isSpaceChar(cp) || Character.getType(cp) == Character.FORMAT.toInt()

    private fun isPunct(cp: Int) = Character.getType(cp) in punctTypes

    /** [lastLine] 是排版后最后一行的原文（可带换行符或空白）。空行不算孤字。 */
    fun isOrphan(lastLine: String): Boolean {
        val cps = lastLine.codePoints().toArray().filterNot(::isSpace)
        if (cps.isEmpty()) return false
        // 一个字（含只剩一个标点），或一个字加前后标点，如“箱。”“（元）”
        return cps.count { !isPunct(it) } <= 1 && cps.size <= 3
    }

    /**
     * 折坏了的一行（第 4 轮）：“ · ”连起来的行把点留在行尾或带到行首；算式把“+ − ×”甩到行首、把运算符留在行尾，
     * 或一行只剩一个运算符、只剩一个数。“= 181 元/箱”整体到下一行是允许的，“× 3 = 6 斤”连着结果整体到下一行也允许（皮重行）。
     * “只剩一个数”只查算式（[text] 里有“=”）：本单收购价“180.55 → 保存后重算”放不下时，划掉的旧价独占一行是正常的。
     */
    fun isBadBreak(line: String, text: CharSequence = line): Boolean {
        val t = trimmed(line)
        if (t.isEmpty()) return false
        val wholeProduct = t.first() == '×' && '=' in t
        if (t.first() == '·' || t.last() == '·' || (t.first() in "+−×" && !wholeProduct) || t.last() in "+−×=") return true
        return '=' in text && ONLY_NUMBER.matches(t)
    }

    private val ONLY_NUMBER = Regex("[=+−×]?[\\s\u00A0]*[0-9][0-9.,]*")

    /** 最后一行去掉首尾空白后的样子，写进 orphans.tsv。 */
    fun trimmed(lastLine: String): String = lastLine.trim { isSpace(it.code) }
}

/** 一处孤字行：哪套尺寸、哪个页面状态、哪个控件、整段文字、最后一行。 */
data class OrphanHit(
    val config: String,
    val screen: String,
    val view: String,
    val text: String,
    val lastLine: String,
    val lines: Int,
) {
    fun tsv(): String =
        listOf(config, screen, view, text.replace('\n', '⏎'), lastLine, lines.toString()).joinToString("\t")

    companion object {
        const val HEADER = "config\tscreen\tview\ttext\tlastLine\tlines"
    }
}

/**
 * 允许名单：每行 `config<TAB>screen<TAB>lastLine<TAB>reason`，`#` 开头为注释，空行忽略。
 * config 如 `393-1.3`，screen 如 `11-ledger-sheet`，lastLine 是孤字行的原文，三者都可写 `*`；reason 必填，写明为什么可以留。
 * 默认是空的：出现孤字行就让渲染任务失败。
 */
class OrphanAllowList(private val rules: List<List<String>>) {
    fun allows(hit: OrphanHit): Boolean = rules.any { (config, screen, last, _) ->
        (config == "*" || config == hit.config) &&
            (screen == "*" || screen == hit.screen) &&
            (last == "*" || last == hit.lastLine)
    }

    companion object {
        val EMPTY = OrphanAllowList(emptyList())

        fun parse(text: String): OrphanAllowList {
            val rules = text.lines().mapIndexedNotNull { i, raw ->
                val line = raw.trimEnd('\r')
                if (line.isBlank() || line.trimStart().startsWith("#")) return@mapIndexedNotNull null
                val cols = line.split('\t')
                require(cols.size == 4 && cols[3].isNotBlank()) {
                    "允许名单第 ${i + 1} 行要四列（config、screen、lastLine、reason），reason 必填：$line"
                }
                cols
            }
            return OrphanAllowList(rules)
        }
    }
}
