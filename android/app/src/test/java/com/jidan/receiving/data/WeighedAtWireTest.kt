package com.jidan.receiving.data

import com.google.gson.Gson
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** FB-13b：称重时间按后端 `LocalDateTime` 的口径写，北京时间、不带时区、到秒（FB-13a 的契约）。 */
class WeighedAtWireTest {

    /** 2026-12-02 08:01:05 北京时间 = 2026-12-02 00:01:05 UTC。 */
    private val at = 1_796_169_665_000L

    @Test
    fun writtenAsBeijingLocalTimeToTheSecond() {
        val s = beijingTime(at)
        assertEquals("2026-12-02T08:01:05", s)
        assertTrue(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}""").matches(s), s)
    }

    @Test
    fun millisecondsAreDroppedNotRoundedUp() {
        assertEquals("2026-12-02T08:01:05", beijingTime(at + 999))
    }

    @Test
    fun beijingDateEvenWhenUtcIsStillTheDayBefore() {
        // 2026-12-01 16:30 UTC 在北京已经是 12 月 2 日 0 点半
        assertEquals("2026-12-02T00:30:00", beijingTime(1_796_142_600_000))
    }

    @Test
    fun phoneInAnotherTimeZoneStillSendsBeijingTime() {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            assertEquals("2026-12-02T08:01:05", beijingTime(at))
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("2026-12-02T08:01:05", beijingTime(at))
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test
    fun requestBodyCarriesTheTimeAndLeavesTheKeyOutWhenUnknown() {
        // 请求体按 Retrofit 的 Gson 转换器同样的方式写出
        val gson = Gson()
        val timed = gson.toJson(SubmitBoxRequest(seq = 1, netJin = 46.5, weighedAt = beijingTime(at)))
        assertTrue("\"weighedAt\":\"2026-12-02T08:01:05\"" in timed, timed)
        // 旧草稿的箱没有时间：不写这个键，后端存空
        val untimed = gson.toJson(SubmitBoxRequest(seq = 1, netJin = 46.5))
        assertFalse("weighedAt" in untimed, untimed)
    }
}
