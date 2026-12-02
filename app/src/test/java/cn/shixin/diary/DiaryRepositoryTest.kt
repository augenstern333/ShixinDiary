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
    fun clearCurrentSelfReportsUseNormalLabelsInListsAndReview() {
        val current = Entry("diary", "", "好多作业，真的做得完吗？好焦虑", java.time.LocalDate.of(2026, 11, 30),
            null, emptyList(), emptyList(), 2, "current")
        val model = EmotionOverview(current.id, 2, "current", "SUCCEEDED", null,
            "uncertain", null, null, null)
        val outcomes = mapOf(current.id to model)

        assertEquals("焦虑", current.analysisBadge(outcomes))
        assertEquals("焦虑", current.analysisBadge(emptyMap()))
        assertEquals(mapOf("焦虑" to 1), listOf(current).emotionBuckets(outcomes))
        assertEquals("焦虑", current.copy(body = "好焦虑，作业根本做不完。").analysisBadge(outcomes))
        assertEquals("焦虑", current.copy(body = "虽然通过了考试，但我现在很焦虑。").analysisBadge(outcomes))
        assertEquals("喜悦", current.copy(body = "今天真的很开心！").analysisBadge(outcomes))
        assertEquals("喜悦", current.copy(body = "朋友顺利通过了考试，我也好开心。").analysisBadge(outcomes))
        assertEquals("焦虑", current.analysisBadge(mapOf(current.id to model.copy(
            inferenceStatus = "predicted", primaryEmotion = "confusion", confidence = 0.95
        ))))
        assertEquals("悲伤", current.analysisBadge(mapOf(current.id to model.copy(
            correction = "SET_EMOTION", correctedEmotion = "sadness"
        ))))
        assertEquals("无明显情绪", current.analysisBadge(mapOf(current.id to model.copy(correction = "MARK_NO_CLEAR"))))
        assertEquals("焦虑", current.analysisBadge(mapOf(current.id to model.copy(correction = "CLEAR_CORRECTION"))))
        assertEquals("焦虑", current.analysisBadge(mapOf(current.id to model.copy(
            contentVersion = 1, correction = "MARK_NO_CLEAR"
        ))))
    }

    @Test
    fun ambiguousOrNonCurrentExpressionsDoNotOverrideTheModel() {
        val entry = Entry("diary", "", "", java.time.LocalDate.of(2026, 11, 30),
            null, emptyList(), emptyList(), 2, "current")
        val model = EmotionOverview(entry.id, 2, "current", "SUCCEEDED", null,
            "uncertain", null, null, null)
        val examples = listOf(
            "我不焦虑。",
            "朋友说她好焦虑。",
            "同学明天要答辩，好焦虑。",
            "她今天要答辩，我看她好焦虑。",
            "朋友说：我好焦虑。",
            "书里写着「我好焦虑」。",
            "昨天很焦虑，今天好多了。",
            "昨晚考试，我好焦虑，今天感觉好多了。",
            "我又开心又难过。",
            "我好开心，但我也很难过。",
            "我好焦虑吗？",
            "我好焦虑？其实没有。",
            "好开心啊，电脑又蓝屏了。"
        )
        for (text in examples) {
            assertEquals(text, "无法判断", entry.copy(body = text).analysisBadge(mapOf(entry.id to model)))
        }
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
