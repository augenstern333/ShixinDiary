package cn.shixin.diary

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

private enum class PartnerTopic(val label: String, val note: String, val prompt: String?) {
    TALK("和我聊天", "说说今天", null),
    MOOD("心情陪伴", "聊聊感受", "我想聊聊今天的心情。"),
    PLAN("计划提醒", "整理安排", "我想整理一下接下来的计划。"),
    TIP("小小建议", "理清想法", "我有一件事想听听你的建议。")
}

private data class ConversationPreview(val title: String, val summary: String, val date: LocalDate, val sample: Boolean)

private fun sampleConversations(today: LocalDate) = listOf(
    ConversationPreview("关于学习的烦恼", "嗯，我明白了。你想从哪件最让你困扰的事聊起？", today.minusDays(1), true),
    ConversationPreview("今天的心情", "听起来是个不错的日子。有什么值得记住的瞬间吗？", today.minusDays(2), true),
    ConversationPreview("计划的小调整", "可以先选一件最容易开始的小事。你想从哪里开始？", today.minusDays(4), true)
)

@Composable
fun PartnerScreen(vm: DiaryViewModel) {
    var menu by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ConversationPreview?>(null) }
    val chat by vm.chat.collectAsState()
    val today = LocalDate.now()
    val conversations = if (chat.isEmpty()) sampleConversations(today) else chat.asReversed().map {
        ConversationPreview(it.message, it.reply ?: "消息待重试", it.createdOn, false)
    }
    val openConversation: (ConversationPreview) -> Unit = {
        all = false
        if (it.sample) preview = it else vm.openChat()
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StoryHeading("我的伙伴", Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    HeaderAction("对话历史", { Glyph(DiaryGlyph.DRAFT, tint = Ink) }) { all = true }
                    HeaderAction("设置", { Icon(Icons.Default.Settings, null, tint = Ink, modifier = Modifier.size(21.dp)) }) {
                        vm.open(Screen.SETTINGS)
                    }
                    Box {
                        HeaderAction("更多伙伴选项", { Icon(Icons.Default.MoreVert, null, tint = Ink, modifier = Modifier.size(21.dp)) }) {
                            menu = true
                        }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("查看全部对话") }, onClick = { menu = false; all = true })
                            DropdownMenuItem(text = { Text("AI 与隐私") }, onClick = { menu = false; vm.open(Screen.CONSENT) })
                        }
                    }
                }
            }

            PartnerHero(onTalk = { vm.openChat() })

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PartnerTopic.entries.forEach { topic ->
                    PartnerTopicCard(topic, Modifier.weight(1f)) { vm.openChat(topic.prompt) }
                }
            }

            PaperCard(innerPadding = PaddingValues(12.dp, 9.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("最近的对话", Modifier.weight(1f)) {
                        Icon(Icons.Default.Face, null, tint = Accent, modifier = Modifier.size(21.dp))
                    }
                    TextButton(onClick = { all = true }) { Text("查看全部", fontSize = 12.sp) }
                }
                if (chat.isEmpty()) Caption("示例对话", Modifier.padding(start = 3.dp, bottom = 3.dp))
                conversations.take(3).forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = Line)
                    ConversationRow(row) { openConversation(row) }
                }
            }

        }
        PartnerComposer(vm, Modifier.padding(bottom = 9.dp), onSend = {
            vm.openChat()
            vm.sendChat()
        })
    }

    if (all) {
        AlertDialog(
            onDismissRequest = { all = false },
            title = { Text(if (chat.isEmpty()) "示例对话" else "对话记录") },
            text = {
                Column(Modifier.heightIn(max = 365.dp).verticalScroll(rememberScrollState())) {
                    conversations.forEach { record -> ConversationRow(record) { openConversation(record) } }
                }
            },
            confirmButton = { TextButton(onClick = { all = false }) { Text("关闭") } }
        )
    }
    preview?.let { sample ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(sample.title) },
            text = { Text("示例对话\n\n${sample.summary}") },
            confirmButton = { TextButton(onClick = { preview = null; vm.openChat() }) { Text("开始聊天") } },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("关闭") } }
        )
    }
}

@Composable
private fun HeaderAction(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(38.dp).clip(CircleShape).background(Paper.copy(alpha = .82f))) {
        Box(Modifier.fillMaxSize().semantics { contentDescription = label }, contentAlignment = Alignment.Center) { icon() }
    }
}

