package cn.shixin.diary

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

enum class Screen(val title: String) {
    HOME("首页"), DIARY("日记"), REVIEW("回顾"), PARTNER("伙伴"),
    DRAFTS("我的草稿"), EDIT("写日记"), DETAIL("日记详情"), SEARCH("搜索日记"),
    SETTINGS("设置"), CONSENT("AI 与隐私"), CHAT("小猫伙伴")
}

enum class OnlineFeature(val title: String, val description: String) {
    FINE("具体情绪分析", "启用后，保存日记或手动分析时会把正文发送给拾心情绪分类服务。"),
    CHAT("伙伴聊天", "将本条消息与必要的近期对话发送给在线语言模型。")
}

data class ChatTurn(
    val id: Long,
    val message: String,
    val reply: String? = null,
    val failed: Boolean = false,
    val createdOn: java.time.LocalDate = java.time.LocalDate.now()
)

class DiaryViewModel(
    val repository: DiaryRepository = FakeDiaryRepository(),
    private val analyzer: EmotionAnalyzer? = BuildConfig.EMOTION_SERVICE_URL.takeIf(String::isNotBlank)
        ?.let(::HttpEmotionAnalyzer)
) : ViewModel() {
    private val stack = mutableStateListOf(Screen.HOME)
    val screen: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1 || screen != Screen.HOME

    var quick by mutableStateOf("")
    var searchQuery by mutableStateOf("")
    var input by mutableStateOf(EntryInput())
    var detailId by mutableStateOf<Long?>(null)
        private set
    var photoPickerRequested by mutableStateOf(false)
        private set
    var editorTitle by mutableStateOf("写日记")
        private set
    var selectedDiaryId by mutableStateOf<Long?>(null)
        private set
    var selectedDiaryDay by mutableStateOf<java.time.LocalDate?>(null)
        private set
    var catGreeting by mutableStateOf(false)
    var onlineFeatures by mutableStateOf(emptySet<OnlineFeature>())
        private set
    val emotionServiceAvailable: Boolean get() = analyzer != null
    val canAnalyzeEmotion: Boolean get() = emotionServiceAvailable && OnlineFeature.FINE in onlineFeatures
    private val emotionJobs = mutableMapOf<Long, Job>()
    var simulateChatError by mutableStateOf(false)
    var chatText by mutableStateOf("")
    val chat = mutableStateListOf<ChatTurn>()
    private var entryId: Long? = null
    private var draftId: Long? = null
    private var editingQuick = false
    private var editorBaseline = EntryInput()
    private var nextChatId = 1L

    fun open(destination: Screen) {
        if (screen != destination) stack.add(destination)
    }

    fun tab(destination: Screen) {
        catGreeting = false
        stack.clear()
        stack.add(destination)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
        else if (screen != Screen.HOME) tab(Screen.HOME)
    }

    fun diary(entry: Entry? = null) {
        selectedDiaryId = entry?.id
        selectedDiaryDay = entry?.date
        tab(Screen.DIARY)
    }

    fun selectDiary(day: java.time.LocalDate, id: Long? = null) {
        selectedDiaryDay = day
        selectedDiaryId = id
    }

    fun detail(entry: Entry) {
        detailId = entry.id
        selectDiary(entry.date, entry.id)
        open(Screen.DETAIL)
    }

    fun edit(entry: Entry? = null, draft: Draft? = null, fromQuick: Boolean = false, pickImages: Boolean = false) {
        photoPickerRequested = pickImages
        entryId = entry?.id ?: draft?.entryId
        draftId = draft?.id
        editingQuick = fromQuick
        editorTitle = if (entryId != null) "编辑日记" else "写日记"
        input = draft?.input ?: entry?.let { EntryInput(it.title, it.body, it.mood, it.tags, it.images) }
            ?: EntryInput(body = if (fromQuick) quick else "")
        editorBaseline = input
        open(Screen.EDIT)
    }

    fun consumePhotoPickerRequest() {
        photoPickerRequested = false
    }

    fun leaveEditor(): Boolean {
        if (input != editorBaseline && saveEditor(asDraft = true)) return true
        back()
        return false
    }

    fun saveQuick(): Boolean {
        val saved = repository.save(EntryInput(body = quick)) ?: return false
        analyzeEmotion(saved)
        quick = ""
        return true
    }

    fun saveEditor(asDraft: Boolean): Boolean {
        if (asDraft) {
            if (repository.saveDraft(input, draftId, entryId) == null) return false
        } else {
            val saved = repository.save(input, entryId) ?: return false
            if (saved.emotionStatus == EmotionStatus.NOT_ANALYZED) analyzeEmotion(saved)
            selectDiary(saved.date, saved.id)
            draftId?.let(repository::deleteDraft)
        }
        if (editingQuick) quick = ""
        back()
        return true
    }

    fun toggle(feature: OnlineFeature, allowed: Boolean) {
        onlineFeatures = if (allowed) onlineFeatures + feature else onlineFeatures - feature
        if (feature == OnlineFeature.FINE && !allowed) {
            emotionJobs.values.forEach { it.cancel() }
            emotionJobs.clear()
            repository.entries.value.filter { it.emotionStatus == EmotionStatus.PENDING }.forEach {
                repository.setEmotionAnalysis(it.id, it.bodyRevision, null)
            }
        }
    }

    fun analyzeEmotion(entry: Entry) {
        val service = analyzer ?: return
        val current = repository.entries.value.firstOrNull { it.id == entry.id } ?: return
        if (!canAnalyzeEmotion || current.emotionStatus == EmotionStatus.PENDING) return
        emotionJobs.remove(current.id)?.cancel()
        repository.setEmotionAnalysis(current.id, current.bodyRevision, EmotionAnalysis(EmotionStatus.PENDING))
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val analysis = service.analyze(current.body)
                repository.setEmotionAnalysis(current.id, current.bodyRevision, analysis)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                repository.setEmotionAnalysis(current.id, current.bodyRevision, EmotionAnalysis(EmotionStatus.FAILED))
            } finally {
                if (emotionJobs[current.id] == coroutineContext.job) emotionJobs.remove(current.id)
            }
        }
        emotionJobs[current.id] = job
        job.start()
    }

    fun deleteEntry(id: Long) {
        emotionJobs.remove(id)?.cancel()
        repository.delete(id)
    }

    fun openChat(prompt: String? = null) {
        if (prompt != null && chatText.isBlank()) chatText = prompt
        open(Screen.CHAT)
    }

    fun sendChat() {
        val message = chatText.trim()
        if (message.isEmpty()) return
        val id = nextChatId++
        chat.add(answer(ChatTurn(id, message)))
        chatText = ""
    }

    fun retryChat(id: Long) {
        val index = chat.indexOfFirst { it.id == id && it.failed }
        if (index >= 0) chat[index] = answer(chat[index])
    }

    private fun answer(turn: ChatTurn): ChatTurn {
        if (simulateChatError) return turn.copy(failed = true)
        val reply = if (turn.message.contains("累")) {
            "听起来今天花了不少力气。想聊聊哪一件事最让你累吗？"
        } else if (turn.message.contains("开心") || turn.message.contains("高兴")) {
            "这件事值得记下来。你最想留住的是哪个瞬间？"
        } else {
            "我在听。如果愿意，你可以从今天印象最深的一件事说起。"
        }
        return turn.copy(reply = reply, failed = false)
    }
}
