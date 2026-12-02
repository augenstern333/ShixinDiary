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
    var followLatest by remember { mutableStateOf(true) }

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
                        "SENDING" -> Row(
                            Modifier.padding(start = 4.dp, top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.size(12.dp), color = Accent, strokeWidth = 2.dp)
                            Caption("小猫正在思考…")
                        }
                        "FAILED" -> ChatFailureMessage(
                            turn, vm.chatSending, onSettings = { vm.open(Screen.CONSENT) },
                            onRetry = { vm.retryChat(turn.requestId) }
                        )
                        else -> turn.reply?.let { ChatBubble(it, own = false) }
                    }
                }
            }
            if (chat.isNotEmpty() || greeting == null) {
                item(key = "opening-greeting") { ChatBubble("你好呀。今天有什么想说的？", own = false) }
            }
        }
        PartnerComposer(vm, Modifier.padding(top = 4.dp, bottom = 8.dp), onSend = {
            followLatest = true
            vm.sendChat()
        })
    }
}

@Composable
private fun ChatFailureMessage(turn: ChatTurn, sending: Boolean, onSettings: () -> Unit, onRetry: () -> Unit) {
    val settingsLabel = when (turn.error) {
        "UNAUTHORIZED", "LOCAL_NETWORK_PERMISSION" -> "连接设置"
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
        Surface(
            modifier = Modifier.widthIn(max = maxWidth * .86f),
            shape = shape, color = if (own) PeachSoft else Paper,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Text(text, Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph))
        }
    }
}

@Composable
fun SettingsScreen(vm: DiaryViewModel) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PaperCard(Modifier.clickable(role = Role.Button) { vm.open(Screen.CONSENT) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("AI 与隐私", style = MaterialTheme.typography.titleMedium)
                    Caption("管理日记情绪分析与伙伴聊天授权")
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
            }
        }
        Caption("拾心 · 日记和草稿保存在本机。")
    }
}

@Composable
fun ConsentScreen(vm: DiaryViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var localNetworkAllowed by remember { mutableStateOf(canReachLocalEmotionService(context)) }
    val localNetworkRequest = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> localNetworkAllowed = granted }
    val permissions by vm.consentState.collectAsState()
    var confirming by remember { mutableStateOf<OnlineFeature?>(null) }
    var editingSession by remember { mutableStateOf<OnlineFeature?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("你可以随时调整各项授权。")
        OnlineFeature.entries.forEach { feature ->
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(feature.title, style = MaterialTheme.typography.titleMedium)
                        Caption(feature.description)
                        if (feature == OnlineFeature.EMOTION) Caption(vm.serviceLocation)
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
            Text("情绪分析服务", style = MaterialTheme.typography.titleMedium)
            Caption(when {
                !vm.serviceConfigured -> "这个安装包尚未配置项目服务。"
                vm.sessionConfigured -> "已保存连接凭据，凭据过期后可更换。"
                else -> "需要项目提供的限期连接凭据。"
            })
            if (vm.serviceConfigured && !localNetworkAllowed) {
                Caption("Android 需要本地网络权限才能连接模拟器宿主机。")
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
            Caption(when {
                !vm.chatServiceConfigured -> "这个安装包尚未配置聊天服务。"
                vm.chatSessionConfigured -> "已保存聊天连接凭据。"
                BuildConfig.DEBUG -> "点「连接 DeepSeek」填写 Key，聊天凭据会自动保存。"
                else -> "请填写项目提供的聊天连接凭据。"
            })
            if (vm.chatServiceConfigured) {
                if (BuildConfig.DEBUG) {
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