@Composable
private fun PartnerHero(onTalk: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(23.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFFFFEBDA), Color(0xFFFFDDC2))))
            .padding(start = 8.dp, end = 10.dp, top = 12.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CatScene(Modifier.weight(.47f).height(153.dp))
        Surface(
            modifier = Modifier.weight(.53f).clip(RoundedCornerShape(21.dp, 21.dp, 21.dp, 5.dp))
                .clickable(role = Role.Button, onClick = onTalk),
            color = Paper, shape = RoundedCornerShape(21.dp, 21.dp, 21.dp, 5.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("今天也辛苦啦～", style = MaterialTheme.typography.titleMedium, color = Ink)
                Spacer(Modifier.height(5.dp))
                Caption("想聊聊今天的心情吗？")
                Text("去聊天 ›", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 7.dp))
            }
        }
    }
}

@Composable
private fun CatScene(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            scale(size.width / 160f, size.height / 145f, pivot = Offset.Zero) {
                val cream = Color(0xFFFFF0D6)
                val line = Color(0xFF925B3D)
                val outline = Stroke(1.7f, cap = StrokeCap.Round)
                drawRoundRect(Color(0xFFFFD1AA), Offset(112f, 101f), Size(31f, 9f), CornerRadius(2f))
                drawRoundRect(Color(0xFFF4BD98), Offset(115f, 110f), Size(31f, 10f), CornerRadius(2f))
                drawRoundRect(Color(0xFFFFE6BC), Offset(109f, 120f), Size(35f, 9f), CornerRadius(2f))
                drawOval(Color(0xFFF4AB86), Offset(9f, 113f), Size(114f, 23f))
                drawOval(Color(0xFFFFD7B7), Offset(12f, 112f), Size(108f, 19f))
                drawLine(Paper, Offset(24f, 120f), Offset(109f, 120f), 1.3f)
                drawLine(Paper, Offset(46f, 114f), Offset(42f, 130f), 1f)
                drawLine(Paper, Offset(76f, 113f), Offset(72f, 130f), 1f)
                val tail = Path().apply {
                    moveTo(57f, 111f); cubicTo(22f, 120f, 15f, 104f, 21f, 87f)
                    cubicTo(27f, 71f, 48f, 78f, 39f, 89f); cubicTo(35f, 96f, 34f, 105f, 57f, 105f)
                    close()
                }
                drawPath(tail, Color(0xFFFAC29A)); drawPath(tail,line,style=outline)
                val body = Path().apply {
                    moveTo(57f, 52f); cubicTo(39f, 76f, 36f, 113f, 55f, 118f)
                    cubicTo(65f, 120f, 108f, 122f, 112f, 114f)
                    cubicTo(123f, 101f, 108f, 64f, 95f, 52f); close()
                }
                drawPath(body, cream); drawPath(body,line,style=outline)
                drawOval(Color(0xFFF9CAAA), Offset(81f, 82f), Size(22f, 17f))
                for (left in listOf(56f, 80f)) {
                    drawOval(cream, Offset(left, 107f), Size(17f, 12f))
                    drawOval(line, Offset(left, 107f), Size(17f, 12f), style = outline)
                }
                val bow = Path().apply {
                    moveTo(75f, 70f); quadraticTo(58f, 59f, 59f, 74f)
                    quadraticTo(57f, 87f, 75f, 77f); quadraticTo(90f, 88f, 89f, 74f)
                    quadraticTo(89f, 58f, 75f, 70f); close()
                }
                drawPath(bow, Color(0xFFF0A77D)); drawPath(bow,line,style=outline)
                drawCircle(Color(0xFFF6BD57), 5f, Offset(75f,76f))
                drawCircle(line, 5f, Offset(75f,76f), style = outline)
                drawLine(Color(0xFFE49F56), Offset(123f, 17f), Offset(128f, 9f), 3f, StrokeCap.Round)
                drawLine(Color(0xFFE49F56), Offset(130f, 24f), Offset(142f, 20f), 3f, StrokeCap.Round)
            }
        }
        CatPortrait(
            modifier = Modifier.offset(x = maxWidth * .18f, y = maxHeight * .035f)
                .size(maxWidth * .59f, maxHeight * .45f),
            showPaws = false
        )
    }
}

