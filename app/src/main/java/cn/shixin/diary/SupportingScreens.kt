package cn.shixin.diary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp

@Composable
fun ChatScreen(vm: DiaryViewModel) {
    val chat by vm.chat.collectAsState()
    val chatState = rememberLazyListState()
    val greeting = vm.chatGreetingIntro
    val latestTurn = chat.lastOrNull()
    val jumpTarget = vm.chatJumpTarget
    var followLatest by remember(jumpTarget) { mutableStateOf(jumpTarget == null) }
    var didJump by remember(jumpTarget) { mutableStateOf(false) }
    val targetIndex = chat.indexOfLast { it.requestId == jumpTarget }
    LaunchedEffect(jumpTarget, targetIndex) {
        if (targetIndex >= 0 && !didJump) {
            chatState.scrollToItem(chat.lastIndex - targetIndex + if (greeting == null) 0 else 1)
            didJump = true
        }
    }

    LaunchedEffect(chatState) {
        snapshotFlow {
            if (chatState.isScrollInProgress) !chatState.canScrollBackward else null
        }.collect { pinned -> if (pinned != null) followLatest = pinned }
    }
    LaunchedEffect(latestTurn?.requestId, latestTurn?.state, greeting) {
        if (followLatest) chatState.requestScrollToItem(0)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = chatState,
            reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            greeting?.let { text ->
                item(key = "latest-greeting") { ChatBubble(text, own = false) }
            }
            items(chat.asReversed(), key = ChatTurn::requestId) { turn ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChatBubble(turn.message, own = true)
                    when (turn.state) {
                        "SENDING" -> if (vm.streamingRequestId == turn.requestId && vm.streamingReply.isNotEmpty()) {
                            ChatBubble(vm.streamingReply, own = false)
                        } else Row(
                            Modifier.padding(start = 4.dp, top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.size(12.dp), color = Accent, strokeWidth = 2.dp)
                            Caption("小猫正在思考…")
                        }
                        "FAILED" -> {
                            turn.reply?.let { ChatBubble(it, own = false); Caption("回复未完成") }
                            ChatFailureMessage(turn, vm.chatSending, onSettings = { vm.open(Screen.CONSENT) },
                                onRetry = { vm.retryChat(turn.requestId) })
                        }
                        else -> turn.reply?.let { ChatBubble(it, own = false) }
                    }
                }
            }
            if (chat.isNotEmpty() || greeting == null) {
                item(key = "opening-greeting") { ChatBubble("你好呀。今天有什么想说的？", own = false) }
            }
        }
        // 聊天输入区的发送事件在这里交给 ViewModel，消息与回复状态由界面观察。
        PartnerComposer(vm, Modifier.padding(top = 4.dp, bottom = 8.dp), onSend = {
            followLatest = true
            vm.sendChat()
        })
    }
}

@Composable
private fun ChatFailureMessage(turn: ChatTurn, sending: Boolean, onSettings: () -> Unit, onRetry: () -> Unit) {
    val settingsLabel = when (turn.error) {
        "UNAUTHORIZED", "CREDENTIAL_MISSING", "SESSION_EXPIRED", "LOCAL_NETWORK_PERMISSION",
        "PROVIDER_AUTH_REQUIRED", "BALANCE_INSUFFICIENT", "PROVIDER_FORBIDDEN" -> "连接设置"
        "CONSENT_REQUIRED" -> "去授权"
        else -> null
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Caption(chatErrorText(turn.error))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            settingsLabel?.let { TextButton(onClick = onSettings) { Text(it) } }
            TextButton(enabled = !sending, onClick = onRetry) { Text("重试") }
        }
    }
}

