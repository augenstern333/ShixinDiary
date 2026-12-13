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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Screen(val title: String) {
    HOME("首页"), DIARY("日记"), REVIEW("回顾"), PARTNER("伙伴"),
    DRAFTS("我的草稿"), EDIT("写日记"), DETAIL("日记详情"), SEARCH("搜索日记"),
    CONSENT("设置与隐私"), CHAT("小猫伙伴")
}

internal enum class OnlineFeature(val purpose: EmotionConsentKind, val title: String, val description: String) {
    EMOTION(EmotionConsentKind.EMOTION, "日记情绪分析", "将正式日记正文和分析所需的编号发送给项目的 MacBERT 服务。"),
    CHAT(EmotionConsentKind.AGENT_CHAT, "伙伴聊天", "将当前消息和必要的近期对话经项目后端发送给 DeepSeek 处理。"),
    PARTNER_DIARY(EmotionConsentKind.PARTNER_DIARY, "让小猫了解我的日记",
        "开启后，在线聊天可能将近 7 天最多 3 篇正式日记的日期、标题、正文片段和有效情绪经项目后端发送给 DeepSeek。首页问候只使用情绪概况。"),
    PARTNER_CARE(EmotionConsentKind.PARTNER_CARE, "小猫主动关心",
        "允许小猫在 App 内偶尔邀请你分享开心的事，或在你心情不好时陪你聊聊。需要开启伙伴聊天和日记感知。")
}

class DiaryViewModel(application: Application, internal val storageKey: String) : AndroidViewModel(application) {
    private val repository = RoomDiaryRepository.get(application, storageKey)
    private val session = EmotionSession(application, storageKey = storageKey)
    private val chatSession = EmotionSession(application, EmotionConsentKind.AGENT_CHAT, storageKey)
    private val chatStore = repository.partnerChat
    private val chatClient = ChatClient(BuildConfig.CHAT_API_URL)
    private val chatRecovery = viewModelScope.launch { reportFailure { chatStore.recoverInterrupted() } }
    internal val chatServiceConfigured = BuildConfig.CHAT_API_URL.isNotBlank()
    internal var chatSessionConfigured by mutableStateOf(chatSession.configured)
        private set
    internal var chatSending by mutableStateOf(false)
        private set
    internal val chat = chatStore.history.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private var chatJob: Job? = null
    internal var streamingReply by mutableStateOf("")
        private set
    internal var streamingRequestId by mutableStateOf<String?>(null)
        private set
    internal var emotionConnection by mutableStateOf("尚未检测连接")
        private set
    internal var chatConnection by mutableStateOf("尚未检测连接")
        private set
    internal var checkingEmotion by mutableStateOf(false)
        private set
    internal var checkingChat by mutableStateOf(false)
        private set
    internal var backupBusy by mutableStateOf(false)
        private set
    internal var backupStatus by mutableStateOf("备份文件保存在你选择的位置。")
        private set
    internal var backupPreview by mutableStateOf<BackupPreview?>(null)
        private set

    internal fun dismissBackupPreview() {
        if (backupBusy) return
        backupPreview?.discard()
        backupPreview = null
    }

    internal fun exportBackup(uri: Uri) {
        if (backupBusy || !ready) return
        backupBusy = true
        backupStatus = "正在导出…"
        viewModelScope.launch {
            try {
                saves.withLock {
                    persistQuick()
                    withContext(Dispatchers.IO) {
                        val output = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                            ?: throw IOException("无法创建备份文件。")
                        output.use { repository.exportBackup(it) }
                    }
                }
                backupStatus = "备份已导出。"
            } catch (error: CancellationException) { throw error
            } catch (_: Exception) {
                backupStatus = "导出未完成，请检查存储空间和文件权限后重试。"
            } finally { backupBusy = false }
        }
    }

