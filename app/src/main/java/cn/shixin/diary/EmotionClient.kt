package cn.shixin.diary

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.security.KeyStore
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal const val LOCAL_EMOTION_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

internal fun needsLocalEmotionPermission() = BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 37

internal fun canReachLocalEmotionService(context: Context): Boolean =
    !needsLocalEmotionPermission() || context.checkSelfPermission(LOCAL_EMOTION_PERMISSION) == PackageManager.PERMISSION_GRANTED

internal class EmotionSession(
    context: Context,
    purpose: EmotionConsentKind = EmotionConsentKind.EMOTION,
    storageKey: String = ""
) {
    private val name = accountStorageName(if (purpose == EmotionConsentKind.AGENT_CHAT) "chat_session" else "emotion_session", storageKey)
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val alias = "shixin_$name"
    val configured: Boolean get() = prefs.contains("encrypted_token")

    suspend fun save(token: String) = withContext(Dispatchers.IO) {
        require(TOKEN.matches(token))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("encrypted_token", Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        check(prefs.edit().clear().commit())
    }

    suspend fun token(): String? = withContext(Dispatchers.IO) {
        val values = prefs.all
        val iv = values["iv"] as? String ?: return@withContext null
        val token = values["encrypted_token"] as? String ?: return@withContext null
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            cipher.doFinal(Base64.decode(token, Base64.NO_WRAP)).toString(Charsets.UTF_8).takeIf(TOKEN::matches)
        } catch (_: java.security.GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun key(): SecretKey = synchronized(EmotionSession::class.java) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    companion object {
        val TOKEN = Regex("[A-Za-z0-9_-]{24,128}")
    }
}

internal class EmotionHttpError(val code: String, val retryAfterMs: Long? = null) : IOException(code)

internal class EmotionClient(private val baseUrl: String) {
    suspend fun analyze(
        request: EmotionRequest,
        token: String,
        authorize: suspend (suspend () -> Unit) -> Boolean
    ): EmotionPrediction? = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) throw EmotionHttpError("SERVICE_NOT_CONFIGURED")
        val task = request.task
        val payload = JSONObject()
            .put("request_id", task.requestId)
            .put("diary_id", task.diaryId)
            .put("content_version", task.contentVersion)
            .put("content_hash", task.contentHash)
            .put("text", request.body)
            .toString().toByteArray(Charsets.UTF_8)
        if (payload.size > 128 * 1024 + 512) throw EmotionHttpError("BODY_TOO_LARGE")

        // 这里向项目情绪接口发送请求，正文和任务标识在请求体里。
        // 正式日记发布或手动重试后，由 EmotionWorker 调到这里，把正文和任务标识送给 Python 后端。
        val connection = URL("$baseUrl/api/v1/analysis/emotion").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setFixedLengthStreamingMode(payload.size)
            val output = connection.outputStream
            if (!authorize { output.use { it.write(payload) } }) return@withContext null
            val status = connection.responseCode
            when (status) {
                200 -> Unit
                401, 403 -> throw EmotionHttpError("AUTH_REQUIRED")
                413 -> throw EmotionHttpError("BODY_TOO_LARGE")
                429 -> throw EmotionHttpError("RATE_LIMITED", retryDelay(connection))
                in 500..599 -> throw EmotionHttpError("SERVICE_UNAVAILABLE", retryDelay(connection))
                else -> throw EmotionHttpError("BAD_REQUEST")
            }
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (bytes.size() + read > 16 * 1024) throw ProtocolException("Response size")
                    bytes.write(buffer, 0, read)
                }
            }
            parse(JSONObject(bytes.toString(Charsets.UTF_8.name())), task)
        } catch (_: JSONException) {
            throw EmotionHttpError("INVALID_RESPONSE")
        } catch (_: IllegalArgumentException) {
            throw EmotionHttpError("INVALID_RESPONSE")
        } catch (_: ProtocolException) {
            throw EmotionHttpError("INVALID_RESPONSE")
        } finally {
            connection.disconnect()
        }
    }

    private fun retryDelay(connection: HttpURLConnection): Long {
        val header = connection.getHeaderField("Retry-After")
        val seconds = header?.toLongOrNull()?.coerceIn(1, 3600)
        val absoluteDelay = runCatching { ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli() - System.currentTimeMillis() }.getOrNull()
        return seconds?.times(1000) ?: absoluteDelay?.coerceIn(1000, 3_600_000) ?: 10_000
    }

    private fun parse(payload: JSONObject, task: EmotionTask): EmotionPrediction {
        require(payload.get("request_id") == task.requestId && payload.get("diary_id") == task.diaryId)
        val version = payload.get("content_version")
        require(version is Number && version.toLong() == task.contentVersion && version.toDouble() == task.contentVersion.toDouble())
        require(payload.get("content_hash") == task.contentHash)
        require(payload.get("model_id") == EMOTION_MODEL_ID && payload.get("source") == EMOTION_SOURCE)
        val status = requireNotNull(InferenceStatus.entries.firstOrNull { it.wire == payload.get("status") })
        val label = payload.get("primary_emotion")
        val emotion = if (label == JSONObject.NULL) null else requireNotNull(EmotionLabel.fromCode(label as? String))
        val confidence = payload.get("confidence") as? Number ?: throw IllegalArgumentException("confidence")
        return EmotionPrediction(status, emotion, confidence.toDouble(), payload.get("model_version") as? String ?: "")
    }
}
