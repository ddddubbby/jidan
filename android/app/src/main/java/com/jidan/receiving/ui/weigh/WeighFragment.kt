package com.jidan.receiving.ui.weigh

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.google.android.material.button.MaterialButton
import com.jidan.receiving.R
import com.jidan.receiving.SimConsoleHook
import com.jidan.receiving.appContainer
import com.jidan.receiving.core.Box
import com.jidan.receiving.core.EmptyBoxTare
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.WeighPhase
import com.jidan.receiving.databinding.FragmentWeighBinding
import com.jidan.receiving.databinding.ViewBoxRowBinding
import com.jidan.receiving.databinding.ViewBoxSlotBinding
import com.jidan.receiving.device.LinkStatus
import com.jidan.receiving.platform.BluetoothPrompts
import com.jidan.receiving.platform.Feedback
import com.jidan.receiving.platform.Voice
import com.jidan.receiving.printing.reprintAction
import com.jidan.receiving.ui.devices.LinkActionKind
import com.jidan.receiving.ui.devices.label
import com.jidan.receiving.ui.devices.linkAction
import com.jidan.receiving.ui.sheets.BoxSheet
import com.jidan.receiving.ui.sheets.DevicesSheet
import com.jidan.receiving.ui.sheets.LeaveSheet
import com.jidan.receiving.ui.sheets.LedgerSheet
import com.jidan.receiving.ui.sheets.RuleSheet
import com.jidan.receiving.ui.widgets.DotLine
import com.jidan.receiving.ui.widgets.NumText
import com.jidan.receiving.ui.widgets.StatusChip
import com.jidan.receiving.ui.widgets.StatusTone
import com.jidan.receiving.ui.widgets.TextGlue
import com.jidan.receiving.ui.widgets.bindChip
import com.jidan.receiving.ui.widgets.bindEventTone
import com.jidan.receiving.ui.widgets.bindReprint
import com.jidan.receiving.ui.widgets.columnWidth
import com.jidan.receiving.ui.widgets.dp
import com.jidan.receiving.ui.widgets.inkEnd
import com.jidan.receiving.ui.widgets.printerChip
import com.jidan.receiving.ui.widgets.scaleChip
import kotlinx.coroutines.launch

/**
 * 称重框此刻要说的话（FB-11），不说是 null。[said] 是上一句报的状态，还没说过是 null（记在 [ReceivingViewModel]）。
 * 转为“已记录”时说第几箱（重称的说“第 N 箱已重称”）；记完的箱拿下、秤面稳定清空时说“空秤”。
 * 同一状态只说一次：箱子碰一下读数未稳定又回到原状态，不再说；开单时秤本来就空，不说。
 */
fun speech(said: WeighPhase?, now: WeighPhase, boxes: List<Box>, eventText: String): String? = when {
    now == WeighPhase.RECORDED && said != WeighPhase.RECORDED -> {
        val re = reweighedSeq(eventText)
        val r = recordedRange(boxes)
        when {
            re != null -> "第 $re 箱已重称"
            r == null -> "已记录"
            r.first == r.last -> "第 ${r.first} 箱已记录"
            else -> "第 ${r.first} 到 ${r.last} 箱已记录"
        }
    }
    now == WeighPhase.EMPTY && said == WeighPhase.RECORDED -> "空秤"
    else -> null
}

class WeighFragment : Fragment() {
    private var binding: FragmentWeighBinding? = null
    private val prompts = BluetoothPrompts(this)
    private val vm: ReceivingViewModel by activityViewModels {
        ReceivingViewModel.Factory(requireContext().appContainer())
    }

    /** 上一次画的称重框状态：刚转为负零点时报警（[alarms]）。 */
    private var shownPhase: WeighPhase? = null

    /** 第一次要说话时才建，页面销毁时释放。 */
    private var voice: Voice? = null

    /** 主液晶窗的背光：此刻要到的颜色与正在走的渐变（阶段一变就从当前色走过去，可打断）。 */
    private var backlight: ValueAnimator? = null
    private var backlightTo: List<Int>? = null
    private var backlightNow: List<Int>? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentWeighBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        vm.startFromDraft()

