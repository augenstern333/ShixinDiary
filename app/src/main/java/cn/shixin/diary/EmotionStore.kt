package cn.shixin.diary

import androidx.room.withTransaction
import java.util.UUID
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val EMOTION_MODEL_ID = "emotion_diary_v1"
internal const val EMOTION_SOURCE = "emotion_model_v1"

internal enum class EmotionLabel(val code: String, val title: String, val symbol: String) {
    JOY("joy", "喜悦", "☀"), SATISFACTION("satisfaction", "满足", "✧"), ANTICIPATION("anticipation", "期待", "↗"),
    MOVED("being_moved", "感动", "♡"), AFFECTION("affection", "喜爱", "♥"), CALM("calm", "平静", "○"),
    SADNESS("sadness", "悲伤", "☁"), ANXIETY("anxiety", "焦虑", "◇"), ANGER("anger", "愤怒", "⚡"),
    HURT("hurt_unfairness", "委屈", "☂"), LONELINESS("loneliness", "孤独", "☾"), GUILT("guilt", "内疚", "↶"),
    SURPRISE("surprise", "惊讶", "!"), CONFUSION("confusion", "困惑／迷茫", "?"),
    FATIGUE("fatigue", "劳累", "☾");

    companion object {
        fun fromCode(code: String?): EmotionLabel? = entries.firstOrNull { it.code == code }
    }
}

internal enum class InferenceStatus(val wire: String) {
    PREDICTED("predicted"), NO_CLEAR("no_clear_emotion"), UNCERTAIN("uncertain")
}

internal enum class CorrectionKind { SET_EMOTION, MARK_NO_CLEAR, CLEAR_CORRECTION }
internal enum class EmotionConsentKind(val key: String) {
    EMOTION("allow_emotion_analysis"), AGENT_CHAT("allow_agent_chat"), PARTNER_DIARY("allow_partner_diary"), PARTNER_CARE("allow_partner_care")
}

internal data class EmotionPrediction(
    val status: InferenceStatus,
    val emotion: EmotionLabel?,
    val confidence: Double,
    val modelVersion: String
) {
    init {
        require((status == InferenceStatus.PREDICTED) == (emotion != null))
        require(confidence.isFinite() && confidence in 0.0..1.0 && modelVersion.isNotBlank())
    }
}

internal data class EmotionRequest(val task: EmotionTask, val body: String)

internal sealed interface EmotionClaim {
    data class Ready(val request: EmotionRequest) : EmotionClaim
    data object Wait : EmotionClaim
    data object Inactive : EmotionClaim
}

internal class EmotionStore(private val db: DiaryDatabase) {
    private val dao = db.emotionDao()
    private val sendGate = Mutex()
    val consents = dao.consents()
    fun overview() = dao.overview().map { rows -> rows.associateBy(EmotionOverview::diaryId) }
    fun history(diaryId: String) = dao.history(diaryId)
    suspend fun active() = dao.active()
    suspend fun active(diaryId: String) = dao.active(diaryId)

    suspend fun setConsent(kind: EmotionConsentKind, granted: Boolean): List<String> = sendGate.withLock {
        db.withTransaction {
            val old = dao.consent(kind.key)
            if (old?.granted == granted) return@withTransaction emptyList()
            dao.putConsent(OnlineConsent(kind.key, granted, (old?.revision ?: 0) + 1))
            if (granted || kind != EmotionConsentKind.EMOTION) return@withTransaction emptyList()
            dao.active().map { task ->
                dao.putTask(task.terminal("CANCELED"))
                task.id
            }
        }
    }

    // Runs inside the same Room transaction as the official diary save.
    suspend fun onPublished(row: DiaryRow, bodyChanged: Boolean) {
        if (!bodyChanged) return
        dao.active(row.id)?.let { dao.putTask(it.terminal("SUPERSEDED")) }
        enqueue(row)
    }

    suspend fun request(diaryId: String): EmotionTask? = db.withTransaction {
        val row = db.dao().diary(diaryId)?.row ?: return@withTransaction null
        dao.active(diaryId) ?: enqueue(row)
    }

