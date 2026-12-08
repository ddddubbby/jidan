package com.jidan.receiving.ui.sheets

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jidan.receiving.R
import com.jidan.receiving.appContainer
import com.jidan.receiving.data.RuleViewDto
import com.jidan.receiving.data.TareBoxDto
import com.jidan.receiving.databinding.SheetRuleBinding
import com.jidan.receiving.databinding.ViewListRowBinding
import com.jidan.receiving.ui.create.PriceInput
import com.jidan.receiving.ui.create.lossText
import com.jidan.receiving.ui.summary.formatNum
import com.jidan.receiving.ui.weigh.BoxList
import com.jidan.receiving.ui.weigh.PricePreview
import com.jidan.receiving.ui.weigh.ReceivingViewModel
import com.jidan.receiving.ui.weigh.RuleCandidate
import com.jidan.receiving.ui.weigh.RuleSheetState
import com.jidan.receiving.ui.widgets.NumText
import com.jidan.receiving.ui.widgets.TextGlue
import com.jidan.receiving.ui.widgets.WarnMark
import com.jidan.receiving.ui.widgets.dp
import com.jidan.receiving.ui.widgets.showTodo
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 定价规则弹层：调阅；改这条规则的包装箱、每斤尾差、每箱损耗与今日行情价（预览后保存到规则，FB-4）；
 * 换成同商品规格的另一条（APP-09，附录 E R-1 行）。
 */
class RuleSheet : JidanSheet() {
    private var binding: SheetRuleBinding? = null
    private val vm: ReceivingViewModel by activityViewModels {
        ReceivingViewModel.Factory(requireContext().appContainer())
    }

