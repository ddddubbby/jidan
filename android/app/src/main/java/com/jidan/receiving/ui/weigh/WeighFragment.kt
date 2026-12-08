package com.jidan.receiving.ui.weigh

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.style.ImageSpan
import android.text.style.ReplacementSpan
import android.view.animation.PathInterpolator
import android.widget.TextView
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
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
        b.weight.samples = listOf(NumText.weight(requireContext(), WEIGHT_SAMPLE, "斤"))
        // 右栏三格缩到同一个字号
        listOf(b.countValue, b.totalValue, b.avgValue).let { stats -> stats.forEach { it.group = stats } }
        b.avgValue.squeezeBelow = resources.getDimension(R.dimen.type_caption)
        // 皮重说明总留两行 14 号汉字的高：一箱、合并多箱，折不折行，皮重行都一样高
        b.tareText.minHeight = StaticLayout.Builder
            .obtain("皮\n皮", 0, 3, TextPaint(b.tareText.paint).apply { textSize = resources.getDimension(R.dimen.type_caption) }, Int.MAX_VALUE)
            .setIncludePad(b.tareText.includeFontPadding)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUseLineSpacingFromFallbacks(b.tareText.isFallbackLineSpacing) }
            .build().height + b.tareText.compoundPaddingTop + b.tareText.compoundPaddingBottom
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
                        if (ev is ReceivingNav.ToSummary) {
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

    private var backlight: ValueAnimator? = null
    private var targetColor: Int? = null
    private val easing = PathInterpolator(.23f, 1f, .32f, 1f)

    private fun iconText(label: String, icon: Int): CharSequence {
        val drawable = requireNotNull(ContextCompat.getDrawable(requireContext(), icon))
        drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        return SpannableString(label).apply {
            setSpan(ImageSpan(drawable), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun deviceIcon(view: TextView, chip: StatusChip, normal: Int, alert: Int) {
        if (view.contentDescription == chip.text) return
        view.contentDescription = chip.text
        view.bindChip(chip)
        val busy = chip.tone == StatusTone.BUSY
        view.text = when (chip.tone) {
            StatusTone.OK -> iconText(chip.text, normal)
            StatusTone.BUSY -> iconText(chip.text, R.drawable.ic_weigh_spin)
            else -> SpannableStringBuilder(iconText("!", alert)).append(" ").append(chip.text)
        }
        spin(view, busy)
    }

    private fun spin(view: View, busy: Boolean) {
        view.clearAnimation()
        if (busy && ValueAnimator.areAnimatorsEnabled()) {
            view.startAnimation(android.view.animation.RotateAnimation(0f, 360f,
                android.view.animation.Animation.RELATIVE_TO_SELF, .5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, .5f).apply {
                duration = 900
                repeatCount = android.view.animation.Animation.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
            })
        }
    }

    private fun illuminate(view: View, tone: CardTone) {
        val color = ContextCompat.getColor(view.context, liveBackground(tone))
        if (color == targetColor) return
        val previous = targetColor
        val start = backlight?.animatedValue as? Int ?: previous ?: color
        backlight?.cancel()
        targetColor = color
        val window = view.background.mutate() as GradientDrawable
        if (previous == null || !ValueAnimator.areAnimatorsEnabled()) {
            backlight = null
            window.setColor(color)
            return
        }
        backlight = ValueAnimator.ofArgb(start, color).apply {
            duration = if (tone == CardTone.OK) 120 else 200
            interpolator = easing
            addUpdateListener { window.setColor(it.animatedValue as Int) }
            start()
        }
    }

    private fun renderChips() {
        val b = binding ?: return
        val c = requireContext().appContainer()
        val state = vm.ui.value
        deviceIcon(b.chipScale,
            scaleChip(
                status = c.scale.linkStatus.value,
                batteryLow = c.scale.batteryLow.value,
                lost = state.scaleLost,
            ), R.drawable.ic_weigh_scale, R.drawable.ic_weigh_scale_alert,
        )
        deviceIcon(b.chipPrinter, printerChip(c.printer.linkStatus.value, c.printer.printerStatus.value),
            R.drawable.ic_weigh_printer, R.drawable.ic_weigh_printer_alert)
    }

    private fun render(state: WeighUiState) {
        val b = binding ?: return
        val ctx = requireContext()
        b.title.text = state.farmerName
        // 规格、批次号各自不许从中间断开（原型 .nb）
        fun tag(value: String, icon: Int): CharSequence? = value.takeIf { it.isNotBlank() }?.let {
            SpannableStringBuilder(iconText(" ", icon)).append(" ").append(it)
        }
        val batch = state.batchNo.takeIf { it.isNotBlank() }?.let {
            SpannableString(NumText.batch(ctx, it)).apply {
                setSpan(ForegroundColorSpan(ctx.getColor(R.color.ink_2)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        b.subtitle.setJoined(listOf(
            DotLine.SPACE to tag(state.productName, R.drawable.ic_weigh_egg),
            DotLine.SPACE to tag(state.specName, R.drawable.ic_weigh_box),
            DotLine.SPACE to batch,
        ))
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
        b.phaseText.text = inkEnd(phaseLabel(state))
        b.phaseText.setTextColor(
            ContextCompat.getColor(
                ctx,
                when (state.phase) {
                    WeighPhase.RECORDED -> R.color.on_accent
                    WeighPhase.READY -> R.color.ink
                    WeighPhase.ASK, WeighPhase.HOLD -> R.color.warn_ink
                    WeighPhase.NEGATIVE_ZERO -> R.color.err_ink
                    else -> R.color.ink_2
                },
            ),
        )
        // 主窗背光随阶段切换；断开连接时主窗显示连接操作。
        val tone = if (state.showScaleCard) CardTone.IDLE else state.phase.cardTone()
        illuminate(b.scaleLive, tone)
        val onInk = tone == CardTone.OK
        b.netLabel.setTextColor(ContextCompat.getColor(ctx, if (onInk) R.color.on_accent else R.color.ink_2))
        if (alarms(shownPhase, state.phase)) Feedback.warn(ctx)
        shownPhase = state.phase
        vm.takeSpeech(state)?.let { text ->
            if (state.voice) (voice ?: Voice(ctx).also { voice = it }).say(text)
        }
        val reading = state.displayNet?.format2() ?: "0.00"
        val digitColor = when (tone) {
            CardTone.OK -> R.color.on_accent
            CardTone.WARN -> R.color.warn_ink
            CardTone.ERR -> R.color.err_ink
            CardTone.IDLE -> if (state.phase.numberTone() == NumberTone.PALE) R.color.ink_2 else R.color.ink
        }
        b.weight.setTextColor(ctx.getColor(digitColor))
        b.weight.text = SpannableString(NumText.weight(ctx, reading, "斤", digitColor)).apply {
            setSpan(SevenSegments(), 0, reading.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        b.stableIndicator.isVisible = !state.showScaleCard
        b.stableIndicator.setText(if (state.emptyBox.stable) R.string.weigh_stable_lamp_on else R.string.weigh_stable_lamp_off)
        b.stableIndicator.setTextColor(ctx.getColor(digitColor))
        val cand = state.candidates
        b.askRow.isVisible = cand != null
        if (cand != null && b.askRow.tag != cand) {
            b.askRow.removeAllViews()
            listOf(cand.first, cand.second).forEachIndexed { i, k ->
                val btn = MaterialButton(
                    ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
                )
                btn.stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(ctx, R.animator.weigh_key_press)
                btn.setTextAppearance(R.style.TextAppearance_Jidan_Button)
                btn.elevation = dp(2).toFloat()
                btn.insetTop = 0
                btn.insetBottom = 0
                btn.minimumHeight = resources.getDimensionPixelSize(R.dimen.touch_min)
                btn.strokeColor = ContextCompat.getColorStateList(ctx, R.color.warn_ink)
                btn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .also { if (i == 0) it.marginEnd = dp(4) else it.marginStart = dp(4) }
                btn.text = getString(R.string.weigh_choose_k, k)
                btn.setOnClickListener { vm.chooseK(k) }
                b.askRow.addView(btn)
            }
        }

        b.askRow.tag = cand

        // 皮重行在卡底一直在；还没有皮重（规则没有包装箱）时写“—”，不放按钮：上面的皮重卡片已经摊开
        b.tareRegion.isVisible = state.ready
        // 下发状态只跟着皮重写；还没有皮重时清掉秤里旧皮重的结果不在这一行写（失败时下面有说明和重试）
        val sync = tareSyncChip(state.tareSync).takeIf { state.tare != null }
        val sending = state.tareSync == TareSync.Sending && state.tare != null
        val description = listOfNotNull(getString(R.string.weigh_tare), sync?.text).joinToString(" ")
        if (b.tareKey.contentDescription != description) {
            b.tareKey.contentDescription = description
            b.tareKey.text = iconText(description, if (sending) R.drawable.ic_weigh_spin else R.drawable.ic_weigh_box)
            spin(b.tareKey, sending)
        }
        b.tareText.setJoined(tareText(ctx, state) + (DotLine.SPACE to sync?.takeIf { state.tareSync == TareSync.Pending }?.text))
        // 没有皮重时不放按钮，但位置留着：皮重行各状态同高
        b.changeTare.isInvisible = state.tare == null

        val tareFailed = state.ready && state.tareError.isNotBlank()
        // 皮重没设到秤上：皮重区是当前该做的一步，外圈勃艮第红。红圈往外扩到卡片描边上，替掉这一段的灰边和上面的发丝线，
        // 底边圆角与卡片的圆角重合，转角不露白
        b.tareRegion.background = if (tareFailed) ContextCompat.getDrawable(ctx, R.drawable.bg_tare_ring) else null
        val edge = if (tareFailed) -resources.getDimensionPixelSize(R.dimen.stroke_hairline) else 0
        (b.tareRegion.layoutParams as ViewGroup.MarginLayoutParams).apply {
            if (leftMargin != edge) {
                setMargins(edge, 0, edge, edge)
                b.tareRegion.requestLayout()
            }
        }
        b.tareDivider.isVisible = !tareFailed
        b.tareErrorText.isVisible = tareFailed
        b.retryTare.isVisible = tareFailed
        if (tareFailed) {
            val tare = state.tare
            if (tare != null) {
                b.tareErrorText.text = getString(R.string.weigh_tare_failed, state.tareError)
                b.retryTare.text = getString(R.string.weigh_retry_tare, tare.unit.format())
            } else {
                // 还没选皮重：失败的是清掉秤里上一单留下的皮重
                b.tareErrorText.text = getString(R.string.weigh_clear_tare_failed, state.tareError)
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

        val keys = when {
            state.reweighSeq != null -> b.reweighRow
            cand != null && !state.showScaleCard -> b.askRow
            else -> b.statWindows
        }
        if (b.statWindows.tag !== keys) {
            val previous = b.statWindows.tag as? View
            b.statWindows.tag = keys
            previous?.animate()?.cancel()
            b.statWindows.isInvisible = keys !== b.statWindows
            keys.animate().cancel()
            if (previous != null && ValueAnimator.areAnimatorsEnabled()) {
                if (keys.alpha == 1f) keys.alpha = 0f
                keys.animate().alpha(1f).setDuration(200).setInterpolator(easing).start()
            } else keys.alpha = 1f
        }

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

    /** 称重框右栏的已称、累计、均重（取整值，旁边小字两位小数；没称时“—”），与最近几箱（没称之前留 4 个空位，记一箱填一格，版面不跳）。 */
    private fun renderRecent(b: FragmentWeighBinding, state: WeighUiState) {
        val ctx = requireContext()
        b.countValue.text = NumText.stat(ctx, state.count.toString(), "箱")
        val avg = state.avg(vm.roundRule)
        if (avg == null) {
            b.totalValue.text = NumText.dash(ctx)
            b.avgValue.text = NumText.dash(ctx)
            b.avgValue.squeezed = null
        } else {
            b.totalValue.text = NumText.stat(ctx, state.totalNet.format(), "斤")
            val raw = String.format("%.2f", state.totalNet.toDouble() / state.count)
            // 两位小数平时不小于 12 号；数字要缩到 14 号以下才放得下时，两位小数跟着数字缩（FitText.squeezed）
            b.avgValue.text = avgText(ctx, avg.format(), raw, NumText.AtLeastSizeSpan(AVG_RAW_SCALE, resources.getDimension(R.dimen.type_label)))
            b.avgValue.squeezed = avgText(ctx, avg.format(), raw, RelativeSizeSpan(AVG_RAW_SCALE))
        }
        for (window in listOf(b.countValue, b.totalValue, b.avgValue)) {
            val digits = window.text.takeWhile { it.isDigit() || it == '.' }.length
            if (digits > 0) window.text = SpannableString(window.text).apply {
                setSpan(SevenSegments(0), 0, digits, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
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

    /** 均重：取整值（右栏数字的写法），旁边小字两位小数（次级灰，字号由 [rawSize] 定）。 */
    private fun avgText(ctx: android.content.Context, rounded: String, raw: String, rawSize: RelativeSizeSpan): CharSequence {
        val small = SpannableString(raw)
        small.setSpan(rawSize, 0, raw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        small.setSpan(ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.ink_2)), 0, raw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ResourcesCompat.getFont(ctx, R.font.inter_medium)?.let {
            small.setSpan(NumText.TypefaceSpanCompat(it), 0, raw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return SpannableStringBuilder(NumText.stat(ctx, rounded, "斤")).append(TextGlue.NBSP).append(small)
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
        b.linkRow.isVisible = card
        b.weight.isVisible = !card
        if (card) b.askRow.isVisible = false
        if (!card) return
        val ctx = requireContext()
        b.phaseText.text = scaleChip(c.scale.linkStatus.value, batteryLow = false, lost = state.scaleLost).text
        b.phaseText.setTextColor(ContextCompat.getColor(ctx, if (state.scaleLost) R.color.err_ink else R.color.ink_2))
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

    /** 连接按钮：断开了红字红边白底（方案 C），没连过是炭黑主按钮。 */
    private fun bindLinkAction(btn: MaterialButton, lost: Boolean) {
        val ctx = btn.context
        btn.backgroundTintList = ContextCompat.getColorStateList(ctx, if (lost) R.color.btn_bg_outlined else R.color.btn_bg_primary)
        btn.strokeColor = if (lost) ContextCompat.getColorStateList(ctx, R.color.btn_stroke_danger) else null
        btn.strokeWidth = if (lost) resources.getDimensionPixelSize(R.dimen.stroke_control) else 0
        btn.setTextColor(ContextCompat.getColorStateList(ctx, if (lost) R.color.btn_text_danger else R.color.btn_text_on_accent))
    }

    /**
     * 称重框右上角的状态（原型 live()）：未设皮重 / 读数未稳定 / 空秤 / 第 N 箱已记录 / 待拿下 / 几箱？ / 已稳定。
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

    /** 左栏底色（原型 `.scale[data-state]`）：白＝平常，炭黑＝刚记完，暖卡其＝待拿下或要选几箱，红＝负零点。 */
    private fun liveBackground(tone: CardTone): Int = when (tone) {
        CardTone.IDLE -> R.color.sunken
        CardTone.OK -> R.color.ink
        CardTone.WARN -> R.color.warn_bg
        CardTone.ERR -> R.color.err_bg
    }

    override fun onDestroyView() {
        backlight?.cancel()
        backlight = null
        targetColor = null
        voice?.release()
        voice = null
        binding = null
        super.onDestroyView()
    }

    private companion object {
        const val WEIGHT_SAMPLE = "888.88"
        const val RECENT_SLOTS = 4

        /** 均重旁边两位小数的字号：约 12 号（右栏数字 20 号的 0.6 倍）。 */
        const val AVG_RAW_SCALE = 0.6f
    }
}

/** Paints the signed value in fixed LCD slots; text and units remain accessible. */
private class SevenSegments(private val minimumSlots: Int = 6) : ReplacementSpan() {
    private val masks = intArrayOf(119, 36, 93, 109, 46, 107, 123, 37, 127, 111)

    private fun slots(text: CharSequence) = text.toString().padStart(minimumSlots)

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        val value = slots(text.subSequence(start, end))
        return kotlin.math.ceil(paint.textSize * (.57f * value.count { it != '.' } + .2f * value.count { it == '.' })).toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val alpha = paint.alpha
        canvas.save()
        canvas.translate(x, y - paint.textSize * .79f)
        canvas.scale(paint.textSize / 100, paint.textSize / 100)
        for (ch in slots(text.subSequence(start, end))) {
            if (ch == '.') {
                paint.alpha = alpha
                canvas.drawCircle(8f, 75f, 5f, paint)
                canvas.translate(20f, 0f)
                continue
            }
            val mask = ch.digitToIntOrNull()?.let { masks[it] } ?: if (ch == '-' || ch == '−') 8 else 0
            for (i in segments.indices) {
                paint.alpha = if (mask and (1 shl i) != 0) alpha else alpha / 16
                canvas.drawPath(segments[i], paint)
            }
            canvas.translate(57f, 0f)
        }
        paint.alpha = alpha
        canvas.restore()
    }

    companion object {
        private fun bar(x: Float, y: Float, vertical: Boolean): Path {
            val path = Path().apply {
                moveTo(0f, 0f); lineTo(4f, -4f); lineTo(30f, -4f)
                lineTo(34f, 0f); lineTo(30f, 4f); lineTo(4f, 4f); close()
            }
            if (vertical) path.transform(android.graphics.Matrix().apply { setRotate(90f) })
            path.offset(x, y)
            return path
        }
        private val segments = arrayOf(bar(7f, 3f, false), bar(4f, 6f, true), bar(44f, 6f, true),
            bar(7f, 42f, false), bar(4f, 44f, true), bar(44f, 44f, true), bar(7f, 81f, false))
    }
}