private fun chatErrorText(code: String?) = when (code) {
    "NETWORK_ERROR" -> "网络连接失败，消息已保留。"
    "TIMEOUT" -> "等待回复超时，可以重试。"
    "RATE_LIMITED" -> "发送过于频繁，请稍后再试。"
    "MODEL_UNAVAILABLE" -> "伙伴服务暂不可用，消息已保留。"
    "UNAUTHORIZED" -> "聊天凭据未通过验证，请检查连接设置。"
    "CREDENTIAL_MISSING" -> "尚未保存聊天凭据，请在设置中填写。"
    "SESSION_EXPIRED" -> "聊天凭据已过期，请更换凭据。"
    "PROVIDER_AUTH_REQUIRED" -> "后端的 DeepSeek Key 无效，请更新服务配置。"
    "BALANCE_INSUFFICIENT" -> "DeepSeek 账户余额不足，消息已保留。"
    "PROVIDER_FORBIDDEN" -> "DeepSeek 拒绝访问，请检查账户权限。"
    "SERVICE_UNAVAILABLE" -> "聊天服务暂不可用，请稍后重试。"
    "STREAM_INTERRUPTED" -> "回复连接已中断，可以重试。"
    "STOPPED" -> "已停止生成，可以重试这条消息。"
    "LOCAL_NETWORK_PERMISSION" -> "先允许访问本机服务，再重试。"
    "CONSENT_REQUIRED" -> "聊天授权已关闭，消息已保留。"
    "DIARY_CONTEXT_CHANGED" -> "近期日记或授权已更新，可以重试这条消息。"
    "CONTENT_FILTERED" -> "这条消息暂时无法获得回复。"
    "VALIDATION_ERROR" -> "消息超出服务允许的长度。"
    "INTERRUPTED" -> "上次发送已中断，可以重试。"
    else -> "暂时没收到回复，可以重试。"
}

@Composable
private fun ChatBubble(text: String, own: Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = if (own) Alignment.CenterEnd else Alignment.CenterStart) {
        val shape = RoundedCornerShape(
            topStart = 17.dp, topEnd = 17.dp,
            bottomStart = if (own) 17.dp else 5.dp, bottomEnd = if (own) 5.dp else 17.dp
        )
        val bubbleWidth = maxWidth * .86f
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
            if (!own) PartnerCatArt(Modifier.size(32.dp))
            Surface(
                modifier = Modifier.widthIn(max = if (own) bubbleWidth else bubbleWidth - 38.dp),
                shape = shape, color = if (own) PeachSoft else Paper,
                border = androidx.compose.foundation.BorderStroke(1.dp, Line)
            ) {
                Text(text, Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph))
            }
        }
    }
}