    internal fun previewBackup(uri: Uri) {
        if (backupBusy || !ready) return
        dismissBackupPreview()
        backupBusy = true
        backupStatus = "正在校验备份…"
        viewModelScope.launch {
            var prepared: BackupPreview? = null
            try {
                backupPreview = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val input = app.contentResolver.openInputStream(uri) ?: throw IOException()
                    input.use { DiaryBackup.read(it, app.cacheDir) }.also { prepared = it }
                }
                backupStatus = "校验完成，等待确认恢复。"
            } catch (error: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { prepared?.discard() }
                throw error
            } catch (_: Exception) {
                backupStatus = "无法读取备份，请检查文件格式、完整性及文件权限。"
            } finally { backupBusy = false }
        }
    }

    internal fun importBackup() {
        val preview = backupPreview ?: return
        if (backupBusy) return
        backupBusy = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { repository.importBackup(preview) }
                backupStatus = "已恢复 ${result.diaries} 篇日记、${result.drafts} 篇草稿，跳过 ${result.skipped} 条重复记录。"
            } catch (error: CancellationException) { throw error
            } catch (_: Exception) {
                backupStatus = "恢复失败，现有记录未被覆盖。请检查备份和存储空间。"
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { preview.discard() }
                backupPreview = null
                backupBusy = false
            }
        }
    }

    internal fun checkConnection(chat: Boolean) {
        if (if (chat) checkingChat else checkingEmotion) return
        if (chat) checkingChat = true else checkingEmotion = true
        viewModelScope.launch {
            try {
                val result = if (!canReachLocalEmotionService(getApplication<Application>())) {
                    "请先允许访问本机服务。"
                } else ServiceConnection.check(
                    if (chat) BuildConfig.CHAT_API_URL else BuildConfig.EMOTION_API_URL,
                    if (chat) chatSession.token() else session.token(), chat)
                if (chat) chatConnection = result else emotionConnection = result
            } finally {
                if (chat) checkingChat = false else checkingEmotion = false
            }
        }
    }

    fun stopChat() { chatJob?.cancel() }
    internal val consentState = repository.emotions.consents.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    internal val emotionOverview = repository.emotions.overview().stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap()
    )
    internal var sessionConfigured by mutableStateOf(session.configured)
        private set
    internal val serviceConfigured = BuildConfig.EMOTION_API_URL.isNotBlank()
    internal val serviceLocation = if (BuildConfig.DEBUG) "本机调试服务" else "项目 HTTPS 服务"
    internal val demoEntries = if (BuildConfig.DEBUG) demoDiaries(java.time.LocalDate.now()) else emptyList()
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
        private set
    internal var catGreetingText by mutableStateOf("")
        private set
    internal var carePrompt by mutableStateOf<PartnerCarePrompt?>(null)
        private set
    internal var chatGreetingIntro by mutableStateOf<String?>(null)
        private set
    private val partnerPreferences = application.getSharedPreferences(
        accountStorageName("partner_home", storageKey), android.content.Context.MODE_PRIVATE
    )
    private var greetingJob: Job? = null
    private var cachedGreeting: Pair<String, String>? = null
    var chatText by mutableStateOf("")

    private val saves = Mutex()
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
                    scheduleEmotion()
                }
            } finally {
                loading = false
            }
        }
    }

    fun search(query: String) = repository.search(query)
        .catch {
            storageError = "搜索失败，请重试。"
            emit(emptyList())
        }
        .map { it.withDemoDiaries(demoEntries.matchDemoDiaries(query)) }

    fun open(destination: Screen) {
        if (screen != destination) stack.add(destination)
    }

    fun tab(destination: Screen) {
        catGreeting = false
        clearGreeting()
        chatGreetingIntro = null
        stack.clear()
        stack.add(destination)
    }

    fun back() {
        if (screen == Screen.CHAT) chatGreetingIntro = null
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

    // 把当前编辑内容和新选照片一起交给仓库，成功后用已保存的草稿刷新编辑区。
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
        viewModelScope.launch { reportFailure { saveDrafts() } }
    }

    internal suspend fun saveDrafts() {
        if (!ready) return
        saves.withLock {
            persistQuick()
            persistEditor()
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
            scheduleEmotion()
        }
    }

    // 先保存编辑内容。正式发布时再生成日记记录，并触发后台分析调度。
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
        if (!asDraft) scheduleEmotion()
    }

    fun deleteQuick() = write {
        repository.removeQuick()
        clearQuick()
    }

    fun deleteEntry(id: String, onDeleted: () -> Unit = {}) = write {
        val task = repository.emotions.active(id)
        repository.deleteEntry(id)
        onDeleted()
        if (task != null) EmotionScheduling.cancel(getApplication<Application>(), listOf(task.id), storageKey)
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

    internal fun toggle(feature: OnlineFeature, allowed: Boolean) = write {
        if (feature == OnlineFeature.CHAT) {
            chatRecovery.join()
            chatStore.setConsent(allowed)
            if (!allowed) {
                chatJob?.cancel()
                clearDiaryPrompts()
            }
            return@write
        }
        if (feature == OnlineFeature.PARTNER_DIARY) {
            chatStore.setDiaryConsent(allowed)
            if (!allowed) clearDiaryPrompts()
            return@write
        }
        val canceled = repository.emotions.setConsent(feature.purpose, allowed)
        if (feature == OnlineFeature.PARTNER_CARE && !allowed) carePrompt = null
        if (canceled.isNotEmpty()) EmotionScheduling.cancel(getApplication<Application>(), canceled, storageKey)
        if (feature == OnlineFeature.EMOTION && allowed) scheduleEmotion()
    }

    internal fun replaceEmotionSession(token: String) = write {
        try {
            if (token.isBlank()) session.clear() else session.save(token.trim())
            sessionConfigured = session.configured
            emotionConnection = "凭据已更新，请检测连接"
            scheduleEmotion()
        } catch (_: java.security.GeneralSecurityException) {
            storageError = "设备无法保存连接凭据，请重试。"
        } catch (_: IllegalStateException) {
            storageError = "设备无法保存连接凭据，请重试。"
        }
    }

    internal fun replaceChatSession(token: String) = write {
        try {
            if (token.isBlank()) chatSession.clear() else chatSession.save(token.trim())
            chatSessionConfigured = chatSession.configured
            chatConnection = "凭据已更新，请检测连接"
        } catch (_: java.security.GeneralSecurityException) {
            storageError = "无法保存聊天凭据。"
        } catch (_: IllegalStateException) {
            storageError = "无法保存聊天凭据。"
        }
    }

    internal fun analyze(entry: Entry) = write {
        if (!serviceConfigured || !sessionConfigured) {
            storageError = "请先在「AI 与隐私」配置情绪分析服务。"
        } else if (repository.emotions.request(entry.id) == null) {
            storageError = "请先允许日记情绪分析。"
        } else {
            scheduleEmotion()
        }
    }

    internal fun correct(entry: Entry, kind: CorrectionKind, label: EmotionLabel? = null) = write {
        if (!repository.emotions.correct(entry.id, entry.contentVersion, entry.contentHash, kind, label)) {
            storageError = "正文版本已变化，请重新打开日记后再修正。"
        }
    }

    internal fun emotionHistory(diaryId: String) = repository.emotions.history(diaryId)

    private suspend fun scheduleEmotion() {
        try {
            EmotionScheduling.enqueue(getApplication<Application>(), repository.emotions.active(), storageKey)
        } catch (_: IllegalStateException) {
            storageError = "分析任务已保存，将在下次打开应用时恢复。"
        }
    }

    private fun fallbackGreeting() = localCatGreeting(
        java.time.LocalDate.now(), chat.value.any { it.state == "SENT" }
    )

    private fun clearGreeting() {
        greetingJob?.cancel()
        catGreetingText = fallbackGreeting()
    }

    private fun clearDiaryPrompts() {
        clearGreeting()
        cachedGreeting = null
        carePrompt = null
        chatGreetingIntro = null
    }

    internal fun toggleCatGreeting() {
        catGreeting = !catGreeting
        if (catGreeting) refreshCatGreeting() else clearGreeting()
    }

    internal fun refreshCatGreeting() {
        if (!ready || !catGreeting || screen != Screen.HOME) return
        clearGreeting()
        greetingJob = viewModelScope.launch {
            reportFailure {
                val context = chatStore.homeContext() ?: return@reportFailure
                if (context.moodSignals.isEmpty()) return@reportFailure
                val key = "${java.time.LocalDate.now()}:${context.key}"
                cachedGreeting?.takeIf { it.first == key }?.let {
                    catGreetingText = it.second
                    return@reportFailure
                }
                if (!chatServiceConfigured || !canReachLocalEmotionService(getApplication<Application>())) return@reportFailure
                val token = chatSession.token() ?: return@reportFailure
                val turn = greetingTurn(context.moodSignals)
                val reply = try {
                    chatClient.send(turn, emptyList(), token) { send -> chatStore.sendGreetingIfAllowed(context.key, send) }
                } catch (_: IOException) {
                    null
                }
                if (screen == Screen.HOME && catGreeting && chatStore.homeContext()?.key == context.key) {
                    val line = reply?.text?.takeIf { it.length in 1..45 && !it.contains('\n') } ?: fallbackGreeting()
                    cachedGreeting = key to line
                    catGreetingText = line
                }
            }
        }
    }

    internal fun refreshCarePrompt() {
        if (!ready || screen != Screen.HOME) return
        viewModelScope.launch {
            reportFailure {
                val enabled = consentState.value.any { it.purpose == EmotionConsentKind.PARTNER_CARE.key && it.granted }
                val context = if (enabled) chatStore.homeContext() else null
                val topic = context?.let { careTopic(it.moodSignals) }
                if (context == null || topic == null) {
                    carePrompt = null
                    return@reportFailure
                }
                if (carePrompt?.key == context.key || screen != Screen.HOME) return@reportFailure
                carePrompt = null
                val now = System.currentTimeMillis()
                val last = partnerPreferences.getLong("care_last_shown", 0)
                if (now - last < 24 * 60 * 60 * 1000L) return@reportFailure
                partnerPreferences.edit().putLong("care_last_shown", now).apply()
                val text = if (topic == EmotionLabel.JOY) "喵，想和我分享那件开心的事吗？"
                else "喵，我在这里。想停一停，聊两句吗？"
                carePrompt = PartnerCarePrompt(context.key, text)
            }
        }
    }

    internal fun dismissCarePrompt() {
        partnerPreferences.edit().putLong("care_last_shown", System.currentTimeMillis()).apply()
        carePrompt = null
    }

    internal fun chatFromCatGreeting(text: String, fromCare: Boolean = false) {
        if (fromCare) dismissCarePrompt()
        if (catGreeting) toggleCatGreeting()
        chatGreetingIntro = text
        openChat()
    }

    internal var chatJumpTarget by mutableStateOf<String?>(null)
        private set

    fun openChat(requestId: String? = null) {
        chatJumpTarget = requestId
        open(Screen.CHAT)
    }

    // 点击发送后先准备本地消息，再让 ChatClient 发请求。失败的消息仍可在原记录上重试。
    fun sendChat() {
        val message = chatText.trim()
        if (message.isEmpty()) return
        if (message.length > CHAT_MAX_INPUT) {
            storageError = "一条消息最多可输入 1600 字符。"
            return
        }
        submitChat {
            chatStore.start(message)?.also {
                if (chatText.trim() == message) chatText = ""
                chatGreetingIntro = null
            }
        }
    }

    fun retryChat(id: String) = submitChat { chatStore.retry(id) }

    // 先检查授权并准备本地消息，再发送请求。只有完整的回复才标记为成功。
    private fun submitChat(prepare: suspend () -> ChatTurn?) {
        if (chatSending || !ready) return
        val granted = consentState.value.any { it.purpose == EmotionConsentKind.AGENT_CHAT.key && it.granted }
        if (!granted) {
            open(Screen.CONSENT)
            return
        }
        chatSending = true
        chatJob = viewModelScope.launch {
            try {
                chatRecovery.join()
                val turn = prepare()
                if (turn == null) {
                    storageError = "这条消息目前无法发送，请稍后重试。"
                    return@launch
                }
                try {
                    if (!chatServiceConfigured) throw ChatFailure("MODEL_UNAVAILABLE")
                    if (!canReachLocalEmotionService(getApplication<Application>())) {
                        throw ChatFailure("LOCAL_NETWORK_PERMISSION")
                    }
                    val token = chatSession.token() ?: throw ChatFailure("CREDENTIAL_MISSING")
                    val context = chatStore.diaryContext(turn)
                    streamingRequestId = turn.requestId
                    streamingReply = ""
                    val reply = chatClient.send(turn, chatStore.recent(turn, context), token, context, onPartial = { text ->
                        withContext(Dispatchers.Main.immediate) { streamingReply = text }
                    }) { send ->
                        if (context == null) chatStore.sendIfAllowed(turn, send)
                        else chatStore.sendWithDiaryIfAllowed(turn, context, send)
                    }
                    if (reply != null) chatStore.complete(turn, reply, context)
                    else chatStore.fail(turn, "DIARY_CONTEXT_CHANGED")
                } catch (error: ChatFailure) {
                    chatStore.fail(turn, error.code, error.retryAfterMs, streamingReply)
                } catch (error: CancellationException) {
                    withContext(NonCancellable) { chatStore.fail(turn, "STOPPED", partialReply = streamingReply) }
                    throw error
                } catch (_: IOException) {
                    chatStore.fail(turn, "NETWORK_ERROR", partialReply = streamingReply)
                }
            } catch (_: SQLException) {
                storageError = "聊天记录保存失败，请重试。"
            } finally {
                chatSending = false
                streamingReply = ""
                streamingRequestId = null
            }
        }
    }
}
