package cn.shixin.diary

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "online_consents")
internal data class OnlineConsent(
    @PrimaryKey val purpose: String,
    val granted: Boolean,
    val revision: Long
)

@Entity(
    tableName = "emotion_tasks",
    foreignKeys = [ForeignKey(entity = DiaryRow::class, parentColumns = ["id"], childColumns = ["diaryId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("diaryId"), Index(value = ["requestId"], unique = true), Index(value = ["diaryId", "activeSlot"], unique = true)]
)
internal data class EmotionTask(
    @PrimaryKey val id: String,
    val requestId: String,
    val diaryId: String,
    val contentVersion: Long,
    val contentHash: String,
    val consentRevision: Long,
    val state: String = "PENDING",
    val activeSlot: Int? = 1,
    val attempt: Int = 0,
    val nextAttempt: Long = 0,
    val leaseId: String? = null,
    val leaseUntil: Long = 0,
    val error: String? = null
)

@Entity(
    tableName = "emotion_results",
    foreignKeys = [ForeignKey(entity = DiaryRow::class, parentColumns = ["id"], childColumns = ["diaryId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["diaryId", "contentVersion", "contentHash"])]
)
internal data class EmotionResult(
    @PrimaryKey val requestId: String,
    val diaryId: String,
    val contentVersion: Long,
    val contentHash: String,
    val inferenceStatus: String,
    val primaryEmotion: String?,
    val confidence: Double,
    val modelVersion: String,
    val source: String,
    val modelId: String,
    val finishedAt: Long
)

@Entity(
    tableName = "emotion_corrections",
    foreignKeys = [ForeignKey(entity = DiaryRow::class, parentColumns = ["id"], childColumns = ["diaryId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["diaryId", "contentVersion", "contentHash"])]
)
internal data class EmotionCorrection(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val diaryId: String,
    val contentVersion: Long,
    val contentHash: String,
    val kind: String,
    val emotion: String?,
    val createdAt: Long
)

internal data class EmotionOverview(
    val diaryId: String,
    val contentVersion: Long,
    val contentHash: String,
    val taskState: String?,
    val error: String?,
    val inferenceStatus: String?,
    val primaryEmotion: String?,
    val correction: String?,
    val correctedEmotion: String?
) {
    val effectiveTitle: String
        get() = when (correction) {
            "MARK_NO_CLEAR" -> "无明显情绪"
            "SET_EMOTION" -> EmotionLabel.fromCode(correctedEmotion)?.title ?: "未分析"
            else -> when (inferenceStatus) {
                "predicted" -> EmotionLabel.fromCode(primaryEmotion)?.title ?: "未分析"
                "no_clear_emotion" -> "无明显情绪"
                "uncertain" -> "无法判断"
                else -> "未分析"
            }
        }
}

@Dao
internal interface EmotionDao {
    @Query("SELECT * FROM online_consents ORDER BY purpose") fun consents(): Flow<List<OnlineConsent>>
    @Query("SELECT * FROM online_consents WHERE purpose = :purpose") suspend fun consent(purpose: String): OnlineConsent?
    @Upsert suspend fun putConsent(consent: OnlineConsent)

    @Query("SELECT * FROM emotion_tasks WHERE activeSlot = 1") suspend fun active(): List<EmotionTask>
    @Query("SELECT * FROM emotion_tasks WHERE diaryId = :diaryId AND activeSlot = 1") suspend fun active(diaryId: String): EmotionTask?
    @Query("SELECT * FROM emotion_tasks WHERE id = :id") suspend fun task(id: String): EmotionTask?
    @Upsert suspend fun putTask(task: EmotionTask)
    @Insert suspend fun putResult(result: EmotionResult)
    @Insert suspend fun putCorrection(correction: EmotionCorrection)

    @Query("SELECT * FROM emotion_results WHERE diaryId = :diaryId ORDER BY finishedAt DESC, rowid DESC")
    fun history(diaryId: String): Flow<List<EmotionResult>>

    @Query("""
        SELECT d.id AS diaryId, d.content_version AS contentVersion, d.content_hash AS contentHash,
               t.state AS taskState, t.error AS error,
               r.inferenceStatus AS inferenceStatus, r.primaryEmotion AS primaryEmotion,
               c.kind AS correction, c.emotion AS correctedEmotion
        FROM diaries d
        LEFT JOIN emotion_tasks t ON t.id = (
            SELECT id FROM emotion_tasks
            WHERE diaryId = d.id AND contentVersion = d.content_version AND contentHash = d.content_hash
            ORDER BY rowid DESC LIMIT 1
        )
        LEFT JOIN emotion_results r ON r.requestId = (
            SELECT requestId FROM emotion_results
            WHERE diaryId = d.id AND contentVersion = d.content_version AND contentHash = d.content_hash
            ORDER BY finishedAt DESC, rowid DESC LIMIT 1
        )
        LEFT JOIN emotion_corrections c ON c.id = (
            SELECT id FROM emotion_corrections
            WHERE diaryId = d.id AND contentVersion = d.content_version AND contentHash = d.content_hash
            ORDER BY id DESC LIMIT 1
        )
    """)
    fun overview(): Flow<List<EmotionOverview>>
}

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS online_consents (purpose TEXT NOT NULL PRIMARY KEY, granted INTEGER NOT NULL, revision INTEGER NOT NULL)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS emotion_tasks (
                id TEXT NOT NULL PRIMARY KEY, requestId TEXT NOT NULL, diaryId TEXT NOT NULL, contentVersion INTEGER NOT NULL,
                contentHash TEXT NOT NULL, consentRevision INTEGER NOT NULL, state TEXT NOT NULL, activeSlot INTEGER,
                attempt INTEGER NOT NULL, nextAttempt INTEGER NOT NULL, leaseId TEXT, leaseUntil INTEGER NOT NULL, error TEXT,
                FOREIGN KEY(diaryId) REFERENCES diaries(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_emotion_tasks_diaryId ON emotion_tasks(diaryId)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_emotion_tasks_requestId ON emotion_tasks(requestId)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_emotion_tasks_diaryId_activeSlot ON emotion_tasks(diaryId, activeSlot)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS emotion_results (
                requestId TEXT NOT NULL PRIMARY KEY, diaryId TEXT NOT NULL, contentVersion INTEGER NOT NULL,
                contentHash TEXT NOT NULL, inferenceStatus TEXT NOT NULL, primaryEmotion TEXT, confidence REAL NOT NULL,
                modelVersion TEXT NOT NULL, source TEXT NOT NULL, modelId TEXT NOT NULL, finishedAt INTEGER NOT NULL,
                FOREIGN KEY(diaryId) REFERENCES diaries(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_emotion_results_diaryId_contentVersion_contentHash ON emotion_results(diaryId, contentVersion, contentHash)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS emotion_corrections (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, diaryId TEXT NOT NULL, contentVersion INTEGER NOT NULL,
                contentHash TEXT NOT NULL, kind TEXT NOT NULL, emotion TEXT, createdAt INTEGER NOT NULL,
                FOREIGN KEY(diaryId) REFERENCES diaries(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_emotion_corrections_diaryId_contentVersion_contentHash ON emotion_corrections(diaryId, contentVersion, contentHash)")
    }
}
