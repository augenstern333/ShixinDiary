package cn.shixin.diary

import android.content.Intent
import android.database.SQLException
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class ChatSetupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val secret = intent.getStringExtra("setup_secret").orEmpty()
        val pin = intent.getStringExtra("setup_pin").orEmpty()
        intent.removeExtra("setup_secret")
        intent.removeExtra("setup_pin")
        if (EmotionSession.TOKEN.matches(secret) && pin.matches(Regex("[0-9a-f]{64}"))) {
            pending = SetupBootstrap(secret, pin, SystemClock.elapsedRealtime() + 900_000)
        }
        val setup = pending?.takeIf { it.expiresAt > SystemClock.elapsedRealtime() }
        pending = setup
        setContent {
            DiaryTheme {
                var key by remember { mutableStateOf("") }
                var busy by remember { mutableStateOf(false) }
                var complete by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                var account by remember { mutableStateOf<AccountProfile?>(null) }
                var checkingAccount by remember { mutableStateOf(true) }
                val accounts = remember { AccountStore(AccountDatabase.get(applicationContext)) }
                LaunchedEffect(accounts) {
                    try {
                        account = accounts.active()
                    } catch (_: SQLException) {
                        error = "无法读取本机账户。"
                    } finally {
                        checkingAccount = false
                    }
                }
                val signedIn = account
                val scope = rememberCoroutineScope()
                Column(
                    Modifier.fillMaxSize().background(Cream).imePadding().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("连接 DeepSeek", style = MaterialTheme.typography.headlineLarge)
                    when {
                        checkingAccount -> Caption("正在读取本机账户…")
                        signedIn == null -> {
                            Caption(error ?: "请先登录拾心，再打开连接设置。")
                            PrimaryButton("返回拾心", {
                                startActivity(Intent(this@ChatSetupActivity, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                                finish()
                            })
                        }
                        complete -> {
                            Text("已连接，30 天聊天凭据已自动保存。")
                            Caption("回到拾心后，在「AI 与隐私」开启伙伴聊天。")
                            PrimaryButton("回到拾心", {
                                startActivity(Intent(this@ChatSetupActivity, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                                finish()
                            })
                        }
                        setup == null -> {
                            if (EmotionSession(applicationContext, EmotionConsentKind.AGENT_CHAT, signedIn.storageKey).configured) {
                                Text("聊天凭据已保存。")
                                Caption("如果要更换 DeepSeek Key，请先在电脑开启本机配对。")
                            } else {
                                Text("请先在电脑上开启本机配对，再回到这里。")
                            }
                            PrimaryButton("返回", { finish() })
                        }
                        else -> {
                            Caption("Key 通过本机加密连接交给后端。聊天凭据会自动保存。")
                            OutlinedTextField(
                                value = key, onValueChange = { key = it.take(256) },
                                modifier = Modifier.fillMaxWidth(), singleLine = true,
                                enabled = !busy, label = { Text("DeepSeek API Key") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                visualTransformation = PasswordVisualTransformation()
                            )
                            error?.let { Text(it, color = Accent) }
                            PrimaryButton(if (busy) "正在验证…" else "验证并连接", {
                                val input = key.trim()
                                key = ""
                                busy = true
                                error = null
                                scope.launch {
                                    try {
                                        val token = receiveCredential(setup.secret, setup.pin, input)
                                        pending = null
                                        if (accounts.active() != signedIn) {
                                            error = "本机账户已切换，请重新打开连接设置。"
                                            return@launch
                                        }
                                        EmotionSession(applicationContext, EmotionConsentKind.AGENT_CHAT, signedIn.storageKey).save(token)
                                        complete = true
                                    } catch (failure: SetupFailure) {
                                        error = when (failure.code) {
                                            "DEEPSEEK_KEY_REJECTED" -> "DeepSeek 没有接受这份 Key，请检查后重新粘贴。"
                                            "INVALID_KEY_FORMAT" -> "请粘贴完整的 DeepSeek Key。"
                                            "MODEL_NOT_AVAILABLE" -> "这个账户暂时无法使用当前配置的模型。"
                                            "PAIRING_EXPIRED", "PAIRING_AUTH_REQUIRED" -> "配对已失效，请重新打开设置。"
                                            "CHAT_PORT_BUSY" -> "本机还有一个聊天服务在运行。"
                                            else -> "暂时无法连接 DeepSeek，请稍后重试。"
                                        }
                                    } catch (_: IOException) {
                                        error = "无法连接本机配对，请重新打开设置后重试。"
                                    } catch (_: SQLException) {
                                        error = "无法读取本机账户。"
                                    } catch (_: GeneralSecurityException) {
                                        error = "无法验证连接或保存聊天凭据。"
                                    } catch (_: IllegalStateException) {
                                        error = "无法保存聊天凭据。"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }, !busy && key.isNotBlank())
                        }
                    }
                }
            }
        }
    }
}

private data class SetupBootstrap(val secret: String, val pin: String, val expiresAt: Long)

private var pending: SetupBootstrap? = null

private class SetupFailure(val code: String) : IOException(code)

private suspend fun receiveCredential(secret: String, pin: String, key: String): String = withContext(Dispatchers.IO) {
    val trust = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Client certificate not supported")
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val certificate = chain?.firstOrNull() ?: throw CertificateException("Missing server certificate")
            certificate.checkValidity()
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (!MessageDigest.isEqual(digest.toByteArray(Charsets.US_ASCII), pin.toByteArray(Charsets.US_ASCII))) {
                throw CertificateException("Server certificate mismatch")
            }
        }
    }
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    val connection = URL("https://127.0.0.1:8003/pair").openConnection() as HttpsURLConnection
    try {
        val body = JSONObject().put("api_key", key).toString().toByteArray(Charsets.UTF_8)
        connection.sslSocketFactory = tls.socketFactory
        connection.requestMethod = "POST"
        connection.connectTimeout = 5_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $secret")
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
        val status = connection.responseCode
        val stream = if (status == 200) connection.inputStream else connection.errorStream
        val result = stream?.use {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(512)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > 4096) throw SetupFailure("INVALID_RESPONSE")
                bytes.write(buffer, 0, count)
            }
            try {
                JSONObject(bytes.toString(Charsets.UTF_8.name()))
            } catch (_: org.json.JSONException) {
                throw SetupFailure("INVALID_RESPONSE")
            }
        } ?: throw SetupFailure("INVALID_RESPONSE")
        if (status != 200) throw SetupFailure(result.optString("error_code"))
        result.optString("chat_credential").takeIf { result.optString("status") == "ok" && EmotionSession.TOKEN.matches(it) }
            ?: throw SetupFailure("INVALID_RESPONSE")
    } finally {
        connection.disconnect()
    }
}
