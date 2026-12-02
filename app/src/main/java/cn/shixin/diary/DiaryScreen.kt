package cn.shixin.diary

import android.graphics.ImageDecoder
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

private val longDate = DateTimeFormatter.ofPattern("yyyy年M月d日  EEEE", Locale.CHINA)
private val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")

@Composable
fun DiaryScreen(vm: DiaryViewModel, entries: List<Entry>, bottomPadding: Dp) {
    val outcomes by vm.emotionOverview.collectAsState()
    val first = entries.firstOrNull()
    val day = vm.selectedDiaryDay ?: first?.date ?: LocalDate.now()
    val feature = entries.firstOrNull { it.id == vm.selectedDiaryId && it.date == day }
        ?: entries.firstOrNull { it.date == day }
    val visibleWeek = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("我的日记", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            IconButton(onClick = { vm.selectDiary(LocalDate.now()) }) {
                Icon(Icons.Default.DateRange, contentDescription = "回到今天", tint = Accent)
            }
            IconButton(onClick = { vm.open(Screen.SEARCH) }) {
                Icon(Icons.Default.Search, contentDescription = "搜索日记", tint = Accent)
            }
        }
        PaperCard(innerPadding = PaddingValues(4.dp, 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                WeekArrow(previous = true) { vm.selectDiary(day.minusWeeks(1)) }
                weekdays.forEachIndexed { index, name ->
                    val date = visibleWeek.plusDays(index.toLong())
                    val active = day == date
                    Column(
                        Modifier.weight(1f).heightIn(min = 57.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (active) PeachSoft else Color.Transparent)
                            .clickable(role = Role.Button) { vm.selectDiary(date) }
                            .padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(name, color = Muted, fontSize = 11.sp)
                        Text(date.dayOfMonth.toString(), color = Ink, fontSize = 15.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                        if (entries.any { it.date == date }) {
                            Spacer(Modifier.height(2.dp))
                            Box(Modifier.size(4.dp).background(Accent, CircleShape))
                        }
                    }
                }
                WeekArrow(previous = false) { vm.selectDiary(day.plusWeeks(1)) }
            }
        }

        if (feature == null) {
            EmptyPaper("这天还没有日记", "选择其他日期，或写下一篇新日记。", "写日记") { vm.edit() }
        } else {
            DiaryDetailCard(vm, feature, onEdit = { vm.edit(entry = feature) },
                onDelete = { vm.deleteEntry(feature.id) })
        }

        if (entries.isNotEmpty()) {
            Text("最近记录", Modifier.padding(start = 5.dp), style = MaterialTheme.typography.titleLarge)
            PaperCard(innerPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(color = Line)
                    EntryRow(entry, { vm.detail(entry) }, thumbnail = true, analysisLabel = entry.analysisBadge(outcomes))
                }
            }
        }
    }
}

@Composable
private fun WeekArrow(previous: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.width(34.dp)) {
        Icon(if (previous) Icons.AutoMirrored.Filled.KeyboardArrowLeft else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = if (previous) "上一周" else "下一周", tint = Accent)
    }
}

@Composable
fun DiaryDetailCard(vm: DiaryViewModel, entry: Entry, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by remember(entry.id) { mutableStateOf(false) }
    var confirmingDelete by remember(entry.id) { mutableStateOf(false) }
    Box {
        Surface(Modifier.matchParentSize().padding(start = 5.dp, end = 5.dp).offset(y = 5.dp),
            shape = PaperShape, color = Apricot) {}
        PaperCard(innerPadding = PaddingValues(17.dp)) {
            Box(Modifier.fillMaxWidth()) {
                val date = entry.date.format(longDate)
                Caption(if (entry.isSample) "$date · 示例日记" else date, Modifier.padding(top = 5.dp, end = 64.dp))
                CatPortrait(Modifier.align(Alignment.TopEnd).size(57.dp, 36.dp))
            }
            Text(entry.displayTitle, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(9.dp))
            Text(entry.body, style = MaterialTheme.typography.bodyLarge)
            if (entry.isSample) {
                Spacer(Modifier.height(13.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    val tile = Modifier.weight(1f).height(83.dp).clip(RoundedCornerShape(12.dp))
                    SampleLandscape(0, tile)
                    SampleLandscape(1, tile)
                }
            } else if (entry.images.isNotEmpty()) {
                Spacer(Modifier.height(13.dp))
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    entry.images.chunked(2).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            row.forEach { uri ->
                                val tile = Modifier.weight(1f).height(83.dp).clip(RoundedCornerShape(12.dp))
                                EntryImage(uri, tile)
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (entry.isSample) {
                entry.demoAnalysisTitle()?.let { title ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("示例情绪", style = MaterialTheme.typography.labelMedium, color = Muted)
                        AnalysisBadge(title)
                    }
                }
            } else {
                entry.mood?.let { mood ->
                    Row(
                        modifier = Modifier.padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("记录时的心情", style = MaterialTheme.typography.labelMedium, color = Muted)
                        MoodBadge(mood)
                    }
                }
                Surface(color = Cream, shape = RoundedCornerShape(12.dp)) {
                    EmotionDetail(vm, entry, Modifier.padding(horizontal = 8.dp))
                }
            }
            if (entry.tags.isNotEmpty()) {
                Caption(entry.tags.joinToString("   ") { "#$it" }, Modifier.padding(top = 8.dp))
            }
            if (!entry.isSample) {
                Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onEdit, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("编辑")
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "日记操作") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("删除日记") }, onClick = { menu = false; confirmingDelete = true })
                        }
                    }
                }
            }
        }
    }
    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("删除这篇日记？") },
            text = { Text("删除后，它将从日记列表中移除。") },
            confirmButton = { TextButton(onClick = { confirmingDelete = false; onDelete() }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text("取消") } }
        )
    }
}

