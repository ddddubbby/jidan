package com.jidan.receiving.data

import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.Session
import com.jidan.receiving.core.Tare
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 不碰 Android 文件：只验 Session JSON 与 P6-5 草稿契约一致。 */
class SessionStoreRoundTripTest {
    @Test
    fun draftRoundTripKeepsManual() {
        var s = Session(
            batchNo = "SG20261116-1",
            farmer = Pick(1, "李四"),
            product = Pick(2, "粉蛋"),
            spec = Pick(3, "360枚/箱"),
            warehouse = Pick(4, "一号库"),
            tare = Tare(Jin.of(2.0), "2号箱"),
        )
        s = s.addManual(Jin.of(46.0)).editManual(1, Jin.of(52.8))
        val again = Session.fromJson(s.toJson())
        assertEquals(s, again)
        assertTrue(again.boxes[0].manual)
        assertEquals(Jin.of(52.8), again.boxes[0].net)
    }

    @Test
    fun draftRoundTripKeepsW0AndOldDraftStillReads() {
        val s = Session(
            batchNo = "SG20261116-1",
            farmer = Pick(1, "李四"), product = Pick(2, "粉蛋"), spec = Pick(3, "360枚/箱"), warehouse = Pick(4, "一号库"),
            tare = Tare(Jin.of(2.0), "2号箱"), stdNet = Jin.of(45.0),
        ).addManual(Jin.of(46.0))
        val text = s.toJson()
        assertEquals(s, Session.fromJson(text))
        assertEquals(Jin.of(45.0), Session.fromJson(text).stdNet)

        // 旧版本写的草稿没有 stdNet 键
        val old = text.replace(Regex(",\"stdNet\":\\d+"), "")
        assertTrue("stdNet" !in old, old)
        val back = Session.fromJson(old)
        assertEquals(null, back.stdNet)
        assertEquals(s.copy(stdNet = null), back)
    }

    private fun timed() = Session(
        batchNo = "SG20261202-1",
        farmer = Pick(1, "李四"), product = Pick(2, "粉蛋"), spec = Pick(3, "360枚/箱"), warehouse = Pick(4, "一号库"),
        tare = Tare(Jin.of(2.0), "2号箱"),
    ).addManual(Jin.of(46.0), weighedAt = 1_796_169_665_000).addManual(Jin.of(45.5), weighedAt = 1_796_169_672_000)

    @Test
    fun draftKeepsEachBoxsWeighingTime() {
        val s = timed()
        val back = File.createTempFile("draft", ".json").let { f ->
            try {
                SessionStore(f).save(s)
                SessionStore(f).load()
            } finally {
                f.delete()
            }
        }
        assertEquals(s, back)
        assertEquals(listOf(1_796_169_665_000, 1_796_169_672_000), back?.boxes?.map { it.weighedAt })
    }

    @Test
    fun draftWrittenBeforeWeighingTimesStillLoadsWithoutTimes() {
        val s = timed()
        // 改版前的草稿：每箱没有 weighedAt 键
        val old = s.toJson().replace(Regex(",\"weighedAt\":\\d+"), "")
        assertTrue("weighedAt" !in old, old)
        val f = File.createTempFile("draft", ".json")
        try {
            f.writeText(old)
            val back = SessionStore(f).load()
            assertEquals(s.copy(boxes = s.boxes.map { it.copy(weighedAt = null) }), back)
            assertTrue(f.exists(), "读得懂的旧草稿不能当损坏删掉")
        } finally {
            f.delete()
        }
    }
}
