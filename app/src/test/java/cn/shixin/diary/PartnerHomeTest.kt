package cn.shixin.diary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartnerHomeTest {
    @Test
    fun strongJoyCanAlsoStartAConversation() {
        val joy = PartnerMoodSignal(EmotionLabel.JOY, false, 0.89)
        val anxious = PartnerMoodSignal(EmotionLabel.ANXIETY, true, null)
        assertNull(careTopic(listOf(joy)))
        assertEquals(EmotionLabel.JOY, careTopic(listOf(joy.copy(confidence = 0.90))))
        assertEquals(EmotionLabel.JOY, careTopic(listOf(joy.copy(corrected = true, confidence = null))))
        assertEquals(EmotionLabel.ANXIETY, careTopic(listOf(joy.copy(confidence = 0.95), anxious)))
    }
    @Test
    fun careRequiresCorrectionOrTwoHighConfidenceResultsOnOneTopic() {
        val anxious = PartnerMoodSignal(EmotionLabel.ANXIETY, false, 0.9)
        val lonely = PartnerMoodSignal(EmotionLabel.LONELINESS, false, 0.95)
        assertNull(careTopic(listOf(anxious)))
        assertNull(careTopic(listOf(anxious, lonely)))
        assertNull(careTopic(listOf(anxious, anxious.copy(confidence = 0.79))))
        assertEquals(EmotionLabel.ANXIETY, careTopic(listOf(anxious, anxious)))
        assertEquals(EmotionLabel.LONELINESS, careTopic(listOf(lonely.copy(corrected = true))))
    }
}
