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
    val chatState = rememberLazyListState()
    LaunchedEffect(vm.chat.size) {
        if (vm.chat.isNotEmpty()) chatState.animateScrollToItem(vm.chat.size)
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CatPortrait(Modifier.size(68.dp, 45.dp))
            Column(Modifier.padding(start = 10.dp)) {
                Text("小猫伙伴", style = MaterialTheme.typography.headlineMedium)
                Caption("模拟聊天")
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = chatState,
            verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            item { ChatBubble("你好呀。今天有什么想说的？", own = false) }
            items(vm.chat, key = { it.id }) { turn ->
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    ChatBubble(turn.message, own = true)
                    if (turn.failed) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Caption("模拟发送失败")
                            TextButton(onClick = { vm.retryChat(turn.id) }) { Text("重试") }
                        }
                    } else {
                        turn.reply?.let { ChatBubble(it, own = false) }
                    }
                }
            }
        }
        PartnerComposer(vm, Modifier.padding(vertical = 8.dp), onSend = vm::sendChat)
    }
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
        PaperCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("模拟聊天失败", style = MaterialTheme.typography.titleMedium)
                    Caption("开启后可演示发送失败与重试。")
                }
                Switch(vm.simulateChatError, { vm.simulateChatError = it })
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
    var editingSession by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("两项授权相互独立。你可以随时关闭情绪分析。")
        OnlineFeature.entries.forEach { feature ->
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(feature.title, style = MaterialTheme.typography.titleMedium)
                        Caption(if (feature == OnlineFeature.CHAT) "伙伴聊天仍使用本地演示回复。" else feature.description)
                        if (feature == OnlineFeature.EMOTION) Caption(vm.serviceLocation)
                    }
                    Switch(
                        checked = permissions.any { it.purpose == feature.purpose.key && it.granted },
                        enabled = !vm.busy && feature == OnlineFeature.EMOTION,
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
                    TextButton(enabled = !vm.busy, onClick = { editingSession = true }) { Text("填写连接凭据") }
                    if (vm.sessionConfigured) TextButton(enabled = !vm.busy, onClick = { vm.replaceEmotionSession("") }) { Text("移除凭据") }
                }
            }
        }
    }
    if (editingSession) {
        var token by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editingSession = false },
            title = { Text("连接情绪分析服务") },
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
                    vm.replaceEmotionSession(token.trim())
                    editingSession = false
                }) { Text("保存凭据") }
            },
            dismissButton = { TextButton(onClick = { editingSession = false }) { Text("取消") } }
        )
    }
    confirming?.let { feature ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("启用${feature.title}？") },
            text = { Text("${feature.description}\n处理位置为${vm.serviceLocation}。草稿、图片和标签留在本机。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.toggle(feature, true)
                    confirming = null
                    if (feature == OnlineFeature.EMOTION && !localNetworkAllowed) {
                        localNetworkRequest.launch(LOCAL_EMOTION_PERMISSION)
                    }
                }) { Text("同意") }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("取消") } }
        )
    }
}
