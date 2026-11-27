package cn.shixin.diary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DiaryRepositoryTest {
    @Test
    fun savesTrimmedQuickEntryAndRejectsBlankInput() {
        val diary = FakeDiaryRepository()
        assertNull(diary.saveQuick("   "))
        val saved = diary.saveQuick("  今天阳光很好  ")
        assertNotNull(saved)
        assertEquals("今天阳光很好", saved?.body)
    }

    @Test
    fun bodyRevisionRejectsStaleAnalysisAndKeepsManualSelection() {
        val diary = FakeDiaryRepository()
        val first = requireNotNull(diary.saveQuick("今天赢球很开心。"))
        val analysis = EmotionAnalysis(EmotionStatus.PREDICTED, DiaryEmotion.JOY, "test")
        diary.setEmotionAnalysis(first.id, first.bodyRevision, analysis)
        diary.setManualEmotion(first.id, DiaryEmotion.SATISFACTION)

        val renamed = requireNotNull(diary.save(EntryInput(title = "比赛", body = first.body), first.id))
        assertEquals(first.bodyRevision, renamed.bodyRevision)
        assertEquals(analysis, renamed.emotionAnalysis)
        assertEquals(DiaryEmotion.SATISFACTION, renamed.effectiveEmotion)

        val edited = requireNotNull(diary.save(EntryInput(body = "明天要汇报，一直很紧张。"), first.id))
        diary.setEmotionAnalysis(first.id, first.bodyRevision, analysis)
        val current = diary.entries.value.first { it.id == first.id }
        assertEquals(edited.bodyRevision, current.bodyRevision)
        assertNull(current.emotionAnalysis)
        assertEquals(DiaryEmotion.SATISFACTION, current.effectiveEmotion)
    }
}
