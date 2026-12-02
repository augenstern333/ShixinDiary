package cn.shixin.diary

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import org.json.JSONObject
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmotionStoreTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun migrationKeepsV1DiaryDraftTagsAndMediaAndStartsUnasked() = runBlocking<Unit> {
        verifyMigration(1)
    }

    @Test
    fun migrationKeepsV2AnalysisAndIndependentConsent() = runBlocking<Unit> {
        verifyMigration(2)
    }

    @Test
    fun migrationKeepsV3ChatHistory() = runBlocking<Unit> {
        verifyMigration(3)
    }

    private suspend fun verifyMigration(version: Int) {
        val name = "migration-" + UUID.randomUUID()
        val context = instrumentation.targetContext
        val config = SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val json = instrumentation.context.assets.open("cn.shixin.diary.DiaryDatabase/$version.json")
                        .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
                    val entities = json.getJSONArray("entities")
                    repeat(entities.length()) { i ->
                        val entity = entities.getJSONObject(i)
                        val table = entity.getString("tableName")
                        fun execute(sql: String) = db.execSQL(sql.replace('$' + "{TABLE_NAME}", table))
                        execute(entity.getString("createSql"))
                        val indices = entity.optJSONArray("indices")
                        if (indices != null) repeat(indices.length()) { execute(indices.getJSONObject(it).getString("createSql")) }
                    }
                    val setup = json.getJSONArray("setupQueries")
                    repeat(setup.length()) { db.execSQL(setup.getString(it)) }
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("unexpected")
            }).build()
        val old = FrameworkSQLiteOpenHelperFactory().create(config)
        old.writableDatabase.apply {
            execSQL("INSERT INTO diaries VALUES ('d','title','body',4,'hash','WARM','2026-11-28','Asia/Shanghai',1,2)")
            execSQL("INSERT INTO diary_drafts VALUES ('x','FULL_EDITOR',NULL,'d',NULL,'draft',NULL,'[]','2026-11-28','Asia/Shanghai',1,2)")
            execSQL("INSERT INTO tags VALUES ('g','tag',NULL,1)")
            execSQL("INSERT INTO diary_tags VALUES ('d','g')")
            execSQL("INSERT INTO media_assets (id,diary_id,draft_id,local_path,mime_type,width,height,sort_order,created_at) VALUES ('m','d',NULL,'image','image/png',1,2,0,1)")
            if (version >= 2) {
                execSQL("INSERT INTO online_consents VALUES ('allow_emotion_analysis',1,3)")
                execSQL("INSERT INTO emotion_results VALUES ('result','d',4,'hash','predicted','joy',0.8,'emotion_diary_v1','emotion_model_v1','emotion_diary_v1',5)")
            }
            if (version == 3) {
                execSQL("""
                    INSERT INTO chat_turns (sessionId, requestId, message, createdAt, consentRevision, attempt,
                                            state, reply, retryAt, persona)
                    VALUES ('session','request','original chat',1,1,1,'SENT','original reply',0,'cat-v1')
                """.trimIndent())
            }
        }
        old.close()
        val db = Room.databaseBuilder(context, DiaryDatabase::class.java, name).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
        try {
            val diary = db.dao().diary("d")!!
            assertEquals(4, db.openHelper.writableDatabase.version)
            assertEquals(4L, diary.row.contentVersion)
            assertEquals("hash", diary.row.contentHash)
            assertEquals("tag", diary.tags.single().name)
            assertEquals("image", diary.images.single().localPath)
            assertEquals("draft", db.dao().draft("x")!!.row.body)
            val history = db.chatDao().history().first()
            if (version == 3) {
                assertEquals("original chat", history.single().message)
                assertEquals("original reply", history.single().reply)
                assertNull(history.single().diaryContextKey)
            } else assertTrue(history.isEmpty())
            assertNull(db.emotionDao().consent(EmotionConsentKind.PARTNER_DIARY.key))
            assertNull(db.emotionDao().consent(EmotionConsentKind.AGENT_CHAT.key))
            if (version >= 2) {
                assertEquals("joy", db.emotionDao().history("d").first().single().primaryEmotion)
                assertEquals(3L, db.emotionDao().consent(EmotionConsentKind.EMOTION.key)?.revision)
            } else assertTrue(db.emotionDao().consents().first().isEmpty())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun revisionsLeaseAndCorrectionsAreIndependent() = runBlocking<Unit> {
        val context = instrumentation.targetContext
        val db = Room.inMemoryDatabaseBuilder(context, DiaryDatabase::class.java).build()
        val repo = RoomDiaryRepository(db, DiaryImages(context.contentResolver, File(context.cacheDir, UUID.randomUUID().toString())))
        try {
            val first = repo.publishQuick("离线草稿")!!
            assertTrue(repo.emotions.active().isEmpty())
            repo.emotions.setConsent(EmotionConsentKind.AGENT_CHAT, true)
            assertNull(repo.emotions.request(first.id))
            repo.emotions.setConsent(EmotionConsentKind.EMOTION, true)
            val task = repo.emotions.request(first.id)!!
            assertEquals(task.id, repo.emotions.request(first.id)!!.id)
            val claim = (repo.emotions.claim(task.id, 10_000) as EmotionClaim.Ready).request
            assertTrue(repo.emotions.claim(task.id, 10_001) is EmotionClaim.Wait)
            assertTrue(repo.emotions.finish(claim, EmotionPrediction(InferenceStatus.PREDICTED, EmotionLabel.JOY, 0.8, "test-v1"), 11_000))
            repo.emotions.correct(first.id, first.contentVersion, first.contentHash, CorrectionKind.MARK_NO_CLEAR)
            val rerun = repo.emotions.request(first.id)!!
            assertNotEquals(task.id, rerun.id)
            val retry = (repo.emotions.claim(rerun.id, 12_000) as EmotionClaim.Ready).request
            repo.emotions.setConsent(EmotionConsentKind.EMOTION, false)
            assertFalse(repo.emotions.withAuthorizedSend(retry) { error("Revoked task attempted to upload") })
            assertFalse(repo.emotions.finish(retry, EmotionPrediction(InferenceStatus.PREDICTED, EmotionLabel.SADNESS, 0.8, "test-v1"), 13_000))
            assertEquals("无明显情绪", repo.emotions.overview().first().getValue(first.id).effectiveTitle)
            repo.emotions.correct(first.id, first.contentVersion, first.contentHash, CorrectionKind.CLEAR_CORRECTION)
            assertEquals("喜悦", repo.emotions.overview().first().getValue(first.id).effectiveTitle)
            repo.emotions.setConsent(EmotionConsentKind.EMOTION, true)
            val old = repo.emotions.request(first.id)!!
            val stale = (repo.emotions.claim(old.id, 14_000) as EmotionClaim.Ready).request
            val draft = Draft.new(first.toInput().copy(body = "更新正文"), first)
            repo.saveDraft(draft)
            val edited = repo.publish(draft.id)!!
            assertEquals(2L, edited.contentVersion)
            assertFalse(repo.emotions.finish(stale, EmotionPrediction(InferenceStatus.PREDICTED, EmotionLabel.SADNESS, 0.8, "test-v1"), 15_000))
            assertEquals("未分析", repo.emotions.overview().first().getValue(first.id).effectiveTitle)
            val current = repo.emotions.active().single()
            assertEquals(edited.contentHash, current.contentHash)
            val active = (repo.emotions.claim(current.id, 20_000) as EmotionClaim.Ready).request
            val recovered = (repo.emotions.claim(current.id, 20_000 + EmotionStore.LEASE_MS + 1) as EmotionClaim.Ready).request
            assertEquals(active.task.requestId, recovered.task.requestId)
            assertNotEquals(active.task.leaseId, recovered.task.leaseId)
            repo.deleteEntry(first.id)
            assertFalse(repo.emotions.finish(recovered, EmotionPrediction(InferenceStatus.UNCERTAIN, null, 0.4, "test-v1"), 21_000))
            assertTrue(repo.emotions.active().isEmpty())
        } finally { db.close() }
    }
}
