package cn.shixin.diary

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.res.painterResource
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val recentCatArt = listOf(
    R.drawable.partner_cat_smile,
    R.drawable.partner_cat_delighted,
    R.drawable.partner_cat_thinking,
    R.drawable.partner_cat_sleepy,
    R.drawable.partner_cat_comforting
)

@Composable
fun PartnerScreen(vm: DiaryViewModel) {
    val chat by vm.chat.collectAsState()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StoryHeading("伙伴", Modifier.weight(1f))
            HeaderAction("设置", { Icon(Icons.Default.Settings, null, tint = Ink, modifier = Modifier.size(21.dp)) }) {
                vm.open(Screen.CONSENT)
            }
        }

        PartnerHero { vm.openChat() }
        PaperCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("最近的对话", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (chat.isNotEmpty()) TextButton(onClick = { vm.openChat() }) { Text("查看全部") }
            }
            if (chat.isEmpty()) {
                Caption("暂无对话", Modifier.padding(vertical = 10.dp))
            }
            chat.asReversed().take(recentCatArt.size).forEachIndexed { index, turn ->
                if (index > 0) HorizontalDivider(color = Line)
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { vm.openChat(turn.requestId) }
                        .padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painterResource(recentCatArt[Math.floorMod(turn.sequence, recentCatArt.size.toLong()).toInt()]),
                        contentDescription = null,
                        modifier = Modifier.size(42.dp).background(PeachSoft, RoundedCornerShape(12.dp)).padding(2.dp)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(turn.message, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(turn.reply ?: if (turn.state == "FAILED") "消息待重试" else "等待回复",
                            style = MaterialTheme.typography.bodySmall, color = Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(turn.createdOn.format(shortDate), style = MaterialTheme.typography.labelSmall, color = Muted)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Accent, modifier = Modifier.size(16.dp))
                }
            }
        }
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
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PartnerCatArt(Modifier.weight(.45f).aspectRatio(1f))
        val bubbleShape = RoundedCornerShape(21.dp)
        val glassPink = Color(0xFFFFD0E2).copy(alpha = .72f)
        val glassEdge = Color.White.copy(alpha = .85f)
        val sweep = rememberInfiniteTransition(label = "chat bubble glass").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(4300, easing = LinearEasing)),
            label = "moving highlight"
        )
        Box(
            Modifier.weight(.55f).clickable(role = Role.Button, onClickLabel = "进入小猫聊天", onClick = onTalk)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = 9.dp),
                color = glassPink, shape = bubbleShape,
                border = androidx.compose.foundation.BorderStroke(1.dp, glassEdge)
            ) {
                Box(
                    Modifier.heightIn(min = 48.dp).drawBehind {
                        drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = .55f), Color.Transparent)))
                        val x = size.width * (sweep.value * 1.6f - .3f)
                        drawRect(Brush.linearGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = .48f), Color.Transparent),
                            start = Offset(x - size.width * .18f, 0f),
                            end = Offset(x + size.width * .18f, size.height)
                        ))
                    }.padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center) {
                    Text("和我聊天吧", style = MaterialTheme.typography.titleMedium, color = Ink)
                }
            }
            Canvas(Modifier.align(Alignment.CenterStart).size(11.dp, 15.dp)) {
                val tail = Path().apply {
                    moveTo(size.width, 0f)
                    quadraticTo(size.width * .65f, size.height * .45f, 0f, size.height * .65f)
                    quadraticTo(size.width * .49f, size.height, size.width, size.height)
                }
                drawPath(tail, glassPink)
                drawPath(tail, glassEdge, style = Stroke(1.dp.toPx()))
            }
        }
    }
}

@Composable
internal fun PartnerCatArt(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.partner_cat_watercolor), contentDescription = null, modifier = modifier)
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
        modifier.fillMaxWidth(), shape = RoundedCornerShape(23.dp), color = Paper,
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
                maxLines = 3,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFFFFEFDF), unfocusedContainerColor = Color(0xFFFFEFDF),
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.width(6.dp))
            FilledIconButton(
                onClick = { if (vm.chatSending) vm.stopChat() else submit() }, enabled = canSend || vm.chatSending,
                modifier = Modifier.size(44.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Peach, contentColor = Ink,
                    disabledContainerColor = PeachSoft, disabledContentColor = Muted)
            ) {
                if (vm.chatSending) Box(Modifier.size(13.dp).background(Ink, RoundedCornerShape(2.dp))
                    .semantics { contentDescription = "停止生成" })
                else Icon(Icons.AutoMirrored.Filled.Send, "发送", modifier = Modifier.size(20.dp))
            }
        }
    }
}
