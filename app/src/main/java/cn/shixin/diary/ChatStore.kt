package cn.shixin.diary

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val CAT_PERSONA = "cat-v1"
internal const val CHAT_MAX_INPUT = 1600

@Entity(tableName = "chat_turns", indices = [Index(value = ["requestId"], unique = true)])
internal data class ChatTurn(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val sessionId: String,
    val requestId: String,
    val message: String,
    val createdAt: Long,
    val consentRevision: Long,
    val attempt: Int = 1,
    val state: String = "SENDING",
    val reply: String? = null,
    val replyId: String? = null,
    val repliedAt: Long? = null,
    val modelId: String? = null,
    val error: String? = null,
    val retryAt: Long = 0,
    val persona: String = CAT_PERSONA
) {
    val createdOn: java.time.LocalDate
        get() = java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
}

internal data class ChatMessage(val role: String, val content: String)
internal data class ChatReply(val text: String, val modelId: String)

@Dao
internal interface ChatDao {
    @Query("SELECT * FROM chat_turns ORDER BY sequence") fun history(): kotlinx.coroutines.flow.Flow<List<ChatTurn>>
    @Query("SELECT sessionId FROM chat_turns ORDER BY sequence LIMIT 1") suspend fun session(): String?
    @Query("SELECT * FROM chat_turns WHERE requestId = :id") suspend fun turn(id: String): ChatTurn?
    @Query("SELECT EXISTS(SELECT 1 FROM chat_turns WHERE state = 'SENDING')") suspend fun sending(): Boolean
    @Query("""
        SELECT * FROM chat_turns WHERE sessionId = :session AND sequence < :before
        AND state = 'SENT' AND reply IS NOT NULL ORDER BY sequence DESC LIMIT 5
    """)
    suspend fun previous(session: String, before: Long): List<ChatTurn>
    @Insert suspend fun insert(turn: ChatTurn): Long
    @Update suspend fun update(turn: ChatTurn)
    @Query("UPDATE chat_turns SET state = 'FAILED', error = :reason, retryAt = 0 WHERE state = 'SENDING'")
    suspend fun interrupt(reason: String)
}

internal class ChatStore(private val database: DiaryDatabase) {
    private val dao = database.chatDao()
    private val sendGate = Mutex()
    private val chatPurpose = EmotionConsentKind.AGENT_CHAT.key
    val history = dao.history()

    private suspend fun revision(): Long? =
        database.emotionDao().consent(chatPurpose)?.takeIf { it.granted }?.revision

    suspend fun setConsent(granted: Boolean) = sendGate.withLock {
        database.withTransaction {
            val previous = database.emotionDao().consent(chatPurpose)
            if (previous?.granted == granted) return@withTransaction
            database.emotionDao().putConsent(OnlineConsent(chatPurpose, granted, (previous?.revision ?: 0) + 1))
            if (!granted) dao.interrupt("CONSENT_REQUIRED")
        }
    }

    suspend fun recoverInterrupted() = database.withTransaction { dao.interrupt("INTERRUPTED") }

    suspend fun start(message: String): ChatTurn? = database.withTransaction {
        if (message.isBlank() || message.length > CHAT_MAX_INPUT || dao.sending()) return@withTransaction null
        val revision = revision() ?: return@withTransaction null
        val turn = ChatTurn(sessionId = dao.session() ?: UUID.randomUUID().toString(),
            requestId = UUID.randomUUID().toString(), message = message,
            createdAt = System.currentTimeMillis(), consentRevision = revision)
        turn.copy(sequence = dao.insert(turn))
    }

    suspend fun retry(id: String): ChatTurn? = database.withTransaction {
        if (dao.sending()) return@withTransaction null
        val revision = revision() ?: return@withTransaction null
        val old = dao.turn(id) ?: return@withTransaction null
        if (old.state != "FAILED" || old.retryAt > System.currentTimeMillis()) return@withTransaction null
        old.copy(state = "SENDING", error = null, retryAt = 0, consentRevision = revision, attempt = old.attempt + 1)
            .also { dao.update(it) }
    }

    suspend fun recent(turn: ChatTurn): List<ChatMessage> {
        var remaining = 7500 - turn.message.toByteArray(Charsets.UTF_8).size
        val selected = mutableListOf<ChatTurn>()
        for (earlier in dao.previous(turn.sessionId, turn.sequence)) {
            val reply = checkNotNull(earlier.reply)
            val size = earlier.message.toByteArray(Charsets.UTF_8).size + reply.toByteArray(Charsets.UTF_8).size
            if (size > remaining) break
            remaining -= size
            selected.add(earlier)
        }
        return selected.asReversed().flatMap {
            listOf(ChatMessage("user", it.message), ChatMessage("assistant", checkNotNull(it.reply)))
        }
    }

    suspend fun sendIfAllowed(turn: ChatTurn, send: suspend () -> Unit): Boolean = sendGate.withLock {
        if (!database.withTransaction { current(turn) != null }) return@withLock false
        send()
        true
    }

    suspend fun complete(turn: ChatTurn, result: ChatReply): Boolean = database.withTransaction {
        val row = current(turn) ?: return@withTransaction false
        dao.update(row.copy(state = "SENT", reply = result.text, replyId = UUID.randomUUID().toString(),
            repliedAt = System.currentTimeMillis(), modelId = result.modelId))
        true
    }

    suspend fun fail(turn: ChatTurn, code: String, retryAfterMs: Long = 0) = database.withTransaction {
        val row = current(turn) ?: return@withTransaction
        dao.update(row.copy(state = "FAILED", error = code, retryAt = System.currentTimeMillis() + retryAfterMs))
    }

    private suspend fun current(turn: ChatTurn): ChatTurn? = dao.turn(turn.requestId)?.takeIf {
        it.state == "SENDING" && it.attempt == turn.attempt && it.consentRevision == turn.consentRevision
            && revision() == turn.consentRevision
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chat_turns (
                sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL,
                requestId TEXT NOT NULL, message TEXT NOT NULL, createdAt INTEGER NOT NULL,
                consentRevision INTEGER NOT NULL, attempt INTEGER NOT NULL, state TEXT NOT NULL,
                reply TEXT, replyId TEXT, repliedAt INTEGER, modelId TEXT, error TEXT,
                retryAt INTEGER NOT NULL, persona TEXT NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_chat_turns_requestId ON chat_turns (requestId)")
    }
}
