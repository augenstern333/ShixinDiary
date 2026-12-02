package cn.shixin.diary

import java.security.MessageDigest
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal data class PartnerDiaryContext(
    val key: String,
    val diaries: JSONArray,
    val moodSignals: List<PartnerMoodSignal>
)

internal suspend fun DiaryDatabase.partnerDiaryContext(chatRevision: Long): PartnerDiaryContext? {
    val consent = emotionDao().consent(EmotionConsentKind.PARTNER_DIARY.key)
        ?.takeIf { it.granted } ?: return null
    val today = LocalDate.now()
    val rows = dao().recentPartnerDiaries(today.minusDays(6).toString(), today.toString())
    if (rows.isEmpty()) return null
    val emotions = emotionDao().partnerOverview(rows.map(DiaryRow::id)).associateBy(EmotionOverview::diaryId)
    val diaries = JSONArray()
    val versions = JSONArray()
    val moodSignals = mutableListOf<PartnerMoodSignal>()
    for (row in rows) {
        val excerpt = row.body.partnerExcerpt(180)
        if (excerpt.isEmpty()) continue
        val item = JSONObject().put("date", row.date).put("excerpt", excerpt)
        row.title?.partnerExcerpt(50)?.takeIf { it.isNotEmpty() }?.let { item.put("title", it) }
        val result = emotions[row.id].effectiveEmotion(row.body)
        result.label?.let { label ->
            item.put("effective_emotion", label.title)
            moodSignals += PartnerMoodSignal(label, result.source == DiaryEmotionSource.MANUAL, result.modelConfidence)
        }
        diaries.put(item)
        versions.put(JSONArray().put(row.id).put(row.contentVersion).put(row.contentHash))
    }
    if (diaries.length() == 0) return null
    val identity = JSONArray().put(chatRevision).put(consent.revision).put(versions).put(diaries)
    val key = MessageDigest.getInstance("SHA-256").digest(identity.toString().toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return PartnerDiaryContext(key, diaries, moodSignals)
}

private fun String.partnerExcerpt(length: Int): String {
    val normalized = trim().take(length + 1).map { if (it.isISOControl()) ' ' else it }.joinToString("")
    var end = length.coerceAtMost(normalized.length)
    if (end < normalized.length && Character.isHighSurrogate(normalized[end - 1])) end--
    return normalized.take(end).trimEnd()
}
