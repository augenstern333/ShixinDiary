package cn.shixin.diary

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

enum class Screen(val title: String) {
    HOME("首页"), DIARY("日记"), REVIEW("回顾"), PARTNER("伙伴"),
    DRAFTS("我的草稿"), EDIT("写日记"), DETAIL("日记详情"), SEARCH("搜索日记"),
    SETTINGS("设置"), CONSENT("AI 与隐私"), CHAT("小猫伙伴")
}

enum class OnlineFeature(val title: String, val description: String) {
    COARSE("情感倾向分析", "将日记文字发送给项目的 RoBERTa 分类服务。"),
    FINE("具体情绪分析", "将获授权的日记文字发送给 DeepSeek 语言模型。"),
    CHAT("伙伴聊天", "将本条消息与必要的近期对话发送给在线语言模型。")
}

data class ChatTurn(
    val id: Long,
    val message: String,
    val reply: String? = null,
    val failed: Boolean = false,
    val createdOn: java.time.LocalDate = java.time.LocalDate.now()
)

class DiaryViewModel : ViewModel() {
    val repository: DiaryRepository = FakeDiaryRepository()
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
        if (repository.save(EntryInput(body = quick)) == null) return false
        quick = ""
        return true
    }

    fun saveEditor(asDraft: Boolean): Boolean {
        if (asDraft) {
            if (repository.saveDraft(input, draftId, entryId) == null) return false
        } else {
            val saved = repository.save(input, entryId) ?: return false
            selectDiary(saved.date, saved.id)
            draftId?.let(repository::deleteDraft)
        }
        if (editingQuick) quick = ""
        back()
        return true
    }

    fun toggle(feature: OnlineFeature, allowed: Boolean) {
        onlineFeatures = if (allowed) onlineFeatures + feature else onlineFeatures - feature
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
