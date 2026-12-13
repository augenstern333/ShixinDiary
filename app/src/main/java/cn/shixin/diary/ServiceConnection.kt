package cn.shixin.diary

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object ServiceConnection {
    // 设置页的检测连接按钮调用这里，分别 POST 到情绪或聊天的 connection 接口。
    suspend fun check(baseUrl: String, token: String?, chat: Boolean): String = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext "安装包尚未配置服务地址。"
        if (token == null) return@withContext "尚未保存${if (chat) "聊天" else "情绪分析"}凭据。"
        val path = if (chat) "/api/v1/agent/connection" else "/api/v1/analysis/connection"
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setFixedLengthStreamingMode(2)
            connection.outputStream.use { it.write("{}".toByteArray()) }
            val status = connection.responseCode
            if (status == 200) return@withContext if (chat) "已连接 · 聊天凭据和 DeepSeek Key 均有效" else "已连接 · 凭据有效，情绪模型已就绪"
            val code = runCatching {
                val bytes = ByteArrayOutputStream()
                connection.errorStream?.use { stream ->
                    val buffer = ByteArray(1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (bytes.size() + count > 16 * 1024) throw IOException()
                        bytes.write(buffer, 0, count)
                    }
                }
                val value = JSONObject(bytes.toString("UTF-8"))
                value.optString("error_code").ifBlank { value.optString("error") }
            }.getOrDefault("")
            when {
                code == "SESSION_EXPIRED" -> "连接凭据已过期，请更换。"
                status == 401 || status == 403 -> "连接凭据不匹配，请重新填写。"
                code == "PROVIDER_AUTH_REQUIRED" -> "后端的 DeepSeek Key 无效或未配置。"
                code == "BALANCE_INSUFFICIENT" -> "DeepSeek 账户余额不足。"
                code == "PROVIDER_FORBIDDEN" -> "DeepSeek 账户无访问权限。"
                code == "MODEL_UNAVAILABLE" -> if (chat) "DeepSeek 模型不可用。" else "接口已连接，情绪模型尚未就绪。"
                status == 404 -> "服务接口不匹配，请更新或检查后端地址。"
                status == 429 -> "检测过于频繁，请稍后再试。"
                else -> if (chat) "聊天后端或 DeepSeek 暂不可用。" else "情绪模型无法连接，请检查模型服务。"
            }
        } catch (_: SocketTimeoutException) {
            "连接超时，请检查网络和服务状态。"
        } catch (_: IOException) {
            "无法连接服务，请检查服务是否启动和手机连接。"
        } finally {
            connection.disconnect()
        }
    }
}