    private suspend fun enqueue(row: DiaryRow): EmotionTask? {
        val consent = dao.consent(EmotionConsentKind.EMOTION.key) ?: return null
        if (!consent.granted) return null
        val id = UUID.randomUUID().toString()
        return EmotionTask(id, id, row.id, row.contentVersion, row.contentHash, consent.revision).also { dao.putTask(it) }
    }

    suspend fun claim(id: String, now: Long): EmotionClaim = db.withTransaction {
        val task = dao.task(id) ?: return@withTransaction EmotionClaim.Inactive
        if (task.activeSlot == null) return@withTransaction EmotionClaim.Inactive
        val row = validDiary(task)
        if (row == null) {
            dao.putTask(task.terminal("CANCELED"))
            return@withTransaction EmotionClaim.Inactive
        }
        if (task.nextAttempt > now || task.leaseUntil > now) return@withTransaction EmotionClaim.Wait
        if (task.attempt >= MAX_ATTEMPTS) {
            dao.putTask(task.terminal("FAILED", "RETRY_EXHAUSTED"))
            return@withTransaction EmotionClaim.Inactive
        }
        val running = task.copy(
            state = "RUNNING", attempt = task.attempt + 1, leaseId = UUID.randomUUID().toString(),
            leaseUntil = now + LEASE_MS, error = null
        )
        dao.putTask(running)
        EmotionClaim.Ready(EmotionRequest(running, row.body))
    }

    suspend fun withAuthorizedSend(request: EmotionRequest, send: suspend () -> Unit): Boolean = sendGate.withLock {
        if (db.withTransaction { current(request) } == null) return@withLock false
        send()
        true
    }

    suspend fun finish(request: EmotionRequest, result: EmotionPrediction, now: Long): Boolean = db.withTransaction {
        val task = current(request) ?: return@withTransaction false
        dao.putResult(EmotionResult(
            task.requestId, task.diaryId, task.contentVersion, task.contentHash, result.status.wire,
            result.emotion?.code, result.confidence, result.modelVersion, EMOTION_SOURCE, EMOTION_MODEL_ID, now
        ))
        dao.putTask(task.terminal("SUCCEEDED"))
        true
    }

    suspend fun fail(request: EmotionRequest, code: String, retryAt: Long?): Boolean = db.withTransaction {
        val task = current(request) ?: return@withTransaction false
        if (retryAt == null || task.attempt >= MAX_ATTEMPTS) {
            dao.putTask(task.terminal("FAILED", code))
            false
        } else {
            dao.putTask(task.copy(state = "PENDING", nextAttempt = retryAt, leaseId = null, leaseUntil = 0, error = code))
            true
        }
    }

    suspend fun correct(
        diaryId: String, version: Long, hash: String, kind: CorrectionKind, label: EmotionLabel? = null
    ): Boolean = db.withTransaction {
        require((kind == CorrectionKind.SET_EMOTION) == (label != null))
        val row = db.dao().diary(diaryId)?.row ?: return@withTransaction false
        if (row.contentVersion != version || row.contentHash != hash) return@withTransaction false
        dao.putCorrection(EmotionCorrection(
            diaryId = diaryId, contentVersion = version, contentHash = hash, kind = kind.name,
            emotion = label?.code, createdAt = System.currentTimeMillis()
        ))
        true
    }

    private suspend fun current(request: EmotionRequest): EmotionTask? {
        val task = dao.task(request.task.id) ?: return null
        if (task.state != "RUNNING" || task.leaseId != request.task.leaseId || validDiary(task) == null) return null
        return task
    }

    private suspend fun validDiary(task: EmotionTask): DiaryRow? {
        val consent = dao.consent(EmotionConsentKind.EMOTION.key) ?: return null
        if (!consent.granted || consent.revision != task.consentRevision) return null
        return db.dao().diary(task.diaryId)?.row?.takeIf {
            it.contentVersion == task.contentVersion && it.contentHash == task.contentHash
        }
    }

    private fun EmotionTask.terminal(state: String, error: String? = null) =
        copy(state = state, activeSlot = null, leaseId = null, leaseUntil = 0, error = error)

    companion object {
        const val LEASE_MS = 120_000L
        private const val MAX_ATTEMPTS = 4
    }
}
