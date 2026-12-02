package com.jidan.receiving.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** FB-13b：每箱记下称重那一刻，各种来箱方式各取哪一刻。 */
class SessionWeighedAtTest {

    private val start = Session(
        batchNo = "SG20261202-1",
        farmer = Pick(1, "李四"), product = Pick(2, "粉蛋"), spec = Pick(3, "360枚/箱"), warehouse = Pick(4, "一号库"),
        tare = Tare(Jin.of(2.0), "2号包装箱"),
    )

    /** 一次放 [k] 箱、每箱净重 46.5、皮重 2。 */
    private fun weighing(k: Int) = Weighing(
        k = k, platform = Jin(4850 * k), tareUnit = Jin(200), tareTotal = Jin(200 * k), net = Jin(4650 * k),
    )

    private val t1 = 1_796_169_665_000L
    private val t2 = t1 + 7_000
    private val t3 = t1 + 12_000

    @Test
    fun boxesPutOnTogetherShareTheMomentTheyWereRecorded() {
        val s = start.apply(WeighOutcome.Recorded(weighing(2)), weighedAt = t1)
        assertEquals(listOf(t1, t1), s.boxes.map { it.weighedAt })
    }

    @Test
    fun reweighTakesTheReweighMomentForThatBoxOnly() {
        val s = start.apply(WeighOutcome.Recorded(weighing(2)), weighedAt = t1)
            .apply(WeighOutcome.Replaced(1, weighing(1)), weighedAt = t2)
        assertEquals(listOf(t2, t1), s.boxes.map { it.weighedAt })
    }

    @Test
    fun manualAddTakesTheEntryMoment() {
        val s = start.apply(WeighOutcome.Recorded(weighing(1)), weighedAt = t1).addManual(Jin.of(46.0), weighedAt = t3)
        assertEquals(listOf(t1, t3), s.boxes.map { it.weighedAt })
    }

    @Test
    fun manualEditAndRegroupKeepTheWeighingTime() {
        val s = start.apply(WeighOutcome.Recorded(weighing(2)), weighedAt = t1)
        assertEquals(listOf(t1, t1), s.editManual(2, Jin.of(52.8)).boxes.map { it.weighedAt })
        assertEquals(listOf(t1, t1, t1), s.regroup(1, 3).boxes.map { it.weighedAt })
    }

    @Test
    fun deleteKeepsTheTimesOfTheRest() {
        val s = start.apply(WeighOutcome.Recorded(weighing(1)), weighedAt = t1)
            .apply(WeighOutcome.Recorded(weighing(1)), weighedAt = t2)
            .addManual(Jin.of(46.0), weighedAt = t3)
            .delete(2)
        assertEquals(listOf(1, 2), s.boxes.map { it.seq })
        assertEquals(listOf(t1, t3), s.boxes.map { it.weighedAt })
    }
}
