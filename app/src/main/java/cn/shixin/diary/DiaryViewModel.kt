package cn.shixin.diary

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.app.Application
import android.database.SQLException
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Screen(val title: String) {
    HOME("首页"), DIARY("日记"), REVIEW("回顾"), PARTNER("伙伴"),
    DRAFTS("我的草稿"), EDIT("写日记"), DETAIL("日记详情"), SEARCH("搜索日记"),
    SETTINGS("设置"), CONSENT("AI 与隐私"), CHAT("小猫伙伴")
}

enum class OnlineFeature(val title: String, val description: String) {
    COARSE("情感倾向分析", "将日记文字发送给项目的 RoBERTa 分类服务。"),
    FINE("具体情绪分析", "将获授权的日记文字发送给项目的 MacBERT 情绪分类服务。"),
    CHAT("伙伴聊天", "将本条消息与必要的近期对话发送给在线语言模型。")
}

data class ChatTurn(
    val id: Long,
    val message: String,
    val reply: String? = null,
    val failed: Boolean = false,
    val createdOn: java.time.LocalDate = java.time.LocalDate.now()
)

class DiaryViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = RoomDiaryRepository.get(application)
    val entries = repository.entries.catch { storageError = "无法读取本地日记。" }
    val drafts = repository.drafts.catch { storageError = "无法读取本地草稿。" }
    private val stack = mutableStateListOf(Screen.HOME)
    val screen: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1 || screen != Screen.HOME

    var ready by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var storageError by mutableStateOf<String?>(null)
        private set
    var quick by mutableStateOf("")
        private set
    var searchQuery by mutableStateOf("")
    var input by mutableStateOf(EntryInput())
        private set
    var detailId by mutableStateOf<String?>(null)
        private set
    var photoPickerRequested by mutableStateOf(false)
        private set
    var editorTitle by mutableStateOf("写日记")
        private set
    var selectedDiaryId by mutableStateOf<String?>(null)
        private set
    var selectedDiaryDay by mutableStateOf<java.time.LocalDate?>(null)
        private set
    var catGreeting by mutableStateOf(false)
    var onlineFeatures by mutableStateOf(emptySet<OnlineFeature>())
        private set
    var simulateChatError by mutableStateOf(false)
    var chatText by mutableStateOf("")
    val chat = mutableStateListOf<ChatTurn>()

    private val saves = Mutex()
    private var nextChatId = 1L
    private var quickWrite: Job? = null
    private var editorWrite: Job? = null
    private var writtenQuick = ""
    private var activeDraft: Draft? = null
    private var writtenEditor = EntryInput()

    init {
        loadDrafts()
    }

    fun loadDrafts() {
        if (loading || ready) return
        loading = true
        viewModelScope.launch {
            try {
                reportFailure {
                    val restored = repository.quick()?.input?.body.orEmpty()
                    quick = restored
                    writtenQuick = restored
                    ready = true
                    repository.recoverImageCleanup()
                }
            } finally {
                loading = false
            }
        }
    }

    fun search(query: String) = repository.search(query).catch {
        storageError = "搜索失败，请重试。"
        emit(emptyList())
    }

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

    fun selectDiary(day: java.time.LocalDate, id: String? = null) {
        selectedDiaryDay = day
        selectedDiaryId = id
    }

    fun detail(entry: Entry) {
        detailId = entry.id
        selectDiary(entry.date, entry.id)
        open(Screen.DETAIL)
    }

    fun edit(entry: Entry? = null, draft: Draft? = null, fromQuick: Boolean = false, pickImages: Boolean = false) {
        if (busy) return
        if (fromQuick) {
            write {
                persistQuick()
                val moved = repository.moveQuickToEditor()
                clearQuick()
                openEditor(moved ?: Draft.new(), pickImages)
            }
        } else {
            openEditor(draft ?: Draft.new(entry?.toInput() ?: EntryInput(), entry), pickImages)
        }
    }

    private fun openEditor(draft: Draft, pickImages: Boolean) {
        activeDraft = draft
        input = draft.input
        writtenEditor = input
        editorTitle = if (draft.entryId != null) "编辑日记" else "写日记"
        photoPickerRequested = pickImages
        open(Screen.EDIT)
    }

    fun consumePhotoPickerRequest() {
        photoPickerRequested = false
    }

    fun changeQuick(value: String) {
        if (busy || !ready || quick == value) return
        quick = value
        if (quickWrite?.isActive == true) return
        quickWrite = viewModelScope.launch {
            reportFailure { saves.withLock { persistQuick() } }
        }
    }

    fun changeInput(value: EntryInput) {
        if (busy || activeDraft == null || value == input) return
        input = value
        if (editorWrite?.isActive == true) return
        editorWrite = viewModelScope.launch {
            reportFailure { saves.withLock { persistEditor() } }
        }
    }

    fun addPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        write {
            val draft = activeDraft ?: return@write
            val result = repository.addPhotos(draft.copy(input = input), uris)
            input = result.input
            writtenEditor = input
        }
    }

    fun flushDrafts() {
        if (!ready) return
        viewModelScope.launch {
            reportFailure {
                saves.withLock {
                    persistQuick()
                    persistEditor()
                }
            }
        }
    }

    fun leaveEditor(onSaved: (String) -> Unit) = write {
        val saved = input.hasContent && input != activeDraft?.input
        persistEditor()
        activeDraft = null
        back()
        if (saved) onSaved("已存为草稿")
    }

    fun saveQuick(onSaved: () -> Unit) = write {
        if (repository.publishQuick(quick) != null) {
            clearQuick()
            onSaved()
        }
    }

    fun saveEditor(asDraft: Boolean, onSaved: (String) -> Unit) = write {
        val draft = activeDraft ?: return@write
        if (!input.hasContent) return@write
        repository.saveDraft(draft.copy(input = input))
        writtenEditor = input
        if (!asDraft) {
            val saved = repository.publish(draft.id)
            if (saved == null) {
                storageError = "无法保存日记，请确认正文非空。"
                return@write
            }
            selectDiary(saved.date, saved.id)
        }
        activeDraft = null
        back()
        onSaved(if (asDraft) "已存为草稿" else "日记已保存")
    }

    fun deleteQuick() = write {
        repository.removeQuick()
        clearQuick()
    }

    fun deleteEntry(id: String, onDeleted: () -> Unit = {}) = write {
        repository.deleteEntry(id)
        onDeleted()
    }

    fun deleteDraft(id: String) = write { repository.deleteDraft(id) }

    fun clearError() {
        storageError = null
    }

    private suspend fun persistQuick() {
        while (writtenQuick != quick) {
            val snapshot = quick
            repository.updateQuick(snapshot)
            writtenQuick = snapshot
        }
    }

    private suspend fun persistEditor() {
        val draft = activeDraft ?: return
        while (writtenEditor != input) {
            val snapshot = input
            repository.saveDraft(draft.copy(input = snapshot))
            writtenEditor = snapshot
        }
    }

    private fun clearQuick() {
        quick = ""
        writtenQuick = ""
    }

    private fun write(action: suspend () -> Unit) {
        if (busy || !ready) return
        busy = true
        viewModelScope.launch {
            try {
                reportFailure { saves.withLock { action() } }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun reportFailure(action: suspend () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            storageError = "未能保存图片或草稿，请检查存储空间后重试。"
        } catch (_: SQLException) {
            storageError = "本地数据操作失败，请重试。"
        } catch (_: SecurityException) {
            storageError = "无法打开所选图片，请重新选择。"
        }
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
