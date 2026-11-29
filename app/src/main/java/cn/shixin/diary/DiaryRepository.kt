package cn.shixin.diary

import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

enum class Mood(val title: String, val symbol: String) {
    HAPPY("开心", "☀"), TIRED("疲惫", "☾"), WARM("温暖", "♡"),
    CALM("平静", "○"), SAD("低落", "☁"), NERVOUS("紧张", "◇")
}

data class Entry(
    val id: String,
    val title: String,
    val body: String,
    val date: LocalDate,
    val mood: Mood?,
    val tags: List<String>,
    val images: List<String>,
    val contentVersion: Long,
    val contentHash: String,
    val isSample: Boolean = false,
    val demoEmotionCode: String? = null
) {
    val displayTitle: String
        get() = title.ifBlank { body.lineSequence().firstOrNull().orEmpty().take(20).ifBlank { "未命名日记" } }

    fun toInput() = EntryInput(title, body, mood, tags, images)
}

data class EntryInput(
    val title: String = "",
    val body: String = "",
    val mood: Mood? = null,
    val tags: List<String> = emptyList(),
    val images: List<String> = emptyList()
) {
    val hasContent: Boolean
        get() = title.isNotBlank() || body.isNotBlank() || mood != null || tags.isNotEmpty() || images.isNotEmpty()
}

enum class DraftSource { HOME_QUICK, FULL_EDITOR }

data class Draft(
    val id: String,
    val input: EntryInput,
    val source: DraftSource,
    val entryId: String?,
    val date: LocalDate,
    val zoneId: String,
    val createdAt: Long
) {
    companion object {
        fun new(input: EntryInput = EntryInput(), entry: Entry? = null, source: DraftSource = DraftSource.FULL_EDITOR): Draft {
            val zone = ZoneId.systemDefault()
            return Draft(
                UUID.randomUUID().toString(), input, source, entry?.id, entry?.date ?: LocalDate.now(zone),
                zone.id, System.currentTimeMillis()
            )
        }
    }
}