        b.back.setOnClickListener { leave() }
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = leave()
            },
        )
        // 放弃提示（底部弹层）选了“放弃这一单”：清掉这一单，退回建单页
        parentFragmentManager.setFragmentResultListener(LeaveSheet.RESULT_KEY, viewLifecycleOwner) { _, result ->
            if (result.getBoolean(LeaveSheet.KEY_ABANDON)) {
                vm.abandon()
                findNavController().navigateUp()
            }
        }
        b.chipScale.setOnClickListener { DevicesSheet().show(parentFragmentManager, DevicesSheet.TAG) }
        b.chipPrinter.setOnClickListener { DevicesSheet().show(parentFragmentManager, DevicesSheet.TAG) }
        b.changeTare.setOnClickListener { vm.toggleEmptyBox() }
        b.changeRule.setOnClickListener {
            if (parentFragmentManager.findFragmentByTag(RuleSheet.TAG) == null) {
                RuleSheet().show(parentFragmentManager, RuleSheet.TAG)
            }
        }
        b.retryTare.setOnClickListener { vm.retryTare() }
        b.startRetry.setOnClickListener { vm.startFromDraft() }
        b.tareWeighBtn.setOnClickListener { vm.weighEmptyBox() }
        b.cancelReweigh.setOnClickListener { vm.cancelReweigh() }
        b.recordBtn.setOnClickListener { vm.pressRecord() }
        b.openLedger.setOnClickListener {
            LedgerSheet().show(parentFragmentManager, LedgerSheet.TAG)
        }
        b.finish.setOnClickListener { vm.onConfirmWeighing() }
        b.scaleCardManual.setOnClickListener {
            BoxSheet.newAdd().show(parentFragmentManager, BoxSheet.TAG)
        }
        // 读数的字号按常见最宽的“888.88 斤”定：读数变长变短时字号不跳，左栏放不下时一起往下缩
        b.weight.samples = listOf(lcdWeight(WEIGHT_SAMPLE))
        // 三个小窗缩到同一个字号
        listOf(b.countValue, b.totalValue, b.avgValue).let { stats -> stats.forEach { it.group = stats } }
        // 皮重说明总留两行 14 号汉字的高：一箱、合并多箱，折不折行，皮重槽都一样高（UI-3 第 7 轮）
        b.tareText.minHeight = StaticLayout.Builder
            .obtain("皮\n皮", 0, 3, TextPaint(b.tareText.paint).apply { textSize = resources.getDimension(R.dimen.type_caption) }, Int.MAX_VALUE)
            .setIncludePad(b.tareText.includeFontPadding)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUseLineSpacingFromFallbacks(b.tareText.isFallbackLineSpacing) }
            .build().height + b.tareText.compoundPaddingTop + b.tareText.compoundPaddingBottom
        // 机身的影子跟着大圆角走（层叠背景给不出圆角轮廓，影子会是直角的）
        b.scalePanel.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, resources.getDimension(R.dimen.weigh_body_round))
            }
        }
        // “称空箱 / 收起”“取消”同一个最小宽：展开收起时字不跳，重称时两个按钮右缘对齐
        val narrow = listOf(R.string.weigh_change_tare, R.string.weigh_change_tare_close, R.string.weigh_cancel_reweigh)
            .maxOf { b.changeTare.columnWidth(getString(it)) }
        b.changeTare.minWidth = narrow
        b.cancelReweigh.minWidth = narrow

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    vm.ui.collect { render(it) }
                }
                // 蓝牙开关、授权、配对变化时，连接卡片上“当前该做的一步”要跟着变
                launch {
                    requireContext().appContainer().bluetoothGate.state.collect { renderScaleCard(vm.ui.value) }
                }
                launch {
                    requireContext().appContainer().scale.pairedId.collect { renderScaleCard(vm.ui.value) }
                }
                // 顶部两颗芯片跟着秤、打印机的连接状态、电量与缺纸开盖变；连接卡片的按钮跟着秤的连接状态、连接中是否太久变
                val c = requireContext().appContainer()
                launch {
                    c.scale.linkStatus.collect {
                        renderChips()
                        renderScaleCard(vm.ui.value)
                    }
                }
                launch { c.linkKeeper.scaleLink.stalled.collect { renderScaleCard(vm.ui.value) } }
                launch { c.scale.batteryLow.collect { renderChips() } }
                launch { c.printer.linkStatus.collect { renderChips() } }
                launch { c.printer.printerStatus.collect { renderChips() } }
                launch {
                    vm.nav.collect { ev ->
                        // 计价回来之前登录已失效时，MainActivity 已回到登录页，这一跳作废
                        val here = findNavController().currentDestination?.id == R.id.weighFragment
                        if (ev is ReceivingNav.ToSummary && here) {
                            findNavController().navigate(R.id.action_weigh_to_summary)
                        }
                    }
                }
            }
        }

        if (b.simHost.childCount == 0) {
            val prefs = requireContext().appContainer().prefs
            SimConsoleHook.attach(
                b.simHost,
                onFill100 = { vm.seedAdaptBoxes() },
                onWorstName = { vm.applyWorstFarmerName() },
                onToggleBigFont = {
                    prefs.simBigFont = !prefs.simBigFont
                    requireActivity().recreate()
                },
                bigFontOn = prefs.simBigFont,
            )
        }
    }

    private fun leave() {
        if (vm.leaveWeigh() == LeaveWeigh.Left) {
            findNavController().navigateUp()
            return
        }
        // 有箱只给两个答案（原型 sheetLeave）：放弃这一单 / 继续称
        if (parentFragmentManager.findFragmentByTag(LeaveSheet.TAG) == null) {
            LeaveSheet().show(parentFragmentManager, LeaveSheet.TAG)
        }
    }

    private fun renderChips() {
        val b = binding ?: return
        val c = requireContext().appContainer()
        val state = vm.ui.value
        val scaleLink = c.scale.linkStatus.value
        b.chipScale.bindDevice(
            scaleChip(status = scaleLink, batteryLow = c.scale.batteryLow.value, lost = state.scaleLost),
            if (scaleLink == LinkStatus.CONNECTED && !state.scaleLost) R.drawable.ic_weigh_scale_linked else R.drawable.ic_weigh_scale,
        )
        val printerLink = c.printer.linkStatus.value
        b.chipPrinter.bindDevice(
            printerChip(printerLink, c.printer.printerStatus.value),
            if (printerLink == LinkStatus.CONNECTED) R.drawable.ic_weigh_printer_linked else R.drawable.ic_weigh_printer,
        )
    }

    /**
     * 设备正常：只留一枚图标，状态写进无障碍说明；不正常（连接中、断开、电量低、缺纸……）：图标加文字，字与底随语气。
     * [icon] 连上时右上角带蓝牙符号，没连上（连接中、断开）时没有。
     */
    private fun TextView.bindDevice(chip: StatusChip, @DrawableRes icon: Int) {
        bindChip(chip)
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        val quiet = chip.tone == StatusTone.OK
        if (quiet) {
            text = null
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
        }
        contentDescription = chip.text
        compoundDrawablePadding = if (quiet) 0 else dp(6)
        TextViewCompat.setCompoundDrawableTintList(
            this, ContextCompat.getColorStateList(context, if (quiet) R.color.ink_2 else chip.tone.ink),
        )
    }

    private fun render(state: WeighUiState) {
        val b = binding ?: return
        val ctx = requireContext()
        b.title.text = state.farmerName
        b.subtitle.text = headerTags(state)
        renderChips()

        // 没取到最新设置、或还在取：不显示称重框，不能称重；失败时按钮直达重试。秤没连上时称重框仍在，左栏是连接操作
        b.startCard.isVisible = !state.ready
        if (!state.ready) {
            val failed = state.error.isNotBlank()
            b.startMsg.text = if (failed) {
                getString(R.string.weigh_start_failed, state.error)
            } else {
                getString(R.string.weigh_start_loading)
            }
            b.startMsg.setTextColor(ContextCompat.getColor(ctx, if (failed) R.color.err_ink else R.color.ink_2))
            b.startRetry.isVisible = !state.loading && failed
        }
        b.scalePanel.isVisible = state.ready || state.showScaleCard

        renderTareCard(b, state)

        b.netLabel.text = when {
            // 负零点、没有皮重（未设皮重）时大数字是秤此刻的读数，不是净重
            state.phase == WeighPhase.NEGATIVE_ZERO || state.phase == WeighPhase.LOCKED -> getString(R.string.weigh_net_scale)
            state.reweighSeq != null -> getString(R.string.weigh_net_reweigh, state.reweighSeq)
            state.k > 1 -> getString(R.string.weigh_net_k, state.k)
            else -> getString(R.string.weigh_net)
        }
        b.phaseText.text = inkEnd(keepSeq(phaseLabel(state)))
        // 主窗背光随阶段换（已记录炭黑反显、待拿下与几箱？琥珀、负零点粉红）；秤没连上时屏暗下来，主窗放连接操作。
        // 字色跟着背光一起渐变（illuminate），这里只给目标色
        val tone = if (state.showScaleCard) CardTone.IDLE else state.phase.cardTone()
        val lcdInk = when (tone) {
            CardTone.OK -> R.color.on_accent
            CardTone.WARN -> R.color.lcd_warn_ink
            CardTone.ERR -> R.color.err_ink
            CardTone.IDLE -> R.color.lcd_ink
        }
        val phaseInk = when {
            !state.showScaleCard -> lcdInk
            state.scaleLost -> R.color.err_ink
            else -> R.color.ink_2
        }
        illuminate(b, if (state.showScaleCard) R.color.lcd_off else liveBackground(tone), lcdInk, phaseInk, quick = tone == CardTone.OK)
        // 稳定灯：秤报稳定时实心，没稳定时空心；秤没连上时不亮
        b.readRow.isInvisible = state.showScaleCard
        b.stableLamp.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (state.emptyBox.stable) R.drawable.ic_weigh_lamp_on else R.drawable.ic_weigh_lamp_off, 0, 0, 0,
        )
        if (alarms(shownPhase, state.phase)) Feedback.warn(ctx)
        shownPhase = state.phase
        vm.takeSpeech(state)?.let { text ->
            if (state.voice) (voice ?: Voice(ctx).also { voice = it }).say(text)
        }
        // 读数与字同色（概念图）：空秤、未稳定靠左栏的阶段词和稳定灯区分，不再把数字调灰；单位“斤”跟着读数的字色
        b.weight.text = lcdWeight(state.displayNet?.format2() ?: "0.00")

        val cand = state.candidates
        val asking = cand != null && !state.showScaleCard
        // 选几箱的两颗键在主窗里展开、收起（250ms，抽屉曲线）；其余时候不做过渡
        if (asking != b.askRow.isVisible) expand(b)
        b.askRow.isVisible = asking
        if (cand != null && b.askRow.tag != cand) {
            b.askRow.tag = cand
            b.askRow.removeAllViews()
            listOf(cand.first, cand.second).forEachIndexed { i, k ->
                val btn = layoutInflater.inflate(R.layout.view_weigh_key_dark, b.askRow, false) as MaterialButton
                btn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .also { if (i == 0) it.marginEnd = dp(6) else it.marginStart = dp(6) }
                btn.text = getString(R.string.weigh_choose_k, k)
                btn.setOnClickListener { vm.chooseK(k) }
                b.askRow.addView(btn)
            }
        }
        if (cand == null) b.askRow.tag = null

        // 皮重行在卡底一直在；还没有皮重（规则没有包装箱）时写“—”，不放按钮：上面的皮重卡片已经摊开
        b.tareRegion.isVisible = state.ready
        // 下发状态只跟着皮重写；还没有皮重时清掉秤里旧皮重的结果不在这一行写（失败时下面有说明和重试）
        b.tareText.setJoined(
            tareText(ctx, state) + (DotLine.SEP to state.tare?.let { tareSyncChip(state.tareSync) }?.let { syncText(ctx, it) }),
        )
        // 没有皮重时不放按钮，但位置留着：皮重行各状态同高
        b.changeTare.isInvisible = state.tare == null

        val tareFailed = state.ready && state.tareError.isNotBlank()
        // 皮重没设到秤上：皮重槽是当前该做的一步，外圈红，下面写原因、按钮直达重新设皮重
        b.tareRegion.setBackgroundResource(if (tareFailed) R.drawable.bg_weigh_groove_err else R.drawable.bg_weigh_groove)
        b.tareErrorText.isVisible = tareFailed
        b.retryTare.isVisible = tareFailed
        if (tareFailed) {
            val tare = state.tare
            if (tare != null) {
                b.tareErrorText.text = gluedLead(getString(R.string.weigh_tare_failed, state.tareError))
                b.retryTare.text = getString(R.string.weigh_retry_tare, tare.unit.format())
            } else {
                // 还没选皮重：失败的是清掉秤里上一单留下的皮重
                b.tareErrorText.text = gluedLead(getString(R.string.weigh_clear_tare_failed, state.tareError))
                b.retryTare.text = getString(R.string.weigh_retry_clear_tare)
            }
        }

        b.reweighRow.isVisible = state.reweighSeq != null
        if (state.reweighSeq != null) {
            val old = state.boxes.firstOrNull { it.seq == state.reweighSeq }
            b.reweighText.setParts(
                getString(R.string.weigh_box, state.reweighSeq),
                old?.let { "原 " + TextGlue.withUnit(it.net.format(), "斤") },
            )
        }

        b.recordBtn.isVisible = state.recordByButton && !state.showScaleCard
        b.recordBtn.isEnabled = state.canPressRecord

        val prevEvent = b.event.text?.toString().orEmpty()
        // 正常记录的反馈是称重框变炭黑、提示音，不另写一行；重称、删除、改箱数才写（原型 record()）。
        // 文字照常放进去，下面靠它判断这一条是不是新的，新的才响提示音
        b.event.text = state.eventText
        b.event.isVisible = showEventLine(state.eventText)
        b.event.bindEventTone(if (state.eventOk) null else StatusTone.WARN)
        if (state.eventText.isNotBlank() && state.eventText != prevEvent) {
            if (state.eventOk) Feedback.ok(ctx) else Feedback.warn(ctx)
        }

        renderRecent(b, state)

        val job = state.printJob
        b.printProgress.isVisible = job != null
        if (job != null) {
            b.printProgressText.text = getString(R.string.print_progress, job.done, job.total)
            b.printBar.max = job.total.coerceAtLeast(1)
            b.printBar.progress = job.done
        }
        // 去向由打印机此刻的状态定：换好纸后按钮立刻变回「补打」，不看上一次失败的文字
        b.reprint.bindReprint(
            action = if (job == null) reprintAction(state.printEnabled, state.unprinted, state.printBlock) else null,
            unprinted = state.unprinted,
            onPrint = { vm.reprintUnprinted() },
            onFixPrinter = { DevicesSheet().show(parentFragmentManager, DevicesSheet.TAG) },
        )
        // 标签预览只在模拟台里（开发规格 11.4）；实机版没有模拟台，称重页上不出现
        SimConsoleHook.showLabelPreview(b.simHost, state.labelPreview)

        b.finish.isEnabled = state.count > 0 && state.reweighSeq == null
        renderScaleCard(state)
    }

    /** 皮重卡片（[TareCard]）：规则没有包装箱时标题加“更换规则”，两种情形下都有“记为皮重”和秤上读数；皮重行的“称空箱”展开时写“收起”。 */
    private fun renderTareCard(b: FragmentWeighBinding, state: WeighUiState) {
        val card = state.tareCard
        b.tareCard.isVisible = card != TareCard.NONE
        // 称空箱展开的卡紧贴在皮重行下面；规则没有包装箱时它是称重框上面挡着的那一步（0.2.2-2.1），留在上面
        if (card != TareCard.NONE) placeTareCard(b, below = card == TareCard.EMPTY_BOX)
        b.noBoxTitle.isVisible = card == TareCard.MISSING_BOX
        b.changeRule.isVisible = card == TareCard.MISSING_BOX
        val open = card == TareCard.EMPTY_BOX
        b.changeTare.text = getString(if (open) R.string.weigh_change_tare_close else R.string.weigh_change_tare)
        b.changeTare.contentDescription =
            getString(if (open) R.string.weigh_change_tare_close_desc else R.string.weigh_change_tare_desc)
        if (card == TareCard.NONE) return
        b.tareWeighBtn.isEnabled = state.emptyBox.available
        // 显示用：负读数写成“−”，数字和“斤”之间不断行
        b.tareReading.text = EmptyBoxTare.reading(state.emptyBox)
            .replace(Regex("-(?=\\d)"), "\u2212")
            .replace(" 斤", "${TextGlue.NBSP}斤")
    }

    private fun placeTareCard(b: FragmentWeighBinding, below: Boolean) {
        val page = b.tareCard.parent as ViewGroup
        if ((page.indexOfChild(b.tareCard) > page.indexOfChild(b.scalePanel)) == below) return
        page.removeView(b.tareCard)
        page.addView(b.tareCard, page.indexOfChild(b.scalePanel) + if (below) 1 else 0)
        (b.tareCard.layoutParams as ViewGroup.MarginLayoutParams).apply {
            topMargin = if (below) dp(8) else 0
            bottomMargin = if (below) 0 else dp(16)
        }
    }

    /** 皮重后面跟着的下发状态（FB-5）：皮重由 APP 扣、不下发时不显示。 */
    private fun tareSyncChip(sync: TareSync): StatusChip? = when (sync) {
        TareSync.ByApp -> null
        TareSync.Pending -> StatusChip(getString(R.string.weigh_tare_pending), StatusTone.BUSY)
        TareSync.Sending -> StatusChip(getString(R.string.weigh_tare_sending), StatusTone.BUSY)
        TareSync.Sent -> StatusChip(getString(R.string.weigh_tare_sent), StatusTone.OK)
        is TareSync.Failed -> StatusChip(getString(R.string.weigh_tare_send_failed), StatusTone.ERR)
    }

    /**
     * 皮重这一行的几段（[DotLine.setJoined]）：“2号包装箱 2 斤”；一次放 k 箱时再接一段“× k = 合计”（原型 live()）。
     * 还没有皮重时是“—”。皮重 14 号墨色，单位用这一行的底（12 号次级灰）。每段整体不断开：窄了在“×”前换行，
     * 不会把“= 6 斤”单独甩到下一行。
     */
    private fun tareText(ctx: android.content.Context, state: WeighUiState): List<Pair<CharSequence, CharSequence>> {
        val ink = ContextCompat.getColor(ctx, R.color.ink)
        val size = resources.getDimensionPixelSize(R.dimen.type_caption)
        val nb = TextGlue.NBSP
        fun strong(part: CharSequence, unit: Boolean = true) = SpannableStringBuilder(part).apply {
            setSpan(AbsoluteSizeSpan(size), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(ink), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (unit) append(nb).append("斤")
        }
        val t = state.tare ?: return listOf(DotLine.SPACE to strong(NumText.dash(ctx), unit = false))
        val each = DotLine.SPACE to strong(TextGlue.noBreak(t.name) + nb + t.unit.format())
        if (state.k <= 1) return listOf(each)
        return listOf(each, DotLine.SPACE to strong("×$nb${state.k}$nb=$nb" + Jin(t.unit.cents * state.k).format()))
    }

    /** “皮重没有设到秤上：原因”：冒号和它前面那句整句不断，折行落在冒号后面。 */
    private fun gluedLead(text: String): String {
        val cut = text.indexOf('：') + 1
        return if (cut <= 0) text else TextGlue.noBreak(text.substring(0, cut)) + text.substring(cut)
    }

    /** 下发状态的字：下发失败红，其余用这一行的底色（次级灰）。 */
    private fun syncText(ctx: android.content.Context, chip: StatusChip): CharSequence {
        if (chip.tone != StatusTone.ERR) return chip.text
        return SpannableString(chip.text).apply {
            setSpan(ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.err_ink)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** 三个统计小窗：已称、累计、均重（取整值在上，两位小数小字在下；没称时“—”），与最近几箱（没称之前留 4 个空位，记一箱填一格，版面不跳）。 */
    private fun renderRecent(b: FragmentWeighBinding, state: WeighUiState) {
        val ctx = requireContext()
        b.countValue.text = lcdStat(NumText.stat(ctx, state.count.toString(), "箱"))
        val avg = state.avg(vm.roundRule)
        // 两位小数那一行总占着位置：有没有均重，三个小窗都一样高
        b.avgRaw.isInvisible = avg == null
        if (avg == null) {
            b.totalValue.text = LcdDigits.apply("\u2014", 1)
            b.avgValue.text = LcdDigits.apply("\u2014", 1)
        } else {
            b.totalValue.text = lcdStat(NumText.stat(ctx, state.totalNet.format(), "斤"))
            b.avgValue.text = lcdStat(NumText.stat(ctx, avg.format(), "斤"))
            val raw = String.format("%.2f", state.totalNet.toDouble() / state.count)
            b.avgRaw.text = LcdDigits.apply(raw, raw.length)
            b.avgRaw.contentDescription = raw
        }
        b.recentList.removeAllViews()
        val warnable = state.printPerBox || state.locked
        state.recent.forEach { box ->
            b.recentList.addView(boxRow(b.recentList, box, state, warnable))
        }
        repeat((RECENT_SLOTS - state.recent.size).coerceAtLeast(0)) {
            b.recentList.addView(ViewBoxSlotBinding.inflate(layoutInflater, b.recentList, false).root)
        }
        b.openLedger.isVisible = state.count > 0
    }

    private fun boxRow(parent: ViewGroup, box: Box, state: WeighUiState, warnable: Boolean): View {
        val r = ViewBoxRowBinding.inflate(layoutInflater, parent, false)
        val ctx = requireContext()
        val unprinted = getString(R.string.weigh_mark_unprinted)
        // 序号列按三位数量、“未打印”那一格按它自己量：每行同宽，净重列吃掉中间的余量，右边的标记槽各行同一左缘
        r.boxSeq.width = r.boxSeq.columnWidth(getString(R.string.weigh_box, 888))
        r.boxMarkCell.minimumWidth = r.boxMark.columnWidth(unprinted)
        r.boxSeq.text = getString(R.string.weigh_box, box.seq)
        r.boxNet.text = NumText.row(ctx, box.net.format(), "斤")
        r.boxManual.isInvisible = !box.manual
        val mark = printMark(state.printEnabled, warnable, box)
        r.boxCheck.isVisible = mark == PrintMark.DONE
        r.boxMark.isVisible = mark == PrintMark.PENDING
        if (mark == PrintMark.PENDING) {
            r.boxMark.text = unprinted
            r.boxMark.setTextColor(ContextCompat.getColor(ctx, R.color.warn_ink))
        }
        r.boxRow.contentDescription = getString(R.string.weigh_box_adjust, box.seq)
        r.boxRow.setOnClickListener {
            BoxSheet.newFor(box.seq).show(parentFragmentManager, BoxSheet.TAG)
        }
        return r.root
    }

    /**
     * 秤没连上或断开：左栏上沿写秤此刻的连接状态（断开了是红字），读数的位置换成当前该做的一个连接操作和“手工加一箱”（原型 screenWeigh）。
     * 右栏、皮重行（0.2.2-2.2）和正在重称的提示行都照常在。断开（连上过又断了）时连接按钮红字红边，没连过的是炭黑主按钮。
     */
    private fun renderScaleCard(state: WeighUiState) {
        val b = binding ?: return
        val c = requireContext().appContainer()
        val card = state.showScaleCard
        // 连接操作与读数叠在同一格里，换着显示：秤断开、连上时主窗不变高
        b.linkRow.isInvisible = !card
        b.linkText.isVisible = card
        if (card) b.askRow.isVisible = false
        if (!card) return
        val ctx = requireContext()
        b.linkText.text = scaleChip(c.scale.linkStatus.value, batteryLow = false, lost = state.scaleLost).text
        val link = c.linkKeeper.scaleLink
        val action = linkAction(c.bluetoothGate, c.scale.linkStatus.value, c.scale.pairedId.value, stalled = link.stalled.value)
        b.scaleCardAction.isVisible = action != LinkActionKind.NONE
        b.scaleCardAction.isEnabled = action != LinkActionKind.CONNECTING
        b.scaleCardAction.text = action.label(isScale = true)
        bindLinkAction(b.scaleCardAction, lost = state.scaleLost)
        b.scaleCardAction.setOnClickListener {
            // 连接上次的秤点了就连；打开蓝牙、允许使用蓝牙点了直达系统页；搜索类去设备弹层选秤
            when {
                action == LinkActionKind.CONNECT_LAST -> link.connectNow()
                !prompts.handle(action) -> DevicesSheet().show(parentFragmentManager, DevicesSheet.TAG)
            }
        }
        b.scaleCardManual.isVisible = state.showManualAdd
    }

    /** 主窗里的连接键：断开（连上过又断了）时浅色键红字，没连过的是深色键。 */
    private fun bindLinkAction(btn: MaterialButton, lost: Boolean) {
        val ctx = btn.context
        btn.setBackgroundResource(if (lost) R.drawable.bg_weigh_key else R.drawable.bg_weigh_key_dark)
        btn.setTextColor(ContextCompat.getColorStateList(ctx, if (lost) R.color.btn_text_danger else R.color.btn_text_on_accent))
    }

    /**
     * 主窗左栏“稳定”下面的阶段词（原型 live()）：未设皮重 / 读数未稳定 / 空秤 / 第 N 箱已记录 / 待拿下 / 几箱？ / 已稳定。
     */
    private fun phaseLabel(state: WeighUiState): String = when (state.phase) {
        WeighPhase.LOCKED -> getString(R.string.weigh_phase_locked)
        WeighPhase.UNSTABLE -> getString(R.string.weigh_phase_unstable)
        WeighPhase.EMPTY -> getString(R.string.weigh_phase_empty)
        WeighPhase.RECORDED -> recordedLabel(state.boxes, state.eventText)
        WeighPhase.HOLD -> getString(R.string.weigh_phase_hold)
        WeighPhase.ASK -> getString(R.string.weigh_phase_ask)
        WeighPhase.READY -> getString(R.string.weigh_phase_ready)
        WeighPhase.NEGATIVE_ZERO -> getString(R.string.weigh_phase_negative_zero)
    }

    /** 左栏窄：“第 3–5 箱已记录”在“箱”后面换行，箱号整段在上一行。 */
    private fun keepSeq(label: String): String {
        val end = label.indexOf('箱')
        return if (label.startsWith("第") && end > 0) label.substring(0, end + 1) + "\n" + label.substring(end + 1) else label
    }

    /** 主窗背光（原型 `.lcd[data-light]`）：灰绿白＝平常，炭黑＝刚记完，琥珀＝待拿下或要选几箱，粉红＝负零点。 */
    private fun liveBackground(tone: CardTone): Int = when (tone) {
        CardTone.IDLE -> R.color.lcd
        CardTone.OK -> R.color.lcd_ok
        CardTone.WARN -> R.color.lcd_warn
        CardTone.ERR -> R.color.lcd_err
    }

    /**
     * 换背光：屏的颜色和屏上的字色（标签、稳定灯、读数与它的淡“8”、阶段词）一起从此刻的颜色走到新颜色，
     * 200ms（转入已记录 120ms，跟着提示音），可被下一次打断。第一次、或系统关了动画时直接换。
     */
    private fun illuminate(b: FragmentWeighBinding, @ColorRes face: Int, @ColorRes ink: Int, @ColorRes phaseInk: Int, quick: Boolean) {
        val ctx = b.root.context
        val to = intArrayOf(face, ink, phaseInk).map { ContextCompat.getColor(ctx, it) }
        if (to == backlightTo) return
        val glass = ((b.scaleLive.background as LayerDrawable).findDrawableByLayerId(R.id.well_face) as GradientDrawable).also { it.mutate() }
        fun paint(c: List<Int>) {
            glass.setColor(c[0])
            b.netLabel.setTextColor(c[1])
            b.stableLamp.setTextColor(c[1])
            TextViewCompat.setCompoundDrawableTintList(b.stableLamp, ColorStateList.valueOf(c[1]))
            b.weight.setTextColor(c[1])
            b.phaseText.setTextColor(c[2])
            b.linkText.setTextColor(c[2])
        }
        val from = backlightNow ?: backlightTo
        backlight?.cancel()
        backlightTo = to
        if (from == null || !ValueAnimator.areAnimatorsEnabled()) {
            backlight = null
            backlightNow = to
            paint(to)
            return
        }
        val argb = ArgbEvaluator()
        backlight = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (quick) 120 else 200
            interpolator = AnimationUtils.loadInterpolator(ctx, R.interpolator.weigh_out)
            addUpdateListener { a ->
                val now = from.indices.map { i -> argb.evaluate(a.animatedFraction, from[i], to[i]) as Int }
                backlightNow = now
                paint(now)
            }
            start()
        }
    }

    /** 选几箱的键在主窗里展开、收起：窗与下面的卡片挪位置，只有两颗键淡入淡出，字不动；250ms 抽屉曲线（UI 规范 3.6）。 */
    private fun expand(b: FragmentWeighBinding) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val page = b.scalePanel.parent as? ViewGroup ?: return
        TransitionManager.beginDelayedTransition(
            page,
            TransitionSet()
                .addTransition(ChangeBounds().excludeTarget(TextView::class.java, true))
                .addTransition(Fade().addTarget(b.askRow))
                .setOrdering(TransitionSet.ORDERING_TOGETHER)
                .setDuration(250)
                .setInterpolator(android.view.animation.PathInterpolator(0.32f, 0.72f, 0f, 1f)),
        )
    }

    /** 主窗读数：七段，只画用到的位（没点亮的笔画不留底，强光下不和读数混）；单位“斤”不另上色，跟着读数的字色（背光渐变时一起变）。 */
    private fun lcdWeight(number: String): CharSequence {
        val text = SpannableStringBuilder(NumText.weight(requireContext(), number, "斤"))
        text.getSpans(0, text.length, ForegroundColorSpan::class.java).forEach(text::removeSpan)
        return LcdDigits.apply(text, number.length)
    }

    /** 小窗里的数：七段。 */
    private fun lcdStat(text: CharSequence): CharSequence = LcdDigits.apply(text, LcdDigits.leading(text))

    /** 顶栏：商品、规格各一枚小标签，后面跟批次号（次级灰）。每枚标签、批次号整段不断开。 */
    private fun headerTags(state: WeighUiState): CharSequence {
        val ctx = requireContext()
        val out = SpannableStringBuilder()
        listOf(state.productName, state.specName).filter { it.isNotBlank() }.forEach { tag ->
            val start = out.length
            out.append(TextGlue.noBreak(tag))
            out.setSpan(
                TagSpan(
                    fill = ContextCompat.getColor(ctx, R.color.tag_bg),
                    ink = ContextCompat.getColor(ctx, R.color.ink),
                    padH = dp(7).toFloat(), padV = dp(3).toFloat(),
                    radius = resources.getDimension(R.dimen.radius_small), gapEnd = dp(6).toFloat(),
                ),
                start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            out.append('\u200B')
        }
        state.batchNo.takeIf { it.isNotBlank() }?.let { out.append(' ').append(SpannableStringBuilder(NumText.batch(ctx, it)).insert(1, "\u2060")) }
        return out
    }

    override fun onDestroyView() {
        backlight?.cancel()
        backlight = null
        backlightTo = null
        backlightNow = null
        voice?.release()
        voice = null
        binding = null
        super.onDestroyView()
    }

    private companion object {
        const val WEIGHT_SAMPLE = "888.88"
        const val RECENT_SLOTS = 4
    }
}
