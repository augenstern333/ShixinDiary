package cn.shixin.diary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatHttpTest {
    @Test
    fun fixtureHttpPreservesMultiTurnHistoryAndCanRetryWithoutDuplicating() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val token = InstrumentationRegistry.getArguments().getString("chatFixtureSession")
        assumeTrue("Requires the explicit loopback chat test fixture", token != null)
        val context = instrumentation.targetContext
        assertTrue(canReachLocalEmotionService(context))
        val db = Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build()
        try {
            val store = ChatStore(db)
            val client = ChatClient(BuildConfig.CHAT_API_URL)
            store.setConsent(true)
            suspend fun send(turn: ChatTurn): ChatReply =
                checkNotNull(client.send(turn, store.recent(turn), requireNotNull(token)) { store.sendIfAllowed(turn, it) })
            for (index in 1..6) {
                val turn = requireNotNull(store.start("fixture-round-$index"))
                val reply = send(turn)
                assertEquals("fixture-context-${minOf(index - 1, 5)}", reply.text)
                assertEquals("fixture-model", reply.modelId)
                assertTrue(store.complete(turn, reply))
            }
            val turn = requireNotNull(store.start("fixture-retry"))
            val error = try {
                send(turn)
                error("Expected transient failure")
            } catch (failure: ChatFailure) {
                failure
            }
            assertEquals("MODEL_UNAVAILABLE", error.code)
            store.fail(turn, error.code)
            val retry = requireNotNull(store.retry(turn.requestId))
            assertEquals(turn.requestId, retry.requestId)
            assertTrue(store.complete(retry, send(retry)))
            val history = store.history.first()
            assertEquals(7, history.size)
            assertEquals(7, history.mapNotNull { it.replyId }.distinct().size)
            assertTrue(history.all { it.state == "SENT" })
        } finally {
            db.close()
        }
    }
}
