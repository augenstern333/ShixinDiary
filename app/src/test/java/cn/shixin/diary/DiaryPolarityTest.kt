package cn.shixin.diary

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class DiaryPolarityTest {
    @Test
    fun coarseResultHasItsOwnLaneAndDoesNotBecomeASpecificEmotion() {
        val entry = entry("又可以喝奶茶了，好耶！")
        val model = overview(entry)
        val result = entry.effectiveDiaryEmotion(mapOf(entry.id to model))
        assertEquals("偏正向", result.badgeTitle)
        assertEquals(DiaryPolarity.POSITIVE, result.polarity)
        assertEquals(DiaryEmotionSource.POLARITY_RULE, result.polaritySource)
        assertNull(result.label)
        assertNull(result.modelConfidence)
        assertEquals(InferenceStatus.UNCERTAIN, result.status)

        val records = ReviewRecords(listOf(entry), samplesAvailable = false)
        assertEquals(mapOf("具体情绪不确定" to 1), records.emotionBuckets(mapOf(entry.id to model)))
        assertEquals(mapOf("偏正向" to 1), records.polarityBuckets(mapOf(entry.id to model)))
    }

    @Test
    fun correctionAndCurrentBodyWinOverEarlierResults() {
        val entry = entry("又要上学了，好痛苦。")
        val model = overview(entry)
        fun result(row: EmotionOverview) = entry.effectiveDiaryEmotion(mapOf(entry.id to row))
        assertEquals(DiaryPolarity.NEGATIVE, result(model).polarity)
        assertEquals("焦虑", result(model.copy(correction = "SET_EMOTION", correctedEmotion = "anxiety")).badgeTitle)
        assertNull(result(model.copy(correction = "MARK_NO_CLEAR")).polarity)
        assertEquals(DiaryPolarity.NEGATIVE, result(model.copy(correction = "CLEAR_CORRECTION")).polarity)
        assertEquals("偏负向", result(model.copy(contentVersion = 1, correction = "MARK_NO_CLEAR")).badgeTitle)
        val changed = entry.copy(body = "今天是阴天，好冷", contentVersion = 3, contentHash = "new")
        assertNull(changed.effectiveDiaryEmotion(mapOf(entry.id to model)).polarity)
        val explicit = entry.copy(body = "今天终于完成了作业，好开心")
        assertEquals("喜悦", explicit.effectiveDiaryEmotion(emptyMap()).badgeTitle)
        assertNull(entry("我很期待").effectiveDiaryEmotion(emptyMap()).polarity)
    }

    @Test
    fun developmentExamplesAndContrastCases() {
        val examples = mapOf(
            "今天和朋友出去玩，好好玩" to DiaryPolarity.POSITIVE,
            "无限暖暖好玩！" to DiaryPolarity.POSITIVE,
            "这个小游戏不好玩。" to DiaryPolarity.NEGATIVE,
            "等了半天却被放鸽子，心都凉了。" to DiaryPolarity.NEGATIVE,
            "今天是阴天，好冷" to null,
            "同学说：“太好玩了。”" to null,
            "同学约了郊游，好耶。" to null,
            "她很期待，但我觉得并不好玩。" to null,
            "我没有觉得好痛苦。" to null,
            "电脑又蓝屏了，好耶！" to null,
            "这个游戏好好玩，可回家以后好痛苦。" to null
        )
        for ((text, expected) in examples) {
            assertEquals(text, expected, entry(text).effectiveDiaryEmotion(emptyMap()).polarity)
        }
    }

    private fun entry(body: String) = Entry("diary", "", body, LocalDate.of(2026, 11, 30),
        null, emptyList(), emptyList(), 2, "current")

    private fun overview(entry: Entry) = EmotionOverview(entry.id, entry.contentVersion, entry.contentHash,
        "SUCCEEDED", null, "uncertain", null, null, null, 0.62)
}
