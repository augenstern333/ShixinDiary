package cn.shixin.diary

import org.junit.Assert.*
import org.junit.Test

class DiaryRepositoryTest {
    @Test
    fun draftIdsAreUniqueAndWhitespaceAloneDoesNotCount() {
        val first = Draft.new()
        val second = Draft.new(EntryInput(body = " \n "))
        assertNotEquals(first.id, second.id)
        assertFalse(second.input.hasContent)
        assertTrue(EntryInput(tags = listOf("生活")).hasContent)
    }

    @Test
    fun listBadgeShowsCurrentResultsAndCorrectionsButNeverShowsOldResults() {
        val entry = Entry("diary", "", "test", java.time.LocalDate.of(2026, 11, 29),
            null, emptyList(), emptyList(), 2, "current")
        val predicted = EmotionOverview(entry.id, 2, "current", "SUCCEEDED", null,
            "predicted", "joy", null, null)
        fun badge(overview: EmotionOverview) = entry.analysisBadge(mapOf(entry.id to overview))

        assertEquals("喜悦", badge(predicted))
        assertEquals("期待", badge(predicted.copy(correction = "SET_EMOTION", correctedEmotion = "anticipation")))
        assertEquals("无法判断", badge(predicted.copy(inferenceStatus = "uncertain", primaryEmotion = null)))
        assertEquals("无明显情绪", badge(predicted.copy(correction = "MARK_NO_CLEAR")))
        assertEquals("分析中", badge(predicted.copy(taskState = "RUNNING", inferenceStatus = null, primaryEmotion = null)))
        assertNull(badge(predicted.copy(contentVersion = 1)))
        assertNull(badge(predicted.copy(contentHash = "older")))
        assertNull(entry.copy(isSample = true).analysisBadge(mapOf(entry.id to predicted)))
    }
}
