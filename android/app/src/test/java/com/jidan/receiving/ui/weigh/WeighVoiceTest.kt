package com.jidan.receiving.ui.weigh

import com.jidan.receiving.core.Box
import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.ScaleReading
import com.jidan.receiving.core.SplitBoxes
import com.jidan.receiving.core.Tare
import com.jidan.receiving.core.TareBy
import com.jidan.receiving.core.WeighOptions
import com.jidan.receiving.core.WeighOutcome
import com.jidan.receiving.core.WeighPhase
import com.jidan.receiving.core.WeighingMachine
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * FB-11：称重页什么时候说什么。真跑状态机，每个读数之后像称重页重画那样问一次 [speech]，记下说过的话。
 * 秤是假的（读数直接喂），未经实物验证。
 */
class WeighVoiceTest {

    /** 2 斤的箱、标准净重 45 斤：一箱台面 47 斤。读数就是台面总重（APP 自己扣皮）。 */
    private class Floor {
        val machine = WeighingMachine(WeighOptions(tareBy = TareBy.APP, readingIsNet = false), Jin.of(45.0))
            .apply { setTare(Tare(Jin.of(2.0), "2号箱")) }
        val spoken = mutableListOf<String>()
        private var boxes = emptyList<Box>()
        private var eventText = ""
        private var group = 0
        private var said: WeighPhase? = null
        private var nowMs = 0L

        fun read(platformJin: Double, stable: Boolean = true) {
            when (val out = machine.onReading(ScaleReading(Jin.of(platformJin), stable), nowMs)) {
                is WeighOutcome.Recorded -> {
                    boxes = SplitBoxes.append(boxes, out.weighing.toBoxes(++group, "2号箱"))
                    eventText = "已记录"
                }
                is WeighOutcome.Replaced -> eventText = "第 ${out.seq} 箱已重称"
                null -> Unit
            }
            nowMs += 100
            speech(said, machine.phase, boxes, eventText)?.let {
                said = machine.phase
                spoken += it
            }
        }

        fun place(platformJin: Double = 47.0) {
            read(platformJin, stable = false)
            read(platformJin)
        }

        fun lift() {
            read(20.0, stable = false)
            read(0.0, stable = false)
            read(0.0)
        }
    }

    @Test
    fun placeLiftPlaceSaysEachOnceInOrder() {
        val f = Floor()
        f.read(0.0) // 开单时秤本来就空：不说
        f.read(0.0)

        f.place()
        f.lift()
        f.place()

        assertEquals(listOf("第 1 箱已记录", "空秤", "第 2 箱已记录"), f.spoken)
    }

    @Test
    fun bumpingTheBoxOrTheEmptyScaleDoesNotRepeat() {
        val f = Floor()
        f.read(0.0)
        f.place()
        f.read(47.4, stable = false) // 记上后碰了一下箱子
        f.read(47.0)
        f.lift()
        f.read(0.6, stable = false) // 空秤上碰了一下
        f.read(0.0)

        assertEquals(listOf("第 1 箱已记录", "空秤"), f.spoken)
    }

    @Test
    fun threeBoxesAtOnceSayTheRange() {
        val f = Floor()
        f.read(0.0)
        f.place()
        f.lift()
        f.place(3 * 47.0)

        assertEquals(listOf("第 1 箱已记录", "空秤", "第 2 到 4 箱已记录"), f.spoken)
    }

    @Test
    fun reweighSaysWhichBoxWasReweighed() {
        val f = Floor()
        f.read(0.0)
        f.place()
        f.lift()
        f.machine.startReweigh(1)
        f.place(48.0)

        assertEquals(listOf("第 1 箱已记录", "空秤", "第 1 箱已重称"), f.spoken)
    }
}