@Composable
private fun PartnerTopicCard(topic: PartnerTopic, modifier: Modifier, onClick: () -> Unit) {
    val pastel = when (topic) {
        PartnerTopic.TALK -> Color(0xFFFFDBCA)
        PartnerTopic.MOOD -> Color(0xFFE6EDD3)
        PartnerTopic.PLAN -> Color(0xFFFFE6BC)
        PartnerTopic.TIP -> Color(0xFFEBE2F4)
    }
    val tint = when (topic) {
        PartnerTopic.TALK -> Accent
        PartnerTopic.MOOD -> Color(0xFF687E43)
        PartnerTopic.PLAN -> Color(0xFFA86C1C)
        PartnerTopic.TIP -> Color(0xFF86668B)
    }
    val shape = RoundedCornerShape(17.dp)
    Surface(modifier.clip(shape).clickable(role = Role.Button, onClick = onClick),
        color = Paper, shape = shape, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(horizontal = 2.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(color = pastel, shape = CircleShape) {
                Box(Modifier.size(42.dp, 31.dp), contentAlignment = Alignment.Center) {
                    when (topic) {
                        PartnerTopic.TALK -> Icon(Icons.Default.Face, null, tint = tint, modifier = Modifier.size(18.dp))
                        PartnerTopic.MOOD -> Icon(Icons.Default.FavoriteBorder, null, tint = tint, modifier = Modifier.size(18.dp))
                        PartnerTopic.PLAN -> Icon(Icons.Default.DateRange, null, tint = tint, modifier = Modifier.size(18.dp))
                        PartnerTopic.TIP -> Text("✧", color = tint, fontSize = 21.sp)
                    }
                }
            }
            Text(topic.label, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 5.dp), maxLines = 1)
            Text(topic.note, color = Muted, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun ConversationRow(row: ConversationPreview, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(PeachSoft),
            contentAlignment = Alignment.Center) {
            CatPortrait(Modifier.size(37.dp, 25.dp))
        }
        Column(Modifier.weight(1f).padding(start = 9.dp, end = 5.dp)) {
            Text(row.title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(row.summary, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(row.date.format(shortDate), color = Muted, fontSize = 11.sp)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted, modifier = Modifier.size(15.dp))
    }
}

@Composable
fun PartnerComposer(vm: DiaryViewModel, modifier: Modifier = Modifier, onSend: () -> Unit) {
    var edited by remember { mutableStateOf(TextFieldValue()) }
    val value = edited.takeIf { it.text == vm.chatText }
        ?: TextFieldValue(vm.chatText, selection = TextRange(vm.chatText.length))
    fun change(next: TextFieldValue) {
        edited = next
        vm.chatText = next.text
    }
    val canSend = vm.chatText.isNotBlank() && !vm.chatSending
    val submit = { if (canSend) onSend() }
    Surface(
        modifier.fillMaxWidth(), shape = CircleShape, color = Paper,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line), shadowElevation = 1.dp
    ) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = value,
                onValueChange = ::change,
                modifier = Modifier.weight(1f).onPreviewKeyEvent { event ->
                    if (event.key != Key.Enter && event.key != Key.NumPadEnter) {
                        false
                    } else {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            if (event.isShiftPressed) {
                                val start = value.selection.min
                                val text = value.text.replaceRange(start, value.selection.max, "\n")
                                change(TextFieldValue(text, selection = TextRange(start + 1)))
                            } else submit()
                        }
                        true
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                placeholder = { Text("和我聊聊吧…", color = Muted) },
                leadingIcon = { Icon(Icons.Default.Edit, null, tint = Accent, modifier = Modifier.size(20.dp)) },
                trailingIcon = { PawMark(Modifier.size(20.dp), PeachSoft) },
                maxLines = 3,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFFFFEFDF), unfocusedContainerColor = Color(0xFFFFEFDF),
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.width(6.dp))
            FilledIconButton(
                onClick = submit, enabled = canSend,
                modifier = Modifier.size(44.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Peach, contentColor = Ink,
                    disabledContainerColor = PeachSoft, disabledContentColor = Muted)
            ) { Icon(Icons.AutoMirrored.Filled.Send, "发送", modifier = Modifier.size(20.dp)) }
        }
    }
}
