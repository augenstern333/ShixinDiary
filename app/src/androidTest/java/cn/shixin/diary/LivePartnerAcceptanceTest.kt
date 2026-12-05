package cn.shixin.diary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LivePartnerAcceptanceTest {
    @Test
    fun realChatContinuesAndDiaryDataStopsAfterRevocation() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Requires explicit livePartner=true",
            InstrumentationRegistry.getArguments().getString("livePartner") == "true")
        val context = instrumentation.targetContext
        assertTrue("Emulator needs local network access", canReachLocalEmotionService(context))
        val token = requireNotNull(EmotionSession(context, EmotionConsentKind.AGENT_CHAT).token()) {
            "No linked chat service credential on the emulator"
        }
        val connection = ServiceConnection.check(BuildConfig.CHAT_API_URL, token, true)
        assertTrue(connection, connection.startsWith("已连接"))
        val db = Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build()
        try {
            val store = ChatStore(db)
            val client = ChatClient(BuildConfig.CHAT_API_URL)
            store.setConsent(true)

            suspend fun talk(text: String, expectedDiaryContext: Boolean): String {
                val turn = requireNotNull(store.start(text))
                val diaryContext = store.diaryContext(turn)
                assertEquals(expectedDiaryContext, diaryContext != null)
                var receivedDelta = false
                val reply = requireNotNull(client.send(turn, store.recent(turn, diaryContext), token, diaryContext,
                    onPartial = { receivedDelta = true }) { send ->
                    if (diaryContext == null) store.sendIfAllowed(turn, send)
                    else store.sendWithDiaryIfAllowed(turn, diaryContext, send)
                })
                assertTrue("Expected real streamed reply deltas", receivedDelta)
                assertTrue("Expected a reply from a real DeepSeek model", reply.modelId.contains("deepseek", ignoreCase = true))
                assertTrue(store.complete(turn, reply, diaryContext))
                return reply.text
            }

            val chatCode = "CHAT" + UUID.randomUUID().toString().take(8)
            assertTrue(talk("这是虚构的联调测试。记住聊天暗号 $chatCode，并用暗号回答。", false).contains(chatCode, true))
            assertTrue(talk("复述刚才聊天的暗号，只需要暗号。", false).contains(chatCode, true))
            assertTrue(talk("这次请回答「本猫在线」。", false).contains("在线"))
            assertTrue(talk("我还没有告诉你任何私人消息。请简短回复。", false).isNotBlank())
            assertTrue(talk("再次复述本对话最早提到的聊天暗号。", false).contains(chatCode, true))

            val diaryCode = "DIARY" + UUID.randomUUID().toString().take(8)
            val today = LocalDate.now().toString()
            db.dao().putDiary(DiaryRow("acceptance", "虚构验收记录", "我做了软件演示，验收暗号是 $diaryCode。",
                1, "acceptance-hash", null, today, null, 10, 10))
            store.setDiaryConsent(true)
            val question = "请从本次提供的日记中复述验收暗号。如果没有提供日记就说看不到。"
            assertTrue("DeepSeek did not use the authorized test diary",
                talk(question, true).contains(diaryCode, true))
            store.setDiaryConsent(false)
            val revoked = talk(question, false)
            assertFalse("The reply reused diary content after withdrawal", revoked.contains(diaryCode, true))
            assertEquals(7, store.history.first().count { it.state == "SENT" })
        } finally {
            db.close()
        }
    }
}
