package cn.shixin.diary

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoDiaryTest {
    @Test
    fun usesOriginalSamplesOnRecentDaysAndSupportsLiteralSearch() {
        val today = LocalDate.of(2026, 11, 28)
        val samples = demoDiaries(today)

        assertEquals(listOf(
            "忙碌但充实的一天",
            "一个放松又充电的周末",
            "有点疲惫的一天",
            "意外的小惊喜"
        ), samples.map { it.title })
        assertEquals((0L..3L).map(today::minusDays), samples.map { it.date })
        assertEquals(4, samples.map { it.id }.toSet().size)
        assertTrue(samples.all { it.isSample && it.images.isEmpty() })
        assertEquals(listOf("满足", "喜悦", "无明显情绪", "感动"), samples.map { it.analysisBadge(emptyMap()) })
        assertEquals(listOf(samples[0]), samples.matchDemoDiaries(" 图书馆 "))
        assertTrue(samples.matchDemoDiaries("%").isEmpty())
    }

    @Test
    fun mergesSamplesWithoutHidingPersonalDiariesOrReorderingThemOnTheSameDay() {
        val today = LocalDate.of(2026, 11, 28)
        val samples = demoDiaries(today)
        val first = samples[0].copy(id = "personal-1", isSample = false)
        val second = first.copy(id = "personal-2")
        val earlier = first.copy(id = "personal-3", date = today.minusDays(2))
        val personal = listOf(first, second, earlier)

        val result = personal.withDemoDiaries(samples)
        assertEquals(listOf(first, second, samples[0], samples[1], earlier, samples[2], samples[3]), result)
        assertEquals(personal, personal.withDemoDiaries(emptyList()))
        assertFalse(result.first().isSample)
    }

    @Test
    fun reviewIncludesPersonalAndSampleDiariesByDefaultAndCanShowOnlyPersonalDiaries() {
        val today = LocalDate.of(2026, 11, 28)
        val samples = demoDiaries(today)
        val personal = samples.first().copy(id = "personal", isSample = false)
        val old = personal.copy(id = "old", date = today.minusWeeks(2))
        val weekStart = today.minusDays(5)
        val weekEnd = weekStart.plusDays(7)

        val week = selectReviewRecords(listOf(personal, old), samples, weekStart, weekEnd, false)
        assertEquals(listOf(personal) + samples, week.entries)
        assertEquals(
            mapOf("未分析" to 1, "满足" to 1, "喜悦" to 1, "无明显情绪" to 1, "感动" to 1),
            week.emotionBuckets(emptyMap())
        )

        val month = selectReviewRecords(listOf(personal, old), samples, today.withDayOfMonth(1), today.plusDays(3), false)
        assertEquals(listOf(personal) + samples + old, month.entries)
        assertEquals(6, month.emotionBuckets(emptyMap()).values.sum())

        val personalWeek = selectReviewRecords(listOf(personal, old), samples, weekStart, weekEnd, true)
        assertEquals(listOf(personal), personalWeek.entries)
        assertEquals(mapOf("未分析" to 1), personalWeek.emotionBuckets(emptyMap()))

        val emptyWeek = selectReviewRecords(emptyList(), samples, weekStart, weekEnd, false)
        assertEquals(samples, emptyWeek.entries)
    }
}