@Composable
fun SearchScreen(vm: DiaryViewModel) {
    val outcomes by vm.emotionOverview.collectAsState()
    val query = vm.searchQuery
    val matches by remember(query) { vm.search(query) }.collectAsState(initial = null)
    val results = matches.orEmpty()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(query, { vm.searchQuery = it }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            singleLine = true, label = { Text("标题或正文关键词") }, leadingIcon = { Icon(Icons.Default.Search, null) })
        if (matches == null) {
            Caption("正在查找…")
        } else if (results.isEmpty()) {
            EmptyPaper("没有匹配的日记", "试试其他关键词。")
        } else {
            Caption(if (query.isBlank()) "全部日记" else "${results.size} 篇匹配的日记")
            PaperCard {
                results.forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(color = Line)
                    EntryRow(entry, { vm.detail(entry) }, thumbnail = true, analysisLabel = entry.analysisBadge(outcomes))
                }
            }
        }
    }
}

@Composable
fun EntryImage(uri: String, modifier: Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, uri, context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                require(DiaryImages.storedImageName.matches(uri))
                val file = java.io.File(java.io.File(context.filesDir, IMAGE_DIRECTORY), uri)
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 900) {
                        val ratio = 900f / longest
                        decoder.setTargetSize((info.size.width * ratio).roundToInt().coerceAtLeast(1),
                            (info.size.height * ratio).roundToInt().coerceAtLeast(1))
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }.getOrNull()
        }
    }
    if (bitmap == null) {
        Box(modifier.background(PeachSoft), contentAlignment = Alignment.Center) { Glyph(DiaryGlyph.PHOTO, tint = Muted) }
    } else {
        Image(bitmap!!, contentDescription = "日记图片", modifier = modifier, contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun ReviewLandscape(index: Int, modifier: Modifier) {
    Canvas(modifier) {
        val colors = if (index % 2 == 0) listOf(Color(0xFFE7CBA4), Color(0xFFF6DAB4), Color(0xFFAE865D))
            else listOf(Color(0xFFC9B4CC), Color(0xFFF2A993), Color(0xFFF9D397))
        drawRect(Brush.verticalGradient(colors))
        if (index % 2 == 0) {
            val x = size.width * .43f
            drawRect(Color(0xFFFBEAD1).copy(alpha = .64f), topLeft = Offset(size.width * .2f, 0f),
                size = androidx.compose.ui.geometry.Size(size.width * .54f, size.height * .72f))
            drawLine(Color(0xFFAF9770), Offset(x, 0f), Offset(x, size.height * .72f), 1.8.dp.toPx())
            drawLine(Color(0xFFAF9770), Offset(size.width * .2f, size.height * .43f),
                Offset(size.width * .74f, size.height * .43f), 1.3.dp.toPx())
        } else {
            drawCircle(Color(0xFFFFE4B4), size.height * .14f, Offset(size.width * .73f, size.height * .42f))
            drawPath(Path().apply {
                moveTo(0f, size.height * .82f); quadraticTo(size.width * .20f, size.height * .62f, size.width * .42f, size.height * .82f)
                quadraticTo(size.width * .67f, size.height * .96f, size.width, size.height * .69f)
                lineTo(size.width, size.height); lineTo(0f, size.height); close()
            }, Color(0xFF756D65))
        }
    }
}

@Composable
internal fun SampleLandscape(index: Int, modifier: Modifier) {
    val label = if (index == 0) "示例图片：暖色窗景" else "示例图片：晚霞"
    Canvas(modifier.semantics { contentDescription = label }) {
        val colors = if (index % 2 == 0) listOf(Color(0xFFE7CBA4), Color(0xFFF6DAB4), Color(0xFFAE865D))
            else listOf(Color(0xFFC9B4CC), Color(0xFFF2A993), Color(0xFFF9D397))
        drawRect(Brush.verticalGradient(colors))
        if (index % 2 == 0) {
            val x = size.width * .43f
            drawRect(Color(0xFFFBEAD1).copy(alpha = .64f), topLeft = Offset(size.width * .2f, 0f),
                size = androidx.compose.ui.geometry.Size(size.width * .54f, size.height * .72f))
            drawLine(Color(0xFFAF9770), Offset(x, 0f), Offset(x, size.height * .72f), 1.8.dp.toPx())
            drawLine(Color(0xFFAF9770), Offset(size.width * .2f, size.height * .43f),
                Offset(size.width * .74f, size.height * .43f), 1.3.dp.toPx())
        } else {
            drawCircle(Color(0xFFFFE4B4), size.height * .14f, Offset(size.width * .73f, size.height * .42f))
            drawPath(Path().apply {
                moveTo(0f, size.height * .82f); quadraticTo(size.width * .20f, size.height * .62f, size.width * .42f, size.height * .82f)
                quadraticTo(size.width * .67f, size.height * .96f, size.width, size.height * .69f)
                lineTo(size.width, size.height); lineTo(0f, size.height); close()
            }, Color(0xFF756D65))
        }
    }
}
