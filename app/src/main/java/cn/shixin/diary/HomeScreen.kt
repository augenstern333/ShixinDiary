package cn.shixin.diary

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val shortDate: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)
private val weekdayDate = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)

@Composable
fun HomeScreen(
    vm: DiaryViewModel,
    entries: List<Entry>,
    drafts: List<Draft>,
    onSaved: () -> Unit
) {
    val outcomes by vm.emotionOverview.collectAsState()
    Column(
        Modifier.fillMaxSize().background(Cream).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2.65f)) {
            Image(
                painter = painterResource(R.drawable.home_dreamy_kittens),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().height(26.dp)
                    .background(Brush.verticalGradient(listOf(Color(0xFFFFE5D2), Color.Transparent)))
            )
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(30.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Cream)))
            )
            Text(
                LocalDate.now().format(weekdayDate),
                Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 12.dp),
                color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium
            )
            IconButton(onClick = { vm.open(Screen.CONSENT) }, modifier = Modifier.align(Alignment.TopEnd).padding(end = 8.dp)) {
                Icon(Icons.Default.Settings, contentDescription = "设置", tint = Ink)
            }
        }
        Box(Modifier.padding(horizontal = 16.dp)) {
            Surface(Modifier.fillMaxWidth().padding(start = 5.dp, end = 4.dp).offset(y = 5.dp).matchParentSize(),
                color = Apricot, shape = PaperShape) {}
            PaperCard(innerPadding = PaddingValues(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(DiaryGlyph.DRAFT, tint = Accent)
                    Spacer(Modifier.width(8.dp))
                    Text("记下这一刻", style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = vm.quick, onValueChange = vm::changeQuick, enabled = !vm.busy,
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
                    placeholder = { Caption("记点什么…") },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Line, unfocusedContainerColor = Color(0xFFFFF5EB))
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    // 首页快捷保存交给 ViewModel，先写入本地日记，再安排可能的情绪分析。
                    PrimaryButton("保存日记", onClick = { vm.saveQuick(onSaved) }, enabled = vm.quick.isNotBlank() && !vm.busy)
                }
            }
        }
        val draftCount = drafts.size + if (vm.quick.isBlank()) 0 else 1
        PaperCard(Modifier.padding(horizontal = 16.dp).clip(PaperShape).clickable(role = Role.Button) { vm.open(Screen.DRAFTS) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(13.dp), color = PeachSoft) {
                    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { Glyph(DiaryGlyph.DRAFT, tint = Accent) }
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text("我的草稿", style = MaterialTheme.typography.titleMedium)
                    Caption(if (draftCount == 0) "暂无草稿" else "$draftCount 篇")
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Muted)
            }
        }

        PaperCard(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Glyph(DiaryGlyph.BOOK, tint = Accent)
                Text("最近的日记", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { vm.diary() }) { Text("查看全部") }
            }
            if (entries.isEmpty()) {
                Caption("第一篇日记会出现在这里。", Modifier.padding(vertical = 8.dp))
            } else {
                entries.take(2).forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(color = Line)
                    DiaryAnalysisRow(vm, entry, outcomes)
                }
            }
        }


    }
}

@Composable
fun HomeActions(vm: DiaryViewModel) {
    Row(Modifier.fillMaxWidth().background(Cream).padding(horizontal = 16.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {

            Box(
                Modifier.padding(start = 25.dp).size(100.dp, 66.dp)
                    .semantics { contentDescription = "小猫问候" }
                    .clickable(role = Role.Button) { vm.toggleCatGreeting() }
            ) { CatPortrait(Modifier.fillMaxSize()) }
        }
        NewDiaryButton(
            onClick = { vm.edit(fromQuick = true) },
            modifier = Modifier.padding(end = 4.dp, bottom = 10.dp)
        )
    }
}

@Composable
internal fun HomeCatOverlay(vm: DiaryViewModel, modifier: Modifier = Modifier) {
    if (vm.catGreeting) {
        Surface(
            onClick = { vm.chatFromCatGreeting(vm.catGreetingText) },
            modifier = modifier.widthIn(max = 300.dp),
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 5.dp),
            color = Paper,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            shadowElevation = 4.dp
        ) {
            Text(vm.catGreetingText, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                color = Accent, fontWeight = FontWeight.Medium)
        }
    } else if (vm.carePrompt != null) {
        Box(modifier.widthIn(max = 300.dp)) { PartnerCareCard(vm) }
    }
}

