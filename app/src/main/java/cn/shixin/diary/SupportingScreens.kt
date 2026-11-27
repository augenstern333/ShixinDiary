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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
                    Caption("管理情绪分析与伙伴聊天授权")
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
        Caption("拾心 M0 · 日记和设置仅保留在本次运行中。")
    }
}

@Composable
fun ConsentScreen(vm: DiaryViewModel) {
    var confirming by remember { mutableStateOf<OnlineFeature?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("你可以随时关闭情绪分析授权。")
        OnlineFeature.entries.forEach { feature ->
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(feature.title, style = MaterialTheme.typography.titleMedium)
                        Caption(when {
                            feature == OnlineFeature.CHAT -> "伙伴聊天目前使用本地演示回复。"
                            !vm.emotionServiceAvailable -> "当前版本未配置情绪分类服务。"
                            else -> feature.description
                        })
                    }
                    Switch(checked = feature in vm.onlineFeatures,
                        modifier = Modifier.semantics { contentDescription = feature.title },
                        enabled = feature != OnlineFeature.FINE || vm.emotionServiceAvailable,
                        onCheckedChange = { enabled ->
                            if (enabled) confirming = feature else vm.toggle(feature, false)
                        })
                }
            }
        }
    }
    confirming?.let { feature ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("启用${feature.title}？") },
            text = { Text(if (feature == OnlineFeature.FINE) feature.description else "伙伴聊天目前使用本地演示回复。") },
            confirmButton = { TextButton(onClick = { vm.toggle(feature, true); confirming = null }) { Text("同意") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("取消") } }
        )
    }
}
