package com.jidan.receiving.ui.create

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.annotation.DimenRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.jidan.receiving.DemoMode
import com.jidan.receiving.R
import com.jidan.receiving.SimConsoleHook
import com.jidan.receiving.appContainer
import com.jidan.receiving.data.FarmerDto
import com.jidan.receiving.databinding.FragmentCreateBinding
import com.jidan.receiving.databinding.SheetBasePriceBinding
import com.jidan.receiving.databinding.SheetLeaveBinding
import com.jidan.receiving.databinding.ViewChoiceButtonBinding
import com.jidan.receiving.databinding.ViewListRowBinding
import com.jidan.receiving.databinding.ViewStepRailBinding
import com.jidan.receiving.platform.BluetoothPrompts
import com.jidan.receiving.ui.sheets.DevicesSheet
import com.jidan.receiving.ui.summary.formatNum
import com.jidan.receiving.ui.update.bindUpdateEntry
import com.jidan.receiving.ui.widgets.DeviceCardBinder
import com.jidan.receiving.ui.widgets.NumText
import com.jidan.receiving.ui.widgets.TextGlue
import com.jidan.receiving.ui.widgets.WarnMark
import com.jidan.receiving.ui.widgets.dp
import com.jidan.receiving.ui.widgets.showTodo
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 建单四步（APP-02 / lab screenCreate）。设备卡片与模拟台挂在本页底部。
 */
class CreateFragment : Fragment() {
    private var binding: FragmentCreateBinding? = null
    private val vm: CreateViewModel by viewModels {
        CreateViewModel.Factory(requireContext().appContainer())
    }
    private var syncingTail = false
    private var syncingName = false
    private var lastByName: Boolean? = null
    private val prompts = BluetoothPrompts(this)

    /** 改今日行情的弹层，跟着 [CreateUiState.priceEdit] 开关；页面重建时按状态重新打开。 */
    private var priceSheet: BottomSheetDialog? = null
    private var priceViews: SheetBasePriceBinding? = null
    private var syncingPrice = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentCreateBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        val c = requireContext().appContainer()