@Composable
internal fun ConsentScreen(vm: DiaryViewModel, account: AccountViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var localNetworkAllowed by remember { mutableStateOf(canReachLocalEmotionService(context)) }
    val localNetworkRequest = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> localNetworkAllowed = granted }
    val permissions by vm.consentState.collectAsState()
    var confirming by remember { mutableStateOf<OnlineFeature?>(null) }
    var editingSession by remember { mutableStateOf<OnlineFeature?>(null) }
    var showConnections by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AccountCard(account, vm)
        BackupCard(vm)
        PaperCard {
            Text("AI 功能", style = MaterialTheme.typography.titleMedium)
            OnlineFeature.entries.forEachIndexed { index, feature ->
                if (index > 0) HorizontalDivider(color = Line)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(when (feature) {
                            OnlineFeature.EMOTION -> "日记分析"
                            OnlineFeature.CHAT -> "伙伴聊天"
                            OnlineFeature.PARTNER_DIARY -> "关联日记"
                            OnlineFeature.PARTNER_CARE -> "主动关心"
                        }, style = MaterialTheme.typography.bodyLarge)
                    }
                    Switch(
                        checked = permissions.any { it.purpose == feature.purpose.key && it.granted },
                        enabled = !vm.busy,
                        modifier = Modifier.semantics { contentDescription = feature.title },
                        onCheckedChange = { enabled -> if (enabled) confirming = feature else vm.toggle(feature, false) }
                    )
                }
            }
        }
        PaperCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("服务连接", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { showConnections = !showConnections }) { Text(if (showConnections) "收起" else "管理") }
            }
        }
        if (showConnections) {
        PaperCard {
            Text("情绪分析服务", style = MaterialTheme.typography.titleMedium)
            Caption(vm.emotionConnection)
            TextButton(enabled = !vm.checkingEmotion, onClick = { vm.checkConnection(false) }) {
                Text(if (vm.checkingEmotion) "正在检测…" else "检测情绪连接")
            }
            if (vm.serviceConfigured && !localNetworkAllowed) {
                TextButton(onClick = { localNetworkRequest.launch(LOCAL_EMOTION_PERMISSION) }) {
                    Text("允许访问本机服务")
                }
            }
            if (vm.serviceConfigured) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !vm.busy, onClick = { editingSession = OnlineFeature.EMOTION }) { Text("填写连接凭据") }
                    if (vm.sessionConfigured) TextButton(enabled = !vm.busy, onClick = { vm.replaceEmotionSession("") }) { Text("移除凭据") }
                }
            }
        }
        PaperCard {
            Text("伙伴聊天服务", style = MaterialTheme.typography.titleMedium)
            Caption(vm.chatConnection)
            TextButton(enabled = !vm.checkingChat, onClick = { vm.checkConnection(true) }) {
                Text(if (vm.checkingChat) "正在检测…" else "检测聊天连接")
            }
            if (vm.chatServiceConfigured) {
                if (BuildConfig.DEBUG && !BuildConfig.CHAT_API_URL.contains("127.0.0.1")) {
                    TextButton(enabled = !vm.busy, onClick = {
                        context.startActivity(android.content.Intent().setClassName(
                            context.packageName, "cn.shixin.diary.ChatSetupActivity"
                        ))
                    }) { Text("连接 DeepSeek") }
                }
                if (!localNetworkAllowed && !vm.serviceConfigured) {
                    TextButton(onClick = { localNetworkRequest.launch(LOCAL_EMOTION_PERMISSION) }) {
                        Text("允许访问本机服务")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !vm.busy, onClick = { editingSession = OnlineFeature.CHAT }) {
                        Text("填写聊天凭据")
                    }
                    if (vm.chatSessionConfigured) TextButton(enabled = !vm.busy, onClick = { vm.replaceChatSession("") }) {
                        Text("移除聊天凭据")
                    }
                }
            }
        }
        }
    }
    editingSession?.let { feature ->
        var token by remember(feature) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editingSession = null },
            title = { Text(if (feature == OnlineFeature.CHAT) "连接伙伴聊天服务" else "连接情绪分析服务") },
            text = {
                OutlinedTextField(
                    token, { token = it }, singleLine = true, label = { Text("连接凭据") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Password
                    ),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()
                )
            },
            confirmButton = {
                TextButton(enabled = EmotionSession.TOKEN.matches(token.trim()), onClick = {
                    if (feature == OnlineFeature.CHAT) vm.replaceChatSession(token.trim())
                    else vm.replaceEmotionSession(token.trim())
                    editingSession = null
                }) { Text("保存凭据") }
            },
            dismissButton = { TextButton(onClick = { editingSession = null }) { Text("取消") } }
        )
    }
    confirming?.let { feature ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("启用${feature.title}？") },
            text = {
                Text(if (feature == OnlineFeature.CHAT) feature.description +
                    "\n聊天历史保存在这台设备。开启后，只有你主动发送的消息及必要的近期聊天会发送。" else
                    "${feature.description}\n处理位置为${vm.serviceLocation}。草稿、图片和标签留在本机。")
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.toggle(feature, true)
                    confirming = null
                    if (!localNetworkAllowed) {
                        localNetworkRequest.launch(LOCAL_EMOTION_PERMISSION)
                    }
                }) { Text("同意") }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("取消") } }
        )
    }
}
