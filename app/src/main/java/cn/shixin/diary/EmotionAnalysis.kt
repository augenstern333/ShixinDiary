package cn.shixin.diary

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class DiaryEmotion(val code: String, val title: String) {
    JOY("joy", "喜悦"),
    SATISFACTION("satisfaction", "满足"),
    ANTICIPATION("anticipation", "期待"),
    BEING_MOVED("being_moved", "感动"),
    AFFECTION("affection", "喜爱"),
    CALM("calm", "平静"),
    SADNESS("sadness", "悲伤"),
    ANXIETY("anxiety", "焦虑"),
    ANGER("anger", "愤怒"),
    HURT_UNFAIRNESS("hurt_unfairness", "委屈"),
    LONELINESS("loneliness", "孤独"),
    GUILT("guilt", "内疚"),
    SURPRISE("surprise", "惊讶"),
    CONFUSION("confusion", "困惑／迷茫")
}

enum class EmotionStatus(val title: String) {
    NOT_ANALYZED("未分析"),
    PENDING("正在分析"),
    PREDICTED("已分析"),
    NO_CLEAR_EMOTION("未识别到明显情绪"),
    UNCERTAIN("暂时无法判断"),
    FAILED("分析失败")
}

data class EmotionAnalysis(
    val status: EmotionStatus,
    val emotion: DiaryEmotion? = null,
    val modelVersion: String? = null
)

fun interface EmotionAnalyzer {
    suspend fun analyze(body: String): EmotionAnalysis
}

class HttpEmotionAnalyzer(private val baseUrl: String) : EmotionAnalyzer {
    override suspend fun analyze(body: String): EmotionAnalysis = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("text", body).toString().toByteArray(Charsets.UTF_8)
        val connection = URL("$baseUrl/v1/emotion/predict").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Emotion service returned HTTP ${connection.responseCode}")
            }
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            val version = response.getString("model_version")
            if (version.isBlank()) throw IOException("Missing emotion model version")
            when (response.getString("status")) {
                "predicted" -> {
                    val code = response.getString("primary_emotion")
                    val emotion = DiaryEmotion.entries.firstOrNull { it.code == code }
                        ?: throw IOException("Unrecognized emotion label")
                    EmotionAnalysis(EmotionStatus.PREDICTED, emotion, version)
                }
                "no_clear_emotion" -> EmotionAnalysis(EmotionStatus.NO_CLEAR_EMOTION, modelVersion = version)
                "uncertain" -> EmotionAnalysis(EmotionStatus.UNCERTAIN, modelVersion = version)
                else -> throw IOException("Unrecognized emotion status")
            }
        } finally {
            connection.disconnect()
        }
    }
}