    /** 把状态里的字写回今日行情输入框时，不当成磅秤员的输入。 */
    private var syncingPrice = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = SheetRuleBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onStart() {
        super.onStart()
        // 今日行情的输入框在弹层中间：键盘出来时弹层缩到键盘上面，输入框滚得进来
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        // 标题是规则名，长了折成两行时均衡折行，末行不会只剩一个字
        b.head.sheetTitle.breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
        b.coefMinus.setOnClickListener { vm.stepCoef(up = false) }
        b.coefPlus.setOnClickListener { vm.stepCoef(up = true) }
        b.lossMinus.setOnClickListener { vm.adjustDraftLoss(-0.5) }
        b.lossPlus.setOnClickListener { vm.adjustDraftLoss(0.5) }
        b.boxChange.setOnClickListener { vm.toggleBoxes() }
        b.priceInput.doAfterTextChanged { if (!syncingPrice) vm.onRulePriceInput(it?.toString().orEmpty()) }
        b.priceInput.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) hideKeyboard()
            id == EditorInfo.IME_ACTION_DONE
        }
        b.priceFollow.setOnClickListener { vm.followBasePrice() }
        // 框内后缀“元/箱”：输入的字和占位停在它前面，不压上去
        b.priceInput.updatePaddingRelative(
            end = b.priceInput.paddingEnd + b.priceUnit.paint.measureText(b.priceUnit.text.toString()).roundToInt() + dp(4),
        )
        b.revert.setOnClickListener { vm.revertRuleDraft() }
        b.save.setOnClickListener { onSave() }
        b.change.setOnClickListener { vm.toggleChangeRule() }
        b.changeGone.setOnClickListener { vm.toggleChangeRule() }
        b.retry.setOnClickListener { vm.loadRuleSheet() }

        // 转屏重建时弹层的状态（没保存的改动、正在发的保存）都在 ViewModel 里，不重取；进程被回收后 ViewModel 是空的，照常取
        if (savedInstanceState == null || vm.ruleSheet.value == RuleSheetState()) vm.loadRuleSheet()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.ruleSheet.collect { render(it) }
            }
        }
    }

    /** 能存就存；今日行情填得存不了，光标回到输入框。 */
    private fun onSave() {
        val b = binding ?: return
        if (vm.ruleSheet.value.blocked != null) {
            showKeyboard(b.priceInput)
            return
        }
        hideKeyboard()
        vm.saveRule()
    }

    private fun render(state: RuleSheetState) {
        val b = binding ?: return
        val failed = state.loadError.isNotEmpty()
        b.error.isVisible = failed
        b.error.text = state.loadError
        b.retry.isVisible = failed
        b.loading.isVisible = state.loading
        val bound = !state.loading && !failed && !state.unbound
        b.boundBlock.isVisible = bound
        val showCandidates = !state.loading && !failed && (state.unbound || state.changing)
        b.candidateBlock.isVisible = showCandidates
        b.scope.isVisible = state.unbound || bound
        b.scope.setParts(*subtitle(state).toTypedArray())
        // 保存中关不掉：没存上时服务器的原话要留在弹层上
        isCancelable = !state.busy

        if (!state.unbound) {
            // 规则已停用时仍写这张单的规则名；确实不知道名字时才写“定价规则”
            bindHead(b.head, state.rule?.name ?: state.boundRuleName ?: getString(R.string.rule_sheet_title))
            b.goneRow.isVisible = state.ruleGone
            b.editBlock.isVisible = state.rule != null
            if (state.rule != null) renderEdits(b, state)
            renderPreview(b, state)
            b.saveError.isVisible = state.error.isNotBlank()
            b.saveError.text = state.error
            b.dirtyActions.isVisible = state.dirty
            // 规则停用时“更换规则”在提示下面靠右（描边小按钮），下面这个安静的不出现
            b.boundActions.isVisible = !state.dirty && !state.ruleGone
            b.revert.isEnabled = !state.busy
            val blocked = state.blocked
            // 今日行情格式不对（空着是跟随基准价，不算）：输入框描边换报错红，与 Web 的 .bad 一致
            b.priceInput.isActivated = blocked != null
            // 还缺什么：弱化样式写明，点了回到输入框；能存：炭黑底“保存到规则”
            b.save.showTodo(blocked != null)
            b.save.isEnabled = !state.busy
            b.save.text = when {
                state.busy -> getString(R.string.rule_sheet_saving)
                blocked != null -> getString(blockedText(blocked))
                else -> getString(R.string.rule_sheet_save)
            }
            b.change.isEnabled = !state.busy
            b.changeGone.isEnabled = !state.busy
        } else {
            bindHead(b.head, getString(R.string.rule_sheet_pick))
        }
        b.head.sheetClose.isEnabled = !state.busy

        if (showCandidates) {
            b.candidateEmpty.isVisible = state.candidates.isEmpty()
            b.candidateList.removeAllViews()
            state.candidates.forEach { c ->
                b.candidateList.addView(candidateRow(c, state.busy, b.candidateList))
            }
        }
    }

    /** 标题下一行的几段：选规则时只写商品规格；有规则时（停用了也一样）“粉蛋 360枚/箱 · 标准 90 斤/箱”。 */
    private fun subtitle(state: RuleSheetState): List<String> {
        val scope = "${state.productName} ${state.specName}".trim()
        if (state.unbound) return listOf(scope)
        return listOfNotNull(
            scope,
            state.standardNetJin?.let { TextGlue.noBreak("标准") + TextGlue.NBSP + TextGlue.withUnit(formatNum(it), "斤/箱") },
        )
    }

    /** 包装箱、每斤尾差、每箱损耗、今日行情：显示草稿（没改的是服务器上的值）。保存中都不能动。 */
    private fun renderEdits(b: SheetRuleBinding, state: RuleSheetState) {
        val idle = !state.busy
        val name = state.boxName
        b.boxValue.text = if (name == null) {
            getString(R.string.rule_sheet_box_none)
        } else {
            state.boxJin?.let { "$name ${TextGlue.withUnit(formatNum(it), "斤")}" } ?: name
        }
        b.boxValue.setTextColor(ContextCompat.getColor(requireContext(), if (name == null) R.color.warn_ink else R.color.ink))
        val boxes = state.boxes
        b.boxChange.text = getString(
            when (boxes) {
                BoxList.Closed -> if (name == null) R.string.rule_sheet_box_pick else R.string.rule_sheet_box_change
                BoxList.Loading -> R.string.rule_sheet_box_loading
                is BoxList.Failed -> R.string.rule_sheet_retry
                is BoxList.Open -> R.string.rule_sheet_box_close
            },
        )
        b.boxChange.isEnabled = idle && boxes != BoxList.Loading
        b.boxNote.isVisible = boxes is BoxList.Failed || (boxes is BoxList.Open && boxes.boxes.isEmpty())
        b.boxNote.text = when (boxes) {
            is BoxList.Failed -> boxes.reason
            else -> getString(R.string.rule_sheet_box_empty)
        }
        b.boxNote.setTextColor(
            ContextCompat.getColor(requireContext(), if (boxes is BoxList.Failed) R.color.err_ink else R.color.ink_2),
        )
        val list = (boxes as? BoxList.Open)?.boxes.orEmpty()
        b.boxList.isVisible = list.isNotEmpty()
        b.boxList.removeAllViews()
        val current = state.draft.box?.id ?: state.rule?.tareBoxId
        list.forEach { box -> b.boxList.addView(boxRow(box, box.id == current, b.boxList)) }

        b.coefValue.text = NumText.dashes(
            requireContext(),
            TextGlue.withUnit(state.coef?.stripTrailingZeros()?.toPlainString() ?: "—", "元"),
        )
        b.coefMinus.isEnabled = idle && (state.coef?.signum() ?: 0) > 0
        b.coefPlus.isEnabled = idle && state.coefCanRise
        b.lossValue.text = lossLabel(state.loss)
        b.lossMinus.isEnabled = idle
        b.lossPlus.isEnabled = idle

        val text = state.priceText
        val base = state.rule?.basePrice
        b.priceBlock.isVisible = state.pricedToday
        // 跟随基准价时框里的占位就写着基准价，下面不再写一行；改过价或今日没有基准价时才有这一行
        b.priceNoteRow.isVisible = base == null || text.isNotBlank()
        syncingPrice = true
        if (b.priceInput.text?.toString() != text) {
            b.priceInput.setText(text)
            b.priceInput.setSelection(text.length)
        }
        syncingPrice = false
        b.priceInput.isEnabled = idle
        b.priceInput.hint = if (base == null) getString(R.string.rule_sheet_price_hint) else followHint(formatNum(base))
        b.priceNote.text = if (base == null) {
            WarnMark.of(requireContext(), getString(R.string.rule_sheet_price_no_base))
        } else {
            getString(R.string.rule_sheet_price_own, formatNum(base))
        }
        b.priceNote.setTextColor(ContextCompat.getColor(requireContext(), if (base == null) R.color.warn_ink else R.color.ink_2))
        // 有基准价时“基准价 180 · 改回跟随基准价”连成一句；没有基准价时说明占满这一行，按钮靠右
        b.priceNote.updateLayoutParams<LinearLayout.LayoutParams> {
            width = if (base == null) 0 else LinearLayout.LayoutParams.WRAP_CONTENT
            weight = if (base == null) 1f else 0f
        }
        b.priceFollow.isVisible = text.isNotBlank()
        b.priceFollow.isEnabled = idle
    }

    /**
     * 跟随基准价时的占位“180（跟随）”：“（跟随）”缩到行内单位那一档（[NumText.UNIT_SCALE_ROW]）。
     * 输入框是单行，放不下时会切掉开头的数字；这样 1.3 倍字号下“180.5（跟随）”也放得下。
     */
    private fun followHint(price: String): CharSequence {
        val hint = SpannableStringBuilder(getString(R.string.rule_sheet_price_hint_follow, price))
        hint.setSpan(RelativeSizeSpan(NumText.UNIT_SCALE_ROW), price.length, hint.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return hint
    }

    /**
     * 本单收购价：改了尾差或损耗时“旧价（划掉）→ 试算价”，改了今日行情时“旧价（划掉）→ 保存后重算”；
     * 刚存上、新价还没回来时写“重算中”。
     */
    private fun renderPreview(b: SheetRuleBinding, state: RuleSheetState) {
        val before = state.unitPrice?.let(::formatNum)
        val text: CharSequence? = when (val p = state.preview) {
            PricePreview.Now -> before?.let { previewText(null, NumText.row(requireContext(), it, "元/箱")) }
            is PricePreview.Trial -> previewText(
                before,
                p.quote?.let { NumText.row(requireContext(), formatNum(it.unitPrice), "元/箱") } ?: "…",
            )
            PricePreview.AfterSave -> previewText(before, quiet(getString(R.string.rule_sheet_after_save)))
            PricePreview.Repricing -> quiet(getString(R.string.rule_sheet_repricing))
        }
        b.previewRow.isVisible = text != null
        if (text != null) b.previewPrice.text = text
    }

    /**
     * 数字 Inter 粗体 20，“元/箱”缩小变灰（原型 .preview）；[before] 不为空时先写它（划掉）再写箭头。
     * 放不下时只在箭头前换行：箭头跟着新价走，旧价独占上一行。
     */
    private fun previewText(before: String?, after: CharSequence): CharSequence {
        val ctx = requireContext()
        val out = SpannableStringBuilder()
        if (before != null) {
            out.append(before)
            val end = out.length
            val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            out.setSpan(StrikethroughSpan(), 0, end, flags)
            out.setSpan(AbsoluteSizeSpan(resources.getDimensionPixelSize(R.dimen.text_16)), 0, end, flags)
            out.setSpan(ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.ink_2)), 0, end, flags)
            ResourcesCompat.getFont(ctx, R.font.inter_medium)?.let {
                out.setSpan(NumText.TypefaceSpanCompat(it), 0, end, flags)
            }
            out.append(" →${TextGlue.NBSP}")
        }
        return out.append(after)
    }

    /** 不是价的一句话（“保存后重算”“重算中”）：16 号常规字重、灰，不跟数字一样粗。 */
    private fun quiet(text: String): CharSequence = SpannableStringBuilder(TextGlue.noBreak(text)).also {
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        it.setSpan(AbsoluteSizeSpan(resources.getDimensionPixelSize(R.dimen.text_16)), 0, it.length, flags)
        it.setSpan(ForegroundColorSpan(ContextCompat.getColor(requireContext(), R.color.ink_2)), 0, it.length, flags)
        it.setSpan(NumText.TypefaceSpanCompat(Typeface.DEFAULT), 0, it.length, flags)
    }

    private fun blockedText(b: PriceInput.Blocked): Int = when (b) {
        PriceInput.Blocked.NOT_POSITIVE -> R.string.rule_sheet_price_positive
        PriceInput.Blocked.TOO_MANY_DECIMALS -> R.string.price_sheet_decimals
        PriceInput.Blocked.TOO_LARGE -> R.string.price_sheet_too_large
        PriceInput.Blocked.EMPTY, PriceInput.Blocked.UNCHANGED -> R.string.rule_sheet_price_need
    }

    /** 每箱损耗：始终带单位，0 写“0 斤”，其余带正负号，如 +0.5 斤、−1 斤。 */
    private fun lossLabel(loss: Double): CharSequence =
        TextGlue.withUnit(lossText(loss)?.removeSuffix(" 斤") ?: "0", "斤")

    /** 包装箱一行：名称，右边皮重；这条规则现在（或草稿里）用的那个是选中态（浅底、名称 600、行尾对勾）。点了换成它。 */
    private fun boxRow(box: TareBoxDto, selected: Boolean, parent: ViewGroup): View {
        val row = ViewListRowBinding.inflate(layoutInflater, parent, false)
        row.rowMain.text = box.name
        if (selected) row.rowMain.typeface = NumText.SEMIBOLD
        row.rowCheck.isVisible = selected
        row.rowSide.isVisible = true
        row.rowSide.text = TextGlue.withUnit(formatNum(box.tareJin), "斤")
        row.rowRoot.isSelected = selected
        row.rowRoot.setOnClickListener { vm.pickBox(box) }
        return row.root
    }

    /**
     * 候选规则一行（原型 .row-btn）：名称，下面一行写它与别的候选不同的几项；右边是换上后的本单收购价，
     * 与“本单收购价”同一写法（单位缩小变灰），算不出价（没有基准价）时写“—”，与 Web 一致。点了这张单就换成它。
     */
    private fun candidateRow(c: RuleCandidate, busy: Boolean, parent: ViewGroup): View {
        val ctx = requireContext()
        val row = ViewListRowBinding.inflate(layoutInflater, parent, false)
        // 与弹层正文同一左右缘（不要列表行自带的左右 16）；这里没有选中的浅底，按下的浅灰铺满整行
        row.rowRoot.setPaddingRelative(0, row.rowRoot.paddingTop, 0, row.rowRoot.paddingBottom)
        row.rowMain.text = c.rule.name
        row.rowSub.isVisible = true
        row.rowSub.setParts(*candidateDiff(c.rule).toTypedArray())
        row.rowSide.isVisible = true
        row.rowSide.text = c.unitPrice?.let { NumText.row(ctx, formatNum(it), "元/箱") } ?: NumText.dash(ctx)
        row.rowSide.setTextColor(ContextCompat.getColor(ctx, R.color.ink))
        ResourcesCompat.getFont(ctx, R.font.inter_semibold)?.let { row.rowSide.typeface = it }
        row.rowRoot.isEnabled = !busy
        row.rowRoot.setOnClickListener { vm.chooseRule(c.rule.id) }
        return row.root
    }

    /**
     * 候选都是同商品规格的，副文字只写会不同的：“2号包装箱 4 斤 · 每斤尾差 0.4 元 · 每箱损耗 −1 斤”，损耗为 0 不写。
     * 建单页的规则行用 [com.jidan.receiving.ui.create.packParts]，这里单独拼。
     * 每一项整体不断开，放不下时在“ · ”处换行（[com.jidan.receiving.ui.widgets.DotLine]），不会把“每箱损耗”拆到两行。
     */
    private fun candidateDiff(r: RuleViewDto): List<String> = listOfNotNull(
        r.tareName?.let { box -> r.tareJin?.let { "$box ${formatNum(it)} 斤" } ?: box },
        getString(R.string.rule_sheet_candidate_coef, formatNum(r.coef)),
        lossText(r.lossJin)?.let { "每箱损耗 $it" },
    ).map { TextGlue.noBreak(it.replace(' ', TextGlue.NBSP)) }

    private fun showKeyboard(v: View) {
        v.requestFocus()
        v.post {
            ContextCompat.getSystemService(requireContext(), InputMethodManager::class.java)
                ?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        val v = view ?: return
        ContextCompat.getSystemService(requireContext(), InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(v.windowToken, 0)
        binding?.priceInput?.clearFocus()
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "rule"
    }
}
