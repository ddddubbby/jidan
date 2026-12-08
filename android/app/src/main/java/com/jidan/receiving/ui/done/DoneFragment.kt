package com.jidan.receiving.ui.done

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.jidan.receiving.R
import com.jidan.receiving.appContainer
import com.jidan.receiving.core.Jin
import com.jidan.receiving.databinding.FragmentDoneBinding
import com.jidan.receiving.platform.Feedback
import com.jidan.receiving.printing.reprintAction
import com.jidan.receiving.ui.sheets.DevicesSheet
import com.jidan.receiving.ui.sheets.LedgerSheet
import com.jidan.receiving.ui.summary.formatMoney
import com.jidan.receiving.ui.summary.formatNum
import com.jidan.receiving.ui.weigh.DoneUiState
import com.jidan.receiving.ui.weigh.ReceivingNav
import com.jidan.receiving.ui.weigh.ReceivingViewModel
import com.jidan.receiving.ui.widgets.NumText
import com.jidan.receiving.ui.widgets.TextGlue
import com.jidan.receiving.ui.widgets.bindReprint
import com.jidan.receiving.ui.widgets.fitAmount
import kotlinx.coroutines.launch

class DoneFragment : Fragment() {
    private var binding: FragmentDoneBinding? = null
    private val vm: ReceivingViewModel by activityViewModels {
        ReceivingViewModel.Factory(requireContext().appContainer())
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentDoneBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = vm.again()
            },
        )
        b.again.setOnClickListener { vm.again() }
        // 提交后流水只读，只能在弹层里逐张补打（APP-07）
        b.ledgerLine.setOnClickListener {
            LedgerSheet().show(parentFragmentManager, LedgerSheet.TAG)
        }
        if (!Feedback.reducedMotion(requireContext())) {
            b.check.scaleX = 0.85f
            b.check.scaleY = 0.85f
            b.check.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
        }
        Feedback.ok(requireContext())

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.done.collect { render(it) } }
                launch {
                    vm.nav.collect { ev ->
                        if (ev is ReceivingNav.ToCreate) {
                            findNavController().navigate(R.id.action_done_to_create)
                        }
                    }
                }
            }
        }
    }

    private fun render(state: DoneUiState) {
        val b = binding ?: return
        b.name.text = state.farmerName
        if (state.pendingPrice || state.amount == null) {
            b.amountRow.isVisible = false
            b.pendingPrice.isVisible = true
        } else {
            b.amountRow.isVisible = true
            b.pendingPrice.isVisible = false
            val money = formatMoney(state.amount)
            b.amountValue.text = money
            b.amountValue.fitAmount(money.length + 1, insetDp = 2 * 20f + 8f)
        }
        val ctx = requireContext()
        b.ledgerLine.setParts("${state.productName} ${state.specName}".trim(), ledgerCount(state))
        val avg = state.avgJin?.let { formatNum(it) } ?: "—"
        b.sub.setParts(
            NumText.dashes(ctx, getString(R.string.done_avg, avg)),
            state.unitPrice?.let { getString(R.string.done_price, formatNum(it)) },
        )
        b.batch.text = NumText.batch(ctx, state.batchNo)
        val job = state.printJob
        b.printProgress.isVisible = job != null
        if (job != null) {
            b.printProgress.text = getString(R.string.print_progress, job.done, job.total)
        }
        // 没打完的标签接着打，打完（或失败停下）才能再收一单，免得中途把剩下的打断
        b.again.isEnabled = job == null
        b.again.text = if (job != null) {
            getString(R.string.print_progress, job.done, job.total)
        } else {
            getString(R.string.done_again)
        }
        b.reprint.bindReprint(
            action = if (job == null) reprintAction(state.printEnabled, state.unprinted, state.printBlock) else null,
            unprinted = state.unprinted,
            onPrint = { vm.reprintUnprinted() },
            onFixPrinter = { DevicesSheet().show(parentFragmentManager, DevicesSheet.TAG) },
        )
    }

    /**
     * “5 箱 · 460.6 斤”：与称重页、汇总页同一写法，箱、斤 缩小变灰（NumText）。
     * 两段粘成一整段：放不下时只在商品规格后面换行，不把“460.6 斤”单独挤到下一行。
     */
    private fun ledgerCount(state: DoneUiState): CharSequence {
        val ctx = requireContext()
        return SpannableStringBuilder(NumText.row(ctx, state.boxCount.toString(), "箱"))
            .append("${TextGlue.NBSP}·${TextGlue.NBSP}")
            .append(state.totalNetJin?.let { NumText.row(ctx, Jin.of(it).format(), "斤") } ?: NumText.dash(ctx))
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }
}
