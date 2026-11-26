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
}
