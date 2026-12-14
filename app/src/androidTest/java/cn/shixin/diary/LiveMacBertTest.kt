package cn.shixin.diary

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveMacBertTest {
    @Test
    fun authenticatedWorkerWritesRealMacBertAndReviewUsesCorrection() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        val token = arguments.getString("loopbackSession")
        assumeTrue("Requires an explicitly supplied local integration session", token != null)
        val modelVersion = arguments.getString("loopbackModelVersion") ?: EMOTION_MODEL_ID
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Grant the debug app local network access before running this test", canReachLocalEmotionService(context))
        val repository = RoomDiaryRepository.get(context)
        val store = repository.emotions
        val session = EmotionSession(context)
        val oldToken = session.token()
        val wasGranted = store.consents.first().any { it.purpose == EmotionConsentKind.EMOTION.key && it.granted }
        val draft = Draft.new(EntryInput(body = "等了好久，今天终于拿到了录取通知书，高兴得跳了起来！"))
        var saved: Entry? = null
        var pending: EmotionTask? = null
        try {
            session.save(requireNotNull(token))
            assertTrue("Session can be loaded for a background request", session.token() == token)
            store.setConsent(EmotionConsentKind.EMOTION, true)
            repository.saveDraft(draft)
            val entry = requireNotNull(repository.publish(draft.id))
            saved = entry
            val task = requireNotNull(store.active(entry.id))
            pending = task
            EmotionScheduling.enqueue(context, listOf(task))
            val result = withTimeout(75_000) {
                store.overview().first { rows -> rows[entry.id]?.taskState in setOf("FAILED", "SUCCEEDED") }
                    .getValue(entry.id)
            }
            assertEquals(result.error.orEmpty(), "SUCCEEDED", result.taskState)
            assertEquals("predicted", result.inferenceStatus)
            assertEquals("joy", result.primaryEmotion)
            val original = store.history(entry.id).first().single()
            assertEquals(modelVersion, original.modelVersion)
            assertEquals(entry.contentHash, original.contentHash)
            assertTrue(store.correct(entry.id, entry.contentVersion, entry.contentHash, CorrectionKind.SET_EMOTION, EmotionLabel.ANTICIPATION))
            assertEquals(mapOf("期待" to 1), listOf(entry).emotionBuckets(store.overview().first()))
            assertEquals("joy", store.history(entry.id).first().single().primaryEmotion)
            assertTrue(store.correct(entry.id, entry.contentVersion, entry.contentHash, CorrectionKind.CLEAR_CORRECTION))
            assertEquals(mapOf("喜悦" to 1), listOf(entry).emotionBuckets(store.overview().first()))
        } finally {
            pending?.let { EmotionScheduling.cancel(context, listOf(it.id)) }
            saved?.let { repository.deleteEntry(it.id) }
            repository.deleteDraft(draft.id)
            store.setConsent(EmotionConsentKind.EMOTION, wasGranted)
            if (oldToken == null) session.clear() else session.save(oldToken)
        }
    }
}
