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
    var positioned by remember { mutableStateOf(false) }
    LaunchedEffect(chat.size, chat.lastOrNull()?.state) {
        if (chat.isEmpty()) return@LaunchedEffect
        val lastVisible = chatState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (!positioned || lastVisible >= chat.lastIndex) chatState.scrollToItem(chat.size)
        positioned = true
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CatPortrait(Modifier.size(68.dp, 45.dp))
            Column(Modifier.padding(start = 10.dp)) {
                Text("小猫伙伴", style = MaterialTheme.typography.headlineMedium)
                Caption("伙伴聊天")
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = chatState,
            verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            item { ChatBubble("你好呀。今天有什么想说的？", own = false) }
            items(chat, key = { it.requestId }) { turn ->
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    ChatBubble(turn.message, own = true)
                    when (turn.state) {
                        "SENDING" -> Caption("小猫正在思考…")
                        "FAILED" -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Caption(chatErrorText(turn.error), Modifier.weight(1f))
                            if (turn.error in setOf("UNAUTHORIZED", "LOCAL_NETWORK_PERMISSION")) {
                                TextButton(onClick = { vm.open(Screen.CONSENT) }) { Text("连接设置") }
                            }
                            TextButton(enabled = !vm.chatSending, onClick = { vm.retryChat(turn.requestId) }) {
                                Text("重试")
                            }
                        }
                        else -> turn.reply?.let { ChatBubble(it, own = false) }
                    }
                }
            }
        }
        PartnerComposer(vm, Modifier.padding(vertical = 8.dp), onSend = vm::sendChat)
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
    "CONTENT_FILTERED" -> "这条消息暂时无法获得回复。"
    "VALIDATION_ERROR" -> "消息超出服务允许的长度。"
    "INTERRUPTED" -> "上次发送已中断，可以重试。"
    else -> "暂时没收到回复，可以重试。"
}

@Composable
private fun ChatBubble(text: String, own: Boolean) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (own) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(shape = RoundedCornerShape(17.dp), color = if (own) PeachSoft else Paper,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            modifier = Modifier.fillMaxWidth(.82f)) {
            Text(text, Modifier.padding(13.dp), style = MaterialTheme.typography.bodyLarge)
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
        Caption("两项授权相互独立，你可以随时关闭。")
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
