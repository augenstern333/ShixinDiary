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
}
