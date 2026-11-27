package cn.shixin.diary

import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class Mood(val title: String, val symbol: String) {
    HAPPY("开心", "☀"), TIRED("疲惫", "☾"), WARM("温暖", "♡"),
    CALM("平静", "○"), SAD("低落", "☁"), NERVOUS("紧张", "◇")
}

data class Entry(
    val id: Long,
    val title: String,
    val body: String,
    val date: LocalDate,
    val mood: Mood? = null,
    val tags: List<String> = emptyList(),
    val images: List<String> = emptyList(),
    val sample: Boolean = false,
    val bodyRevision: Long = 0,
    val emotionAnalysis: EmotionAnalysis? = null,
    val manualEmotion: DiaryEmotion? = null
) {
    val displayTitle: String get() = title.ifBlank { body.lineSequence().firstOrNull().orEmpty().take(20).ifBlank { "未命名日记" } }
    val effectiveEmotion: DiaryEmotion? get() = manualEmotion ?: emotionAnalysis?.emotion
    val emotionStatus: EmotionStatus get() = emotionAnalysis?.status ?: EmotionStatus.NOT_ANALYZED
}

data class EntryInput(
    val title: String = "",
    val body: String = "",
    val mood: Mood? = null,
    val tags: List<String> = emptyList(),
    val images: List<String> = emptyList()
)

data class Draft(val id: Long, val input: EntryInput, val entryId: Long? = null)

interface DiaryRepository {
    val entries: StateFlow<List<Entry>>
    val drafts: StateFlow<List<Draft>>
    fun save(input: EntryInput, entryId: Long? = null): Entry?
    fun setEmotionAnalysis(id: Long, bodyRevision: Long, analysis: EmotionAnalysis?)
    fun setManualEmotion(id: Long, emotion: DiaryEmotion?)
    fun delete(id: Long)
    fun saveDraft(input: EntryInput, draftId: Long? = null, entryId: Long? = null): Draft?
    fun deleteDraft(id: Long)
}

class FakeDiaryRepository(private val today: () -> LocalDate = { LocalDate.now() }) : DiaryRepository {
    private var nextId = 5L
    private val entryState = MutableStateFlow(seed(today()))
    private val draftState = MutableStateFlow<List<Draft>>(emptyList())
    override val entries: StateFlow<List<Entry>> = entryState
    override val drafts: StateFlow<List<Draft>> = draftState

    fun saveQuick(text: String): Entry? = save(EntryInput(body = text))

    override fun save(input: EntryInput, entryId: Long?): Entry? {
        val body = input.body.trim()
        if (body.isEmpty()) return null
        val previous = entryState.value.firstOrNull { it.id == entryId }
        val bodyChanged = previous != null && previous.body != body
        val entry = Entry(
            id = previous?.id ?: nextId++,
            title = input.title.trim(),
            body = body,
            date = previous?.date ?: today(),
            mood = input.mood,
            tags = input.tags.map(String::trim).filter(String::isNotEmpty).distinct(),
            images = input.images.distinct(),
            bodyRevision = (previous?.bodyRevision ?: 0) + if (bodyChanged) 1 else 0,
            emotionAnalysis = previous?.emotionAnalysis?.takeUnless { bodyChanged },
            manualEmotion = previous?.manualEmotion
        )
        entryState.update { entries ->
            if (previous == null) listOf(entry) + entries
            else entries.map { if (it.id == previous.id) entry else it }
        }
        return entry
    }

    override fun setEmotionAnalysis(id: Long, bodyRevision: Long, analysis: EmotionAnalysis?) {
        entryState.update { entries ->
            entries.map { entry ->
                if (entry.id == id && entry.bodyRevision == bodyRevision) entry.copy(emotionAnalysis = analysis)
                else entry
            }
        }
    }

    override fun setManualEmotion(id: Long, emotion: DiaryEmotion?) {
        entryState.update { entries ->
            entries.map { if (it.id == id) it.copy(manualEmotion = emotion) else it }
        }
    }

    override fun delete(id: Long) {
        entryState.update { entries -> entries.filterNot { it.id == id } }
        draftState.update { drafts -> drafts.filterNot { it.entryId == id } }
    }

    override fun saveDraft(input: EntryInput, draftId: Long?, entryId: Long?): Draft? {
        if (input.title.isBlank() && input.body.isBlank() && input.images.isEmpty() &&
            input.mood == null && input.tags.isEmpty()
        ) return null
        val draft = Draft(draftId ?: nextId++, input, entryId)
        draftState.update { listOf(draft) + it.filterNot { previous -> previous.id == draft.id } }
        return draft
    }

    override fun deleteDraft(id: Long) {
        draftState.update { drafts -> drafts.filterNot { it.id == id } }
    }

    private fun seed(date: LocalDate) = listOf(
        Entry(4, "忙碌但充实的一天", "今天终于把拖了很久的报告改完了。虽然过程有点累，但完成的时候特别有成就感！\n下午去图书馆看了一会儿书，窗外阳光很暖，整个人都放松了不少。", date, Mood.WARM, listOf("学习", "日常"), sample = true),
        Entry(3, "一个放松又充电的周末", "看了喜欢的电影，出来时天还亮着。沿着小路慢慢走回家，整个人都轻松了。", date.minusDays(1), Mood.HAPPY, listOf("生活"), sample = true),
        Entry(2, "有点疲惫的一天", "工作有点多，脑袋快转不动了。晚上给自己热了杯牛奶，决定早点休息。", date.minusDays(2), Mood.TIRED, sample = true),
        Entry(1, "意外的小惊喜", "收到了好久没联系的朋友的消息，心里暖暖的。约好了下周见面。", date.minusDays(3), Mood.WARM, sample = true)
    )
}

fun List<Entry>.search(query: String): List<Entry> {
    val keyword = query.trim()
    return if (keyword.isEmpty()) this else filter { entry ->
        entry.displayTitle.contains(keyword, ignoreCase = true) || entry.body.contains(keyword, ignoreCase = true)
    }
}