@Composable
internal fun PartnerCareCard(vm: DiaryViewModel) {
    val prompt = vm.carePrompt ?: return
    PaperCard {
        Text(prompt.text)
        Row {
            androidx.compose.material3.TextButton(onClick = { vm.chatFromCatGreeting(prompt.text, fromCare = true) }) {
                Text("聊聊")
            }
            androidx.compose.material3.TextButton(onClick = vm::dismissCarePrompt) {
                Text("暂时不用")
            }
        }
    }
}

@Composable
internal fun DiaryAnalysisRow(
    vm: DiaryViewModel,
    entry: Entry,
    outcomes: Map<String, EmotionOverview>,
    thumbnail: Boolean = false
) {
    val task = entry.currentEmotion(outcomes)
    val canRetry = !entry.isSample && task?.taskState == "FAILED" && task.error != "BODY_TOO_LARGE"
    EntryRow(
        entry, { vm.detail(entry) }, thumbnail = thumbnail,
        analysisLabel = entry.analysisBadge(outcomes),
        onRetry = if (canRetry) ({ vm.analyze(entry) }) else null,
        retryEnabled = !vm.busy
    )
}

@Composable
fun EntryRow(
    entry: Entry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: Boolean = false,
    analysisLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    retryEnabled: Boolean = true
) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (thumbnail && (entry.images.isNotEmpty() || entry.isSample)) {
            val shape = RoundedCornerShape(12.dp)
            val imageModifier = Modifier.padding(end = 10.dp).size(49.dp).clip(shape)
            if (entry.isSample) SampleLandscape(if (entry.mood == Mood.HAPPY || entry.mood == Mood.TIRED) 1 else 0, imageModifier)
            else EntryImage(entry.images.first(), imageModifier)
        } else {
            Text(entry.date.format(shortDate), Modifier.width(55.dp), color = Muted, fontSize = 12.sp, maxLines = 1)
        }
        Column(Modifier.weight(1f).padding(end = 5.dp)) {
            Text(entry.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (entry.isSample || entry.body.trim() != entry.displayTitle.trim()) {
                val preview = if (entry.isSample) "示例日记 · ${entry.body}" else entry.body
                Text(preview, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onRetry != null) {
            TextButton(onClick = onRetry, enabled = retryEnabled) { Text("重试分析") }
        } else if (analysisLabel != null) {
            AnalysisBadge(analysisLabel)
        } else {
            entry.mood?.let { MoodBadge(it) }
        }
        Spacer(Modifier.width(2.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Muted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun HomeDecoration(modifier: Modifier) {
    Canvas(modifier) {
        val shelf = size.height * 0.79f
        drawRoundRect(Color(0xFFF0AE7B), Offset(0f, shelf), androidx.compose.ui.geometry.Size(size.width, 7.dp.toPx()),
            androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
        val bookColors = listOf(Color(0xFFE5A178), Color(0xFFFFCB99), Color(0xFFE8B28A))
        bookColors.forEachIndexed { index, color ->
            val x = size.width * (0.20f + index * 0.09f)
            val h = size.height * (0.39f - index * 0.045f)
            drawRoundRect(color, Offset(x, shelf - h), androidx.compose.ui.geometry.Size(size.width * .075f, h),
                androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
        }
        val stem = Offset(size.width * .73f, size.height * .60f)
        drawRoundRect(Color(0xFFD28A63), Offset(stem.x - 11.dp.toPx(), stem.y), androidx.compose.ui.geometry.Size(23.dp.toPx(), shelf - stem.y),
            androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
        drawLine(Color(0xFF788D4E), stem, Offset(stem.x, size.height * .13f), 2.dp.toPx(), StrokeCap.Round)
        listOf(0.12f, 0.24f, 0.37f, 0.43f).forEachIndexed { index, height ->
            val x = stem.x + (if (index % 2 == 0) -19 else 1).dp.toPx()
            drawOval(Color(0xFF8D9D58), Offset(x, size.height * height), androidx.compose.ui.geometry.Size(18.dp.toPx(), 9.dp.toPx()))
        }
    }
}
