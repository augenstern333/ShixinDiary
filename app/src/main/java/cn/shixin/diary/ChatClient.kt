package cn.shixin.diary

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class ChatFailure(val code: String, val retryAfterMs: Long = 0) : IOException(code)

internal class ChatClient(private val baseUrl: String) {
    suspend fun send(
        turn: ChatTurn,
        recent: List<ChatMessage>,
        token: String,
        diaryContext: PartnerDiaryContext? = null,
        onPartial: suspend (String) -> Unit = {},
        authorize: suspend (suspend () -> Unit) -> Boolean
    ): ChatReply? = suspendCancellableCoroutine { continuation ->
        // 手机请求项目后端。服务器调用 DeepSeek，并通过事件流返回逐段回复。
        // 调用链：SupportingScreens 的发送按钮 → DiaryViewModel.sendChat → 此处 POST。手机使用项目聊天凭据，后端使用 DeepSeek Key。
        val connection = URL("$baseUrl/api/v1/agent/chat").openConnection() as HttpURLConnection
        continuation.invokeOnCancellation {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { connection.disconnect() }
        }
        CoroutineScope(continuation.context).launch(Dispatchers.IO) {
            val result = runCatching {
                try {
                    request(connection, turn, recent, token, diaryContext, onPartial, authorize)
                } finally {
                    connection.disconnect()
                }
            }
            continuation.resumeWith(result)
        }
    }

    private suspend fun request(
        connection: HttpURLConnection,
        turn: ChatTurn,
        recent: List<ChatMessage>,
        token: String,
        diaryContext: PartnerDiaryContext?,
        onPartial: suspend (String) -> Unit,
        authorize: suspend (suspend () -> Unit) -> Boolean
    ): ChatReply? {
        val history = JSONArray()
        recent.forEach { history.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val requestId = if (diaryContext == null) turn.requestId else {
            java.util.UUID.nameUUIDFromBytes("${turn.requestId}:${diaryContext.key}".toByteArray()).toString()
        }
        val request = JSONObject().put("request_id", requestId).put("session_id", turn.sessionId)
            .put("message", turn.message).put("recent_messages", history).put("persona_version", turn.persona)
        if (diaryContext != null) request.put("diary_context", diaryContext.diaries)
        val payload = request.toString().toByteArray(Charsets.UTF_8)
        if (payload.size > 24 * 1024) throw ChatFailure("VALIDATION_ERROR")
        connection.requestMethod = "POST"
        connection.connectTimeout = 5_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = false
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setRequestProperty("Accept", "text/event-stream")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setFixedLengthStreamingMode(payload.size)
        try {
            if (!authorize { connection.outputStream.use { it.write(payload) } }) return null
            val status = connection.responseCode
            if (status != 200) {
                val code = runCatching { connection.errorStream?.use { readJson(it).optString("error_code") } }.getOrNull()
                val fix = when (status) {
                    401, 403 -> "UNAUTHORIZED"
                    429 -> "RATE_LIMITED"
                    504 -> "TIMEOUT"
                    else -> code?.takeIf {
                        it in CHAT_ERROR_CODES
                    } ?: "PROVIDER_ERROR"
                }
                val retry = if (status == 429) {
                    (connection.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1, 3600) ?: 10) * 1000
                } else 0
                throw ChatFailure(fix, retry)
            }
            val result = if (connection.contentType?.startsWith("text/event-stream") == true) {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val partial = StringBuilder()
                    var complete: JSONObject? = null
                    while (complete == null) {
                        val line = reader.readLine() ?: throw ChatFailure("STREAM_INTERRUPTED")
                        if (line.length > 64 * 1024) throw ChatFailure("INVALID_RESPONSE")
                        if (!line.startsWith("data:")) continue
                        val event = JSONObject(line.removePrefix("data:").trim())
                        if (event.optString("request_id") != requestId) throw ChatFailure("INVALID_RESPONSE")
                        when (event.getString("type")) {
                            "delta" -> {
                                partial.append(event.getString("text"))
                                if (partial.toString().toByteArray(Charsets.UTF_8).size > 32 * 1024) {
                                    throw ChatFailure("INVALID_RESPONSE")
                                }
                                onPartial(partial.toString())
                            }
                            "complete" -> complete = event
                            "error" -> throw ChatFailure(
                                event.optString("error_code").takeIf { it in CHAT_ERROR_CODES } ?: "PROVIDER_ERROR",
                                event.optLong("retry_after").coerceIn(0, 3600) * 1000
                            )
                            else -> throw ChatFailure("INVALID_RESPONSE")
                        }
                    }
                    complete
                }
            } else connection.inputStream.use(::readJson)
            val reply = result.getString("reply").trim()
            val model = result.getString("model_id").trim()
            if (result.getString("request_id") != requestId || result.getString("status") != "succeeded" ||
                result.getString("persona_version") != turn.persona || reply.isEmpty() || model.isEmpty() || model.length > 120
            ) throw ChatFailure("INVALID_RESPONSE")
            return ChatReply(reply, model)
        } catch (_: SocketTimeoutException) {
            throw ChatFailure("TIMEOUT")
        } catch (_: JSONException) {
            throw ChatFailure("INVALID_RESPONSE")
        }
    }

    private fun readJson(stream: java.io.InputStream): JSONObject {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (output.size() + count > 64 * 1024) throw ChatFailure("INVALID_RESPONSE")
            output.write(buffer, 0, count)
        }
        return JSONObject(output.toString(Charsets.UTF_8.name()))
    }
}

internal val CHAT_ERROR_CODES = setOf("VALIDATION_ERROR", "CONTENT_FILTERED", "MODEL_UNAVAILABLE",
    "INVALID_RESPONSE", "REQUEST_ID_CONFLICT", "PROVIDER_ERROR", "PROVIDER_AUTH_REQUIRED",
    "BALANCE_INSUFFICIENT", "PROVIDER_FORBIDDEN", "SERVICE_UNAVAILABLE", "STREAM_INTERRUPTED",
    "RATE_LIMITED", "TIMEOUT", "UNAUTHORIZED", "SESSION_EXPIRED")