        b.subtitle.text = LocalDate.now().format(TITLE_DAY)
        b.account.setOnClickListener { confirmLogout() }
        b.action.setOnClickListener { onAction() }
        b.tail.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (syncingTail) return
                vm.onTail(s?.toString().orEmpty())
            }
        })
        b.nameInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (syncingName) return
                vm.onName(s?.toString().orEmpty())
            }
        })
        b.findSwitch.setOnClickListener { vm.setFindByName(!vm.ui.value.byName) }
        b.marketRow.setOnClickListener { vm.editPrice() }
        b.marketEdit.setOnClickListener { vm.editPrice() }

        fun openSheet() {
            DevicesSheet().show(parentFragmentManager, DevicesSheet.TAG)
        }

        fun refreshCards() {
            DeviceCardBinder.bindScaleLine(
                binding = b.scaleCard,
                gate = c.bluetoothGate,
                status = c.scale.linkStatus.value,
                pairedId = c.scale.pairedId.value,
                modelKey = c.options.value.get("device.scale-model"),
                batteryLow = c.scale.batteryLow.value,
                onAction = { act -> if (!prompts.handle(act)) openSheet() },
                onOpenSheet = ::openSheet,
            )
            DeviceCardBinder.bindPrinterLine(
                binding = b.printerCard,
                gate = c.bluetoothGate,
                status = c.printer.linkStatus.value,
                pairedId = c.printer.pairedId.value,
                modelKey = c.options.value.get("device.printer-model"),
                issue = c.printer.printerStatus.value,
                onAction = { act -> if (!prompts.handle(act)) openSheet() },
                onOpenSheet = ::openSheet,
            )
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.ui.collect { render(it) } }
                launch { c.bluetoothGate.state.collect { refreshCards() } }
                launch { c.scale.linkStatus.collect { refreshCards() } }
                launch { c.scale.pairedId.collect { refreshCards() } }
                launch { c.scale.batteryLow.collect { refreshCards() } }
                launch { c.printer.linkStatus.collect { refreshCards() } }
                launch { c.printer.pairedId.collect { refreshCards() } }
                launch { c.printer.printerStatus.collect { refreshCards() } }
            }
        }
        refreshCards()

        if (b.simHost.childCount == 0) {
            val prefs = c.prefs
            SimConsoleHook.attach(
                b.simHost,
                onToggleBigFont = {
                    prefs.simBigFont = !prefs.simBigFont
                    requireActivity().recreate()
                },
                bigFontOn = prefs.simBigFont,
            )
        }
    }

    private fun onAction() {
        val state = vm.ui.value
        if (!state.ready) {
            vm.nudge()
            return
        }
        if (vm.commitHeader()) {
            findNavController().navigate(R.id.action_create_to_weigh)
        }
    }

    /** 退出登录前问一句：与“放弃这一单？”同一个底部弹层（sheet_leave），红描边“退出登录”、炭黑“取消”。 */
    private fun confirmLogout() {
        val v = SheetLeaveBinding.inflate(layoutInflater)
        val sheet = BottomSheetDialog(requireContext(), R.style.ThemeOverlay_Jidan_BottomSheetDialog)
        v.head.sheetTitle.text = getString(R.string.logout_title)
        v.head.sheetClose.isVisible = false
        v.abandon.text = getString(R.string.logout)
        v.keepWeighing.text = getString(R.string.logout_cancel)
        v.keepWeighing.setOnClickListener { sheet.dismiss() }
        v.abandon.setOnClickListener {
            sheet.dismiss()
            requireContext().appContainer().clearSession()
            // 演示版没有登录页：回到一张空白建单页（已重新以演示账号登录）
            findNavController().navigate(
                if (DemoMode.enabled) R.id.action_global_to_create else R.id.action_global_to_login,
            )
        }
        sheet.setContentView(v.root)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.show()
    }

    private fun render(state: CreateUiState) {
        val b = binding ?: return
        b.account.text = state.operatorName
        b.error.isVisible = state.error.isNotBlank()
        b.error.text = state.error
        b.updateEntry.bindUpdateEntry(state.update)

        syncingTail = true
        if (b.tail.text?.toString() != state.query) {
            b.tail.setText(state.query)
            b.tail.setSelection(b.tail.text?.length ?: 0)
        }
        syncingTail = false
        syncingName = true
        if (b.nameInput.text?.toString() != state.name) {
            b.nameInput.setText(state.name)
            b.nameInput.setSelection(b.nameInput.text?.length ?: 0)
        }
        syncingName = false

        val active = state.active
        val steps = stepViews(b)
        val states = listOf(
            stepState(state.farmerId != null, active == CreateStep.FARMER),
            stepState(state.ruleId != null, active == CreateStep.RULE),
            stepState(state.warehouseId != null, active == CreateStep.WAREHOUSE),
        )
        states.forEachIndexed { i, st ->
            styleStep(
                steps[i], i, st,
                last = i == states.lastIndex,
                prevDone = i > 0 && states[i - 1] == StepState.DONE,
            )
        }
        renderFarmerStep(b, state, active)
        renderRuleStep(b, state, active)
        renderWarehouseStep(b, state, active)
        renderPriceSheet(state)

        // 还差几步：弱化样式（仍可点，点了直达缺的那步）；齐了：炭黑底
        b.action.isEnabled = true
        b.action.showTodo(!state.ready)
        b.action.text = if (state.ready) {
            getString(R.string.create_start)
        } else {
            getString(R.string.create_missing, state.missing.size)
        }
    }

    private fun stepState(done: Boolean, active: Boolean) = when {
        active -> StepState.ACTIVE
        done -> StepState.DONE
        else -> StepState.TODO
    }

    private fun renderFarmerStep(b: FragmentCreateBinding, state: CreateUiState, active: CreateStep?) {
        val done = state.farmerId != null
        val isActive = active == CreateStep.FARMER
        b.farmerBody.isVisible = isActive
        b.farmerSummary.isVisible = done && !isActive
        if (done && !isActive) {
            b.farmerTitle.text = getString(R.string.create_step_farmer)
            b.farmerSummary.text = nameAndPhone(state.farmerName.orEmpty(), state.farmerPhone)
            b.stepFarmer.setOnClickListener { vm.edit(CreateStep.FARMER) }
        } else {
            b.farmerTitle.text = getString(if (isActive) R.string.create_ask_farmer else R.string.create_step_farmer)
            b.stepFarmer.setOnClickListener(null)
        }
        b.stepFarmer.isClickable = done && !isActive

        // 找农户的方式：尾号（4 个格子）或名称（文字输入框）；切换后光标直接落在要输的框里
        b.tailLabel.text = getString(if (state.byName) R.string.create_name_label else R.string.create_tail_label)
        b.tailLabel.labelFor = if (state.byName) R.id.nameInput else R.id.tail
        b.findSwitch.text = getString(if (state.byName) R.string.create_find_by_tail else R.string.create_find_by_name)
        b.tailBox.isVisible = !state.byName
        b.nameInput.isVisible = state.byName
        if (isActive && lastByName != null && lastByName != state.byName) {
            showKeyboard(if (state.byName) b.nameInput else b.tail)
        }
        lastByName = state.byName

        renderTailCells(b, state.query, isActive && !state.byName)
        val nameKey = state.name.trim()
        val nameDone = nameKey.isNotEmpty() && nameKey == state.nameSearched
        b.noMatch.isVisible = isActive && if (state.byName) {
            nameDone && state.nameHits.isEmpty()
        } else {
            state.noMatch.isNotBlank() && state.query.isEmpty()
        }
        if (state.byName) {
            if (nameDone) b.noMatch.text = getString(R.string.create_name_no_match, nameKey)
        } else if (state.noMatch.isNotBlank()) {
            b.noMatch.text = getString(R.string.create_no_match, state.noMatch)
        }

        b.farmerList.removeAllViews()
        val showRecent = if (state.byName) nameKey.isEmpty() else state.query.isEmpty()
        val rows: List<FarmerDto> = when {
            !isActive -> emptyList()
            showRecent -> state.recent
            state.byName -> if (nameDone) state.nameHits else emptyList()
            state.query.length == 4 -> state.farmers
            else -> emptyList()
        }
        b.recentLabel.isVisible = isActive && showRecent && state.recent.isNotEmpty()
        b.farmerList.isVisible = rows.isNotEmpty()
        val tail = if (state.byName) "" else state.query
        rows.forEachIndexed { i, f ->
            b.farmerList.addView(divider())
            val selected = !showRecent && f.id == state.farmerId
            b.farmerList.addView(
                listRow(
                    parent = b.farmerList,
                    main = farmerRowText(f, tail, withCode = state.byName && !showRecent),
                    side = if (selected) getString(R.string.create_selected) else null,
                    selected = selected,
                ) {
                    hideKeyboard()
                    vm.selectFarmer(f)
                },
            )
        }
    }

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
    }

    /** 手机尾号 4 个格子：当前要输的那一格亮边（空的再加光标线）。 */
    private fun renderTailCells(b: FragmentCreateBinding, query: String, isActive: Boolean) {
        val cells = listOf(b.cell0, b.cell1, b.cell2, b.cell3)
        val cur = minOf(query.length, cells.lastIndex)
        cells.forEachIndexed { i, cell ->
            val ch = query.getOrNull(i)
            cell.text = ch?.toString().orEmpty()
            cell.setBackgroundResource(
                when {
                    !isActive || i != cur -> R.drawable.bg_otp_cell
                    ch == null -> R.drawable.bg_otp_cell_cur_empty
                    else -> R.drawable.bg_otp_cell_cur
                },
            )
        }
    }

    /** 定价规则：按名称选（规则不绑农户）；选好后一行写清它打包了什么，下面是今日行情（附录 E R-1 行、FB-1）。 */
    private fun renderRuleStep(b: FragmentCreateBinding, state: CreateUiState, active: CreateStep?) {
        val rule = state.rule
        val done = rule != null
        val isActive = active == CreateStep.RULE
        b.ruleChoices.isVisible = isActive
        b.ruleSummary.isVisible = done && !isActive
        b.ruleHints.isVisible = done && !isActive
        renderMarket(b, state.market.takeIf { done && !isActive })
        if (rule != null && !isActive) {
            b.ruleTitle.text = getString(R.string.create_step_rule)
            b.ruleSummary.text = rule.name
            // 每一段整体不断开（“每箱损耗 −1 斤”不拆到两行）
            b.ruleHints.setParts(*packParts(rule).map { TextGlue.noBreak(it.replace(' ', TextGlue.NBSP)) }.toTypedArray())
            b.stepRule.setOnClickListener { vm.edit(CreateStep.RULE) }
        } else {
            b.ruleTitle.text = getString(if (isActive) R.string.create_ask_rule else R.string.create_step_rule)
            b.stepRule.setOnClickListener(null)
        }
        b.stepRule.isClickable = done && !isActive
        if (isActive) {
            if (state.rules.isEmpty()) {
                // 管理员在 Web 上建好或启用规则后，点一下重新取，不用退出 APP
                fillChoices(
                    b.ruleChoices,
                    listOf(
                        Choice(
                            label = getString(if (state.loading) R.string.create_rules_loading else R.string.create_rules_reload),
                            selected = false,
                        ) { if (!state.loading) vm.loadCatalog() },
                    ),
                )
                b.ruleChoices.addView(
                    tagline(getString(if (state.oldBackend) R.string.create_rules_old_backend else R.string.create_no_rules)),
                    0,
                )
                b.ruleChoices.addView(divider(), 0)
                return
            }
            // 与农户、仓库同样的分隔线列表：名称在左（16 / 500），没录基准价的行尾一句琥珀小字
            b.ruleChoices.removeAllViews()
            state.rules.forEachIndexed { i, r ->
                b.ruleChoices.addView(divider())
                b.ruleChoices.addView(
                    listRow(
                        parent = b.ruleChoices,
                        main = SpannableString(r.name).apply {
                            setSpan(NumText.TypefaceSpanCompat(MEDIUM), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        },
                        side = if (r.basePrice == null) getString(R.string.create_no_base_price) else null,
                        selected = r.id == state.ruleId,
                        sideWarn = true,
                    ) { vm.selectRule(r) },
                )
            }
        }
    }

    /**
     * 今日基准价（FB-1）：规则选好、收起后才有。基准价没录写“无基准价”（黄字），按钮是“录入”；
     * 规则今日单独改过行情价时第二行写出来，存了新基准价它就复位。
     */
    private fun renderMarket(b: FragmentCreateBinding, m: Market?) {
        b.marketRow.isVisible = m != null
        if (m == null) return
        val text = SpannableStringBuilder(
            m.basePrice?.let { getString(R.string.create_market, formatNum(it)) } ?: getString(R.string.create_market_none),
        )
        m.rulePrice?.let { own ->
            text.append('\n')
            val start = text.length
            text.append(getString(R.string.create_market_rule, formatNum(own)))
            text.setSpan(AbsoluteSizeSpan(resources.getDimensionPixelSize(R.dimen.text_14)), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(
                ForegroundColorSpan(ContextCompat.getColor(requireContext(), R.color.ink_2)),
                start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        b.marketPrice.text = if (m.basePrice == null) WarnMark.of(requireContext(), text) else text
        b.marketPrice.setTextColor(
            ContextCompat.getColor(requireContext(), if (m.basePrice == null) R.color.warn_ink else R.color.ink),
        )
        b.marketEdit.text = getString(if (m.basePrice == null) R.string.create_market_enter else R.string.create_market_edit)
    }

    /**
     * 改价弹层跟着 [PriceEdit] 走：有就开着并刷新，没有就关。保存中不能关，免得失败的原话没处看。
     * 打开时先取服务器当日与最新价：取到之前按钮写“正在获取基准价”，没取到写“重新获取基准价”，日期也等取到再写。
     */
    private fun renderPriceSheet(state: CreateUiState) {
        val edit = state.priceEdit
        if (edit == null) {
            closePriceSheet()
            return
        }
        val v = priceViews ?: openPriceSheet()
        val m = edit.market
        val specName = m?.specName ?: state.market?.specName.orEmpty()
        if (m == null) {
            v.priceLabel.setParts(getString(R.string.price_sheet_label, specName))
        } else {
            v.priceLabel.setParts(specName, getString(R.string.price_sheet_label, m.date.format(DAY)))
        }
        syncingPrice = true
        if (v.priceInput.text?.toString() != edit.input) {
            v.priceInput.setText(edit.input)
            v.priceInput.setSelection(v.priceInput.text?.length ?: 0)
        }
        syncingPrice = false
        v.priceInput.isEnabled = !edit.saving
        v.priceError.isVisible = edit.error.isNotBlank()
        v.priceError.text = edit.error
        val check = edit.check
        // 还缺什么：弱化样式、写明缺的，点了光标回到输入框（没取到基准价就是重取）；能存：炭黑底“保存”
        v.priceSave.showTodo(check !is PriceInput.Ok)
        v.priceSave.isEnabled = !edit.saving && !edit.loading
        v.priceSave.text = when {
            edit.saving -> getString(R.string.price_sheet_saving)
            edit.loading -> getString(R.string.price_sheet_loading)
            check == null -> getString(R.string.price_sheet_retry)
            check is PriceInput.Blocked -> getString(blockedText(check))
            else -> getString(R.string.price_sheet_save)
        }
        v.head.sheetClose.isEnabled = !edit.saving
        priceSheet?.setCancelable(!edit.saving)
    }

    private fun blockedText(b: PriceInput.Blocked): Int = when (b) {
        PriceInput.Blocked.EMPTY -> R.string.price_sheet_need
        PriceInput.Blocked.NOT_POSITIVE -> R.string.price_sheet_positive
        PriceInput.Blocked.TOO_MANY_DECIMALS -> R.string.price_sheet_decimals
        PriceInput.Blocked.TOO_LARGE -> R.string.price_sheet_too_large
        PriceInput.Blocked.UNCHANGED -> R.string.price_sheet_unchanged
    }

    private fun openPriceSheet(): SheetBasePriceBinding {
        val v = SheetBasePriceBinding.inflate(layoutInflater)
        v.head.sheetTitle.text = getString(R.string.price_sheet_title)
        v.head.sheetClose.setOnClickListener { vm.closePriceEdit() }
        v.priceInput.doAfterTextChanged { if (!syncingPrice) vm.onPriceInput(it?.toString().orEmpty()) }
        v.priceInput.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) onSavePrice()
            id == EditorInfo.IME_ACTION_DONE
        }
        v.priceSave.setOnClickListener { onSavePrice() }
        val sheet = BottomSheetDialog(requireContext(), R.style.ThemeOverlay_Jidan_BottomSheetDialog)
        sheet.setContentView(v.root)
        sheet.setOnCancelListener { vm.closePriceEdit() }
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        sheet.show()
        v.priceInput.requestFocus()
        priceSheet = sheet
        priceViews = v
        return v
    }

    /** 能存就存；没取到今日行情就重取；还缺什么就把光标放回输入框。 */
    private fun onSavePrice() {
        val edit = vm.ui.value.priceEdit ?: return
        when (edit.check) {
            is PriceInput.Ok -> vm.savePrice()
            null -> vm.editPrice()
            else -> priceViews?.let { showKeyboard(it.priceInput) }
        }
    }

    /** 只关弹层、不改状态：页面重建（转屏）时按状态重新打开。 */
    private fun closePriceSheet() {
        priceSheet?.setOnCancelListener(null)
        priceSheet?.dismiss()
        priceSheet = null
        priceViews = null
    }

    private fun renderWarehouseStep(b: FragmentCreateBinding, state: CreateUiState, active: CreateStep?) {
        val done = state.warehouseId != null
        val isActive = active == CreateStep.WAREHOUSE
        b.warehouseList.isVisible = isActive
        b.warehouseSummary.isVisible = done && !isActive
        if (done && !isActive) {
            b.warehouseTitle.text = getString(R.string.create_step_warehouse)
            b.warehouseSummary.text = state.warehouseName
            b.stepWarehouse.setOnClickListener { vm.edit(CreateStep.WAREHOUSE) }
        } else {
            b.warehouseTitle.text = getString(
                if (isActive) R.string.create_ask_warehouse else R.string.create_step_warehouse,
            )
            b.stepWarehouse.setOnClickListener(null)
        }
        b.stepWarehouse.isClickable = done && !isActive
        if (isActive) {
            b.warehouseList.removeAllViews()
            val lastId = requireContext().appContainer().prefs.lastWarehouseId
            state.warehouses.forEachIndexed { i, w ->
                b.warehouseList.addView(divider())
                b.warehouseList.addView(
                    listRow(
                        parent = b.warehouseList,
                        main = bold(w.name),
                        side = if (w.id == lastId) getString(R.string.create_last_warehouse) else null,
                        selected = w.id == state.warehouseId,
                    ) { vm.selectWarehouse(w) },
                )
            }
        }
    }

    // ---------- 步骤条 ----------

    private enum class StepState { TODO, ACTIVE, DONE }

    private class StepViews(
        val card: LinearLayout,
        val rail: ViewStepRailBinding,
        val title: TextView,
        val chev: View,
    )

    private fun stepViews(b: FragmentCreateBinding) = listOf(
        StepViews(b.cardFarmer, b.railFarmer, b.farmerTitle, b.farmerChev),
        StepViews(b.cardRule, b.railRule, b.ruleTitle, b.ruleChev),
        StepViews(b.cardWarehouse, b.railWarehouse, b.warehouseTitle, b.warehouseChev),
    )

    /**
     * 一步的三种样子（原型 .step[data-state]）：
     * 未做：灰圆标、一行灰标题；进行中：勃艮第红实心圆标（当前步骤只靠它标出）、白卡片（细线描边）展开；
     * 做完：炭黑圆标打勾、一行“小标签 + 大值 + ›”，点了改。
     * 圆标的上边距各不相同（12 / 24 / 16dp，各自对准那一步标题的中线），竖线从圆标下沿连到下一步圆标，做完的一段是炭黑的。
     */
    private fun styleStep(v: StepViews, index: Int, state: StepState, last: Boolean, prevDone: Boolean) {
        val ctx = requireContext()
        val r = v.rail
        val circleTop = when (state) {
            StepState.TODO -> 12
            StepState.ACTIVE -> 24
            StepState.DONE -> 16
        }
        (r.railCircle.layoutParams as FrameLayout.LayoutParams).topMargin = dp(circleTop)
        r.railCircle.setBackgroundResource(
            when (state) {
                StepState.TODO -> R.drawable.bg_step_num_todo
                StepState.ACTIVE -> R.drawable.bg_step_num_on
                StepState.DONE -> R.drawable.bg_step_num_done
            },
        )
        r.railCircle.requestLayout()
        r.railNum.text = (index + 1).toString()
        r.railNum.isVisible = state != StepState.DONE
        r.railNum.setTextColor(
            ContextCompat.getColor(ctx, if (state == StepState.TODO) R.color.ink_2 else R.color.on_accent),
        )
        r.railCheck.isVisible = state == StepState.DONE

        r.railLineTop.isVisible = index > 0
        r.railLineTop.layoutParams.height = dp(circleTop)
        r.railLineTop.setBackgroundColor(ContextCompat.getColor(ctx, if (prevDone) R.color.ink else R.color.line))
        r.railLineBottom.isVisible = !last
        (r.railLineBottom.layoutParams as FrameLayout.LayoutParams).topMargin = dp(circleTop + 32)
        r.railLineBottom.setBackgroundColor(
            ContextCompat.getColor(ctx, if (state == StepState.DONE) R.color.ink else R.color.line),
        )
        r.railLineTop.requestLayout()
        r.railLineBottom.requestLayout()

        val lp = v.card.layoutParams as LinearLayout.LayoutParams
        when (state) {
            StepState.ACTIVE -> {
                v.card.background = ContextCompat.getDrawable(ctx, R.drawable.bg_card)
                v.card.setPadding(dp(16), dp(16), dp(16), dp(16))
                lp.topMargin = dp(8)
                lp.bottomMargin = dp(24)
                v.card.minimumHeight = 0
                v.card.gravity = Gravity.TOP
                v.title.setTextAppearance(R.style.TextAppearance_Jidan_StepActive)
                v.title.minHeight = dp(32)
                v.title.setPadding(0, 0, 0, dp(12))
            }
            StepState.DONE -> {
                v.card.background = null
                v.card.setPadding(dp(12), dp(12), 0, dp(12))
                lp.topMargin = 0
                lp.bottomMargin = dp(8)
                v.card.minimumHeight = dp(64)
                v.card.gravity = Gravity.CENTER_VERTICAL
                v.title.setTextAppearance(R.style.TextAppearance_Jidan_StepDone)
                v.title.minHeight = dp(18)
                v.title.setPadding(0, 0, 0, 0)
            }
            StepState.TODO -> {
                v.card.background = null
                v.card.setPadding(dp(12), 0, 0, 0)
                lp.topMargin = 0
                lp.bottomMargin = dp(8)
                v.card.minimumHeight = 0
                v.card.gravity = Gravity.TOP
                v.title.setTextAppearance(R.style.TextAppearance_Jidan_StepTodo)
                v.title.minHeight = dp(56)
                v.title.setPadding(0, 0, 0, 0)
            }
        }
        v.title.gravity = Gravity.CENTER_VERTICAL
        v.card.layoutParams = lp
        v.chev.isVisible = state == StepState.DONE
    }

    /**
     * 步骤卡里列表的细线，每行上面一条（第一条压在标题下）。左右各伸出 12，与 [listRow] 选中、按下的底色同宽
     * （同 Web `.pick`），线和底色的边对齐；字仍与步骤标题同一左缘。
     */
    private fun divider(): View = View(requireContext()).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).also {
            it.marginStart = -dp(12)
            it.marginEnd = -dp(12)
        }
        setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.line))
    }

    private fun tagline(text: String): View {
        val tv = layoutInflater.inflate(R.layout.view_tagline, null, false) as TextView
        tv.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(4) }
        tv.text = text
        tv.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.hint_bg))
        tv.setTextColor(ContextCompat.getColor(requireContext(), R.color.warn_ink))
        return tv
    }

    // ---------- 列表行、选项按钮 ----------

    /**
     * 步骤卡里的一行：文字与步骤标题同一左缘；选中、按下的底色左右各伸出 12，伸进卡片的内边距里，
     * 字不贴着底色的边，底色的左右边与 [divider] 对齐（卡片既不裁子视图，也不裁到内边距，见 fragment_create）。
     * [sideWarn]：行尾小字是“需要处理但不阻断”的提醒（无基准价），12 号琥珀字，前面一个琥珀点（[WarnMark]）。
     */
    private fun listRow(
        parent: LinearLayout,
        main: CharSequence,
        side: String?,
        selected: Boolean,
        sideWarn: Boolean = false,
        onClick: () -> Unit,
    ): View {
        val row = ViewListRowBinding.inflate(layoutInflater, parent, false)
        row.rowRoot.setPaddingRelative(dp(12), row.rowRoot.paddingTop, dp(12), row.rowRoot.paddingBottom)
        (row.rowRoot.layoutParams as ViewGroup.MarginLayoutParams).apply {
            marginStart = -dp(12)
            marginEnd = -dp(12)
        }
        row.rowMain.text = main
        row.rowSide.isVisible = side != null
        row.rowSide.text = if (sideWarn && side != null) WarnMark.of(requireContext(), side) else side
        if (sideWarn) {
            row.rowSide.setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.text_12))
            row.rowSide.setTextColor(ContextCompat.getColor(requireContext(), R.color.warn_ink))
        }
        row.rowRoot.isSelected = selected
        row.rowRoot.setOnClickListener { onClick() }
        return row.root
    }

    private class Choice(
        val label: String,
        val selected: Boolean,
        val onClick: () -> Unit,
    )

    /** 一行放几个：3 个以内各占一格，多了两列；名字长的少放，免得挤成竖条（原型 segCols）。 */
    private fun choiceCols(labels: List<String>): Int {
        val longest = labels.maxOfOrNull { it.codePointCount(0, it.length) } ?: 0
        val cols = if (labels.size <= 3) labels.size else 2
        return when {
            longest > 10 -> 1
            longest > 5 -> minOf(cols, 2)
            else -> cols
        }.coerceAtLeast(1)
    }

    private fun fillChoices(host: LinearLayout, items: List<Choice>) {
        host.removeAllViews()
        val cols = choiceCols(items.map { it.label })
        items.chunked(cols).forEachIndexed { rowIdx, rowItems ->
            val line = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false   // 有的带“有规则”小字、有的不带，按基线对齐会把按钮错开
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).also { if (rowIdx > 0) it.topMargin = dp(8) }
            }
            for (col in 0 until cols) {
                val item = rowItems.getOrNull(col)
                val cell: View = if (item != null) {
                    choiceButton(item, line)
                } else {
                    Space(requireContext()).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 1f) }
                }
                (cell.layoutParams as LinearLayout.LayoutParams).marginStart = if (col == 0) 0 else dp(8)
                line.addView(cell)
            }
            host.addView(line)
        }
    }

    private fun choiceButton(item: Choice, parent: LinearLayout): View {
        val btn = ViewChoiceButtonBinding.inflate(layoutInflater, parent, false).root
        btn.text = item.label
        btn.isSelected = item.selected
        btn.setOnClickListener { item.onClick() }
        return btn
    }

    // ---------- 文字 ----------

    /** 做完一步的值：名称大而粗（TextView 本身是 Text.Value），手机号在下一行，小一档、次级灰。 */
    private fun nameAndPhone(name: String, phone: String?): CharSequence {
        val out = SpannableStringBuilder(name)
        if (!phone.isNullOrBlank()) {
            out.append('\n')
            val start = out.length
            out.append(formatPhone(phone))
            subSpans(out, start, out.length, R.dimen.text_16, bold = false)
        }
        return out
    }

    /** 副行（手机号）：字阶里小一档（[size]，null 不改）、次级灰、Inter 数字；[bold] 为真时用墨色 Inter 600（匹配上的尾号）。 */
    private fun subSpans(out: SpannableStringBuilder, start: Int, end: Int, @DimenRes size: Int?, bold: Boolean) {
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        if (size != null) out.setSpan(AbsoluteSizeSpan(resources.getDimensionPixelSize(size)), start, end, flags)
        out.setSpan(StyleSpan(Typeface.NORMAL), start, end, flags)
        val color = if (bold) R.color.ink else R.color.ink_2
        out.setSpan(ForegroundColorSpan(ContextCompat.getColor(requireContext(), color)), start, end, flags)
        val font = ResourcesCompat.getFont(requireContext(), if (bold) R.font.inter_semibold else R.font.inter_medium)
        if (font != null) out.setSpan(NumText.TypefaceSpanCompat(font), start, end, flags)
    }

    /**
     * 农户行：名称大而粗，下面手机号；尾号搜到的把匹配上的后 4 位加粗，同名的人靠号码区分。
     * [withCode]（按名称找的结果）：副行先写好生意编码，好生意里没填号码的同名农户靠编码区分。
     */
    private fun farmerRowText(f: FarmerDto, query: String, withCode: Boolean = false): CharSequence {
        val phones = if (query.length == 4) {
            f.phones.filter { it.replace("\\D".toRegex(), "").endsWith(query) }
                .ifEmpty { f.matchedPhones.ifEmpty { f.phones.take(1) } }
        } else {
            f.phones.take(1)
        }
        val out = SpannableStringBuilder(f.name)
        out.setSpan(NumText.TypefaceSpanCompat(NumText.SEMIBOLD), 0, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val code = f.hsCode?.takeIf { withCode && it.isNotBlank() }
        if (code != null) {
            out.append('\n')
            val from = out.length
            out.append(code)
            subSpans(out, from, out.length, R.dimen.text_14, bold = false)
        }
        if (phones.isNotEmpty()) {
            out.append(if (code != null) "  " else "\n")
            val start = out.length
            phones.forEachIndexed { i, p ->
                if (i > 0) out.append("  ")
                val from = out.length
                val shown = formatPhone(p)
                out.append(shown)
                subSpans(out, from, out.length, R.dimen.text_14, bold = false)
                val matched = query.length == 4 && p.filter(Char::isDigit).endsWith(query)
                if (matched && shown.length >= 4) subSpans(out, out.length - 4, out.length, null, bold = true)
            }
            if (start == out.length) out.delete(start - 1, start)
        }
        return out
    }

    /** 列表里的名称：600（字阶只有 400 / 500 / 600）。 */
    private fun bold(s: String): CharSequence =
        SpannableString(s).apply { setSpan(NumText.TypefaceSpanCompat(NumText.SEMIBOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /** “136 0351 1234”：等宽数字，三段间距一致。 */
    private fun formatPhone(p: String): CharSequence {
        val d = p.filter(Char::isDigit)
        return NumText.tabular(if (d.length == 11) "${d.substring(0, 3)} ${d.substring(3, 7)} ${d.substring(7)}" else p)
    }

    override fun onResume() {
        super.onResume()
        vm.loadCatalog()
    }

    override fun onDestroyView() {
        closePriceSheet()
        binding = null
        super.onDestroyView()
    }

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.M.d")

        /** 页标题下的今天：两位月日，与 Web 一致（“2026.12.08”）。 */
        val TITLE_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd")

        /** 定价规则行的名称：500。 */
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
