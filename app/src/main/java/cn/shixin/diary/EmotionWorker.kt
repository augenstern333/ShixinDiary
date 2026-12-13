package cn.shixin.diary

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

internal object EmotionScheduling {
    private fun name(id: String, storageKey: String) = accountStorageName("emotion-$id", storageKey)

    fun enqueue(context: Context, tasks: List<EmotionTask>, storageKey: String = "") {
        val manager = WorkManager.getInstance(context)
        tasks.forEach { task ->
            val work = OneTimeWorkRequestBuilder<EmotionWorker>()
                .setInputData(workDataOf("task_id" to task.id, "storage_key" to storageKey))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay((task.nextAttempt - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .build()
            manager.enqueueUniqueWork(name(task.id, storageKey), ExistingWorkPolicy.KEEP, work)
        }
    }

    fun cancel(context: Context, ids: List<String>, storageKey: String = "") {
        val manager = WorkManager.getInstance(context)
        ids.forEach { manager.cancelUniqueWork(name(it, storageKey)) }
    }
}

class EmotionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    // WorkManager 在后台领取待处理任务。获取分析结果后交回 EmotionStore，临时失败按策略重试。
    override suspend fun doWork(): Result {
        val id = inputData.getString("task_id") ?: return Result.failure()
        val storageKey = inputData.getString("storage_key").orEmpty()
        val store = RoomDiaryRepository.get(applicationContext, storageKey).emotions
        val request = when (val claim = store.claim(id, System.currentTimeMillis())) {
            is EmotionClaim.Ready -> claim.request
            EmotionClaim.Wait -> return Result.retry()
            EmotionClaim.Inactive -> return Result.success()
        }
        try {
            if (!canReachLocalEmotionService(applicationContext)) throw EmotionHttpError("LOCAL_NETWORK_PERMISSION")
            val token = EmotionSession(applicationContext, storageKey = storageKey).token()
                ?: throw EmotionHttpError("CREDENTIAL_MISSING")
            val result = EmotionClient(BuildConfig.EMOTION_API_URL).analyze(request, token) { send ->
                store.withAuthorizedSend(request, send)
            }
            if (result != null) store.finish(request, result, System.currentTimeMillis())
            return Result.success()
        } catch (failure: EmotionHttpError) {
            return fail(store, request, failure.code, failure.retryAfterMs)
        } catch (_: SocketTimeoutException) {
            return fail(store, request, "TIMEOUT", 10_000)
        } catch (_: IOException) {
            return fail(store, request, "NETWORK_ERROR", 10_000)
        }
    }

    private suspend fun fail(store: EmotionStore, request: EmotionRequest, code: String, delay: Long?): Result {
        val nextAttempt = delay?.let { System.currentTimeMillis() + maxOf(it, 10_000L shl (request.task.attempt - 1)) }
        return if (store.fail(request, code, nextAttempt)) Result.retry() else Result.success()
    }
}
