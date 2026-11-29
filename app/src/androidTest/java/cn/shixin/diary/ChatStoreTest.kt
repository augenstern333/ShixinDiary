package cn.shixin.diary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatStoreTest {
    @Test
    fun interruptedTurnsRetryOnceWithSameIdAndRevocationDiscardsLateReply() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build()
        try {
            val store = ChatStore(db)
            assertNull(store.start("未授权"))
            store.setConsent(true)
            val pending = requireNotNull(store.start("能听我聊一会吗"))
            assertNull(store.start("还没结束"))
            store.recoverInterrupted()
            assertEquals("FAILED", store.history.first().single().state)
            val retry = requireNotNull(store.retry(pending.requestId))
            assertEquals(pending.requestId, retry.requestId)
            assertTrue(store.complete(retry, ChatReply("我在听，喵。", "fixture")))
            assertFalse(store.complete(retry, ChatReply("重复", "fixture")))
            val next = requireNotNull(store.start("那我继续说"))
            assertEquals(listOf(pending.message, "我在听，喵。"), store.recent(next).map { it.content })
            store.setConsent(false)
            assertFalse(store.sendIfAllowed(next) { error("The revoked turn tried to upload") })
            assertFalse(store.complete(next, ChatReply("太迟了", "fixture")))
            store.setConsent(true)
            assertEquals(2, store.history.first().size)
            assertEquals("FAILED", store.history.first().last().state)
        } finally {
            db.close()
        }
    }
}
