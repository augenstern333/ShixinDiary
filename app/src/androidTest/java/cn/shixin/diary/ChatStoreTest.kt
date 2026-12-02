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
    fun coarseOnlyDiariesDoNotSupplyAPartnerCareSignal() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build()
        try {
            val store = ChatStore(db)
            store.setConsent(true)
            store.setDiaryConsent(true)
            db.dao().putDiary(DiaryRow("coarse", null, "又要上学了，好痛苦。", 1, "current", null,
                java.time.LocalDate.now().toString(), null, 10, 10))

            val snapshot = requireNotNull(store.homeContext())
            assertEquals(1, snapshot.diaries.length())
            assertFalse(snapshot.diaries.getJSONObject(0).has("effective_emotion"))
            assertTrue(snapshot.moodSignals.isEmpty())
            assertNull(careTopic(snapshot.moodSignals))
        } finally {
            db.close()
        }
    }

    @Test
    fun diaryContextIsLimitedAndNeverReusedAfterEditOrRevocation() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build()
        try {
            val store = ChatStore(db)
            val today = java.time.LocalDate.now()
            repeat(5) { offset ->
                db.dao().putDiary(DiaryRow("d$offset", null, "记事$offset", 1, "hash$offset", null,
                    today.minusDays(offset.toLong()).toString(), null, 10, 10))
            }
            store.setConsent(true)
            val plain = requireNotNull(store.start("普通聊天"))
            assertNull(store.diaryContext(plain))
            store.complete(plain, ChatReply("普通回复", "fixture"))
            store.setDiaryConsent(true)
            val first = requireNotNull(store.start("最近我写了什么？"))
            val snapshot = requireNotNull(store.diaryContext(first))
            assertEquals(3, snapshot.diaries.length())
            assertEquals("记事0", snapshot.diaries.getJSONObject(0).getString("excerpt"))
            assertTrue(store.complete(first, ChatReply("日记内容", "fixture"), snapshot))

            val next = requireNotNull(store.start("继续"))
            assertTrue(store.recent(next, store.diaryContext(next)).any { it.content == "日记内容" })
            db.dao().deleteDiary("d0")
            assertFalse(store.sendWithDiaryIfAllowed(next, snapshot) { error("Deleted diary would upload") })
            assertFalse(store.recent(next, store.diaryContext(next)).any { it.content == "日记内容" })

            store.setDiaryConsent(false)
            assertNull(store.diaryContext(next))
            assertEquals(listOf("普通聊天", "普通回复"), store.recent(next).map { it.content })
        } finally {
            db.close()
        }
    }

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
