package com.jidan.receiving.ui.weigh

import com.jidan.receiving.data.RulePatch
import com.jidan.receiving.data.RuleViewDto
import com.jidan.receiving.data.TareBoxDto
import com.jidan.receiving.ui.create.PriceInput
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规则弹层的状态（FB-4）：改了什么、保存时发什么、本单收购价那一行写什么、按钮写什么。
 * 验收前提：规则 1 用 2号箱、系数 0.5，今日行情跟随基准价 180。
 */
class RuleSheetStateTest {
    private val rule1 = RuleViewDto(
        id = 1, name = "粉蛋李四收购定价方案", productId = 21, specId = 31,
        tareBoxId = 2, tareName = "2号箱", tareJin = 4.0, lossJin = 0.0, coef = 0.5, basePrice = 180.0,
    )
    private val box1 = TareBoxDto(1, "1号箱", 3.0)
    private val box2 = TareBoxDto(2, "2号箱", 4.0)
    private val open = RuleSheetState(boundRuleId = 1, rule = rule1, unitPrice = 181.0)

    private fun RuleSheetState.edit(f: (RuleDraft) -> RuleDraft) = copy(draft = f(draft))

    @Test
    fun showsWhatTheServerHasUntilSomethingIsChanged() {
        assertEquals("2号箱", open.boxName)
        assertEquals(4.0, open.boxJin)
        assertEquals(0, BigDecimal("0.5").compareTo(open.coef))
        assertEquals("", open.priceText)
        assertFalse(open.dirty)
        assertNull(open.save)
        assertEquals(PricePreview.Now, open.preview)
        // 单独改过价的规则，输入框里是那个价
        assertEquals("170", open.copy(rule = rule1.copy(ownPrice = 170.0)).priceText)
    }

    @Test
    fun theThreeChangesGoOutTogetherWithOnlyWhatChanged() {
        val st = open.edit { it.copy(box = box1, coef = BigDecimal("0.6"), price = "170") }

        assertEquals("1号箱", st.boxName)
        assertEquals(RulePatch(coef = 0.6, lossJin = null, tareBoxId = 1), st.save?.patch)
        assertEquals(RulePriceEntry.Own(BigDecimal("170.00")), st.save?.price)
        assertEquals("170.00", (st.save?.price as RulePriceEntry.Own).price.toPlainString())
    }

    @Test
    fun eachChangeAloneSendsOnlyItsRequest() {
        assertEquals(RuleSave(RulePatch(tareBoxId = 1), null), open.edit { it.copy(box = box1) }.save)
        assertEquals(RuleSave(RulePatch(coef = 0.6), null), open.edit { it.copy(coef = BigDecimal("0.6")) }.save)
        assertEquals(RuleSave(null, RulePriceEntry.Own(BigDecimal("170.00"))), open.edit { it.copy(price = "170") }.save)
    }

    @Test
    fun puttingBackWhatTheServerHasIsNoChange() {
        val back = open.edit { it.copy(box = box2, coef = BigDecimal("0.50"), price = "") }
        assertFalse(back.dirty)
        val own = open.copy(rule = rule1.copy(ownPrice = 170.0))
        assertFalse(own.edit { it.copy(price = "170.00") }.dirty)
        // 清空单独改过的价：改回跟随
        assertEquals(RuleSave(null, RulePriceEntry.Follow), own.edit { it.copy(price = "") }.save)
    }

    @Test
    fun priceIsCheckedLikeTheBackend() {
        fun blocked(text: String) = open.edit { it.copy(price = text) }.blocked
        assertEquals(PriceInput.Blocked.TOO_MANY_DECIMALS, blocked("170.555"))
        assertEquals(PriceInput.Blocked.NOT_POSITIVE, blocked("0"))
        assertEquals(PriceInput.Blocked.TOO_LARGE, blocked("1234567890"))
        assertEquals(PriceInput.Blocked.EMPTY, blocked("."))
        assertNull(blocked("185.500"))
        assertEquals(RulePriceEntry.Own(BigDecimal("185.50")), rulePriceEntry("185.500"))
        assertEquals("185.50", (rulePriceEntry("185.5") as RulePriceEntry.Own).price.toPlainString())
        assertEquals(RulePriceEntry.Follow, rulePriceEntry("  "))
    }

    @Test
    fun previewIsTheServersTrialOnlyForTheDraftItWasComputedFor() {
        val coef06 = open.edit { it.copy(coef = BigDecimal("0.6")) }
        assertEquals(PricePreview.Trial(null), coef06.preview)
        val trial = TrialQuote(0.6, null, 181.2)
        assertEquals(PricePreview.Trial(trial), coef06.copy(trial = trial).preview)
        // 草稿又改成 0.7：0.6 的试算不算数
        assertEquals(PricePreview.Trial(null), coef06.copy(trial = trial).edit { it.copy(coef = BigDecimal("0.7")) }.preview)
        // 改了今日行情：计价预览试算不了行情价，保存后重算
        assertEquals(PricePreview.AfterSave, coef06.edit { it.copy(price = "170") }.preview)
        // 只换包装箱：已称的箱净重不变，本单价不变
        assertEquals(PricePreview.Now, open.edit { it.copy(box = box1) }.preview)
        // 刚存上、新价没回来：重算中；这时又改了尾差，照常试算
        val repricing = open.copy(unitPrice = null, repricing = true)
        assertEquals(PricePreview.Repricing, repricing.preview)
        assertEquals(PricePreview.Trial(null), repricing.edit { it.copy(coef = BigDecimal("0.6")) }.preview)
    }

    @Test
    fun coefKeepsFourDecimalsAndStopsAtTheBackendsLimit() {
        val fine = open.copy(rule = rule1.copy(coef = 0.1234))
        assertEquals(0, BigDecimal("0.2234").compareTo(fine.coef!! + RuleSheetState.COEF_STEP))
        assertTrue(fine.coefCanRise)
        assertFalse(open.copy(rule = rule1.copy(coef = 9999.95)).coefCanRise)
    }

    @Test
    fun aRuleNoLongerOfferedCannotBeEdited() {
        val gone = RuleSheetState(boundRuleId = 1, rule = null)
        assertTrue(gone.ruleGone)
        assertNull(gone.save)
        assertFalse(RuleSheetState(boundRuleId = 1, loading = true).ruleGone)
        assertFalse(RuleSheetState(boundRuleId = 1, loadError = "连不上服务器，请检查网络后重试").ruleGone)
    }

    @Test
    fun unboundWithoutRuleId() {
        assertTrue(RuleSheetState().unbound)
        assertFalse(RuleSheetState(boundRuleId = 2).unbound)
    }
}
