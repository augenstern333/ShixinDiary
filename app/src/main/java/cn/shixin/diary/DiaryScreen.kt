package cn.shixin.diary

import android.graphics.ImageDecoder
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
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

private val longDate = DateTimeFormatter.ofPattern("yyyy年M月d日 '·' EEEE", Locale.CHINA)
private val journalPaper = Color(0xFFFFF9F0)
private val journalEdge = Color(0xFFF1DCC7)
private val journalPeach = Color(0xFFE49D7D)
private val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")

@Composable
fun DiaryScreen(vm: DiaryViewModel, entries: List<Entry>, bottomPadding: Dp) {
    val outcomes by vm.emotionOverview.collectAsState()
    val first = entries.firstOrNull()
    val day = vm.selectedDiaryDay ?: first?.date ?: LocalDate.now()
    val feature = entries.firstOrNull { it.id == vm.selectedDiaryId && it.date == day }
        ?: entries.firstOrNull { it.date == day }
    val visibleWeek = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    var showMenu by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFFFFF2E3), journalPaper)))
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text("我的日记", style = MaterialTheme.typography.headlineLarge, fontFamily = FontFamily.Serif, color = Ink)
                PawMark(Modifier.padding(start = 4.dp).size(19.dp), journalPeach)
            }
            JournalAction(onClick = { vm.selectDiary(LocalDate.now()) }) {
                Icon(Icons.Default.DateRange, contentDescription = "回到今天", tint = Accent)
            }
            JournalAction(onClick = { vm.open(Screen.SEARCH) }) {
                Icon(Icons.Default.Search, contentDescription = "搜索日记", tint = Accent)
            }
            Box {
                JournalAction(onClick = { showMenu = true }) { Icon(Icons.Default.MoreVert, "更多日记操作", tint = Accent) }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(text = { Text("全部日记") }, onClick = {
                        showMenu = false
                        vm.searchQuery = ""
                        vm.open(Screen.SEARCH)
                    })
                    DropdownMenuItem(text = { Text("我的草稿") }, onClick = {
                        showMenu = false
                        vm.open(Screen.DRAFTS)
                    })
                }
            }
        }
        Surface(color = journalPaper, shape = RoundedCornerShape(22.dp), border = BorderStroke(1.dp, journalEdge)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                WeekArrow(previous = true) { vm.selectDiary(day.minusWeeks(1)) }
                weekdays.forEachIndexed { index, name ->
                    val date = visibleWeek.plusDays(index.toLong())
                    val active = day == date
                    Column(
                        Modifier.weight(1f).heightIn(min = 57.dp).clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { vm.selectDiary(date) }
                            .padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(name, color = Muted, fontSize = 11.sp)
                        Column(Modifier.width(30.dp).height(34.dp).background(
                            if (active) journalPeach else Color.Transparent, RoundedCornerShape(11.dp)
                        ), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text(date.dayOfMonth.toString(), color = if (active) Color.White else Ink, fontSize = 15.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                            Box(Modifier.size(4.dp).background(
                                if (entries.any { it.date == date }) {
                                    if (active) Color.White else journalPeach
                                } else Color.Transparent, CircleShape
                            ))
                        }
                    }
                }
                WeekArrow(previous = false) { vm.selectDiary(day.plusWeeks(1)) }
            }
        }

        if (feature == null) {
            EmptyPaper("这天还没有日记", "选择其他日期，或写下一篇新日记。", "写日记") { vm.edit() }
        } else {
            key(feature.id) {
                DiaryDetailCard(vm, feature, onEdit = { vm.edit(entry = feature) }, onDelete = { vm.deleteEntry(feature.id) })
            }
        }

        if (entries.any { it.id != feature?.id }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("最近记录", Modifier.weight(1f).padding(start = 5.dp), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { vm.searchQuery = ""; vm.open(Screen.SEARCH) }) { Text("全部") }
            }
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                entries.filter { it.id != feature?.id }.take(3).forEach { entry ->
                    Surface(color = journalPaper, shape = RoundedCornerShape(15.dp), border = BorderStroke(1.dp, journalEdge)) {
                        Box(Modifier.padding(horizontal = 10.dp)) {
                    DiaryAnalysisRow(vm, entry, outcomes, thumbnail = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JournalAction(onClick: () -> Unit, content: @Composable () -> Unit) {
    IconButton(onClick = onClick) {
        Surface(shape = CircleShape, color = journalPaper, border = BorderStroke(1.dp, journalEdge)) {
            Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { content() }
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
    Box(Modifier.padding(top = 7.dp, bottom = 9.dp)) {
        Surface(Modifier.matchParentSize().offset(y = 9.dp).padding(horizontal = 5.dp),
            shape = PaperShape, color = Color(0xFFF5DEC7), border = BorderStroke(1.dp, journalEdge)) {}
        Surface(Modifier.matchParentSize().offset(x = 3.dp, y = 5.dp),
            shape = PaperShape, color = Color(0xFFFFECD9), border = BorderStroke(1.dp, journalEdge)) {}
        Surface(Modifier.fillMaxWidth(), shape = PaperShape, color = journalPaper, border = BorderStroke(1.dp, journalEdge)) {
          Column(Modifier.padding(17.dp)) {
            Box(Modifier.fillMaxWidth()) {
                val date = entry.date.format(longDate)
                Caption(if (entry.isSample) "$date · 示例日记" else date, Modifier.padding(top = 5.dp, end = 64.dp))
                CatPortrait(Modifier.align(Alignment.TopEnd).size(57.dp, 36.dp))
            }
            Text(entry.displayTitle, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Serif, color = Ink)
            Spacer(Modifier.height(9.dp))
            Text(entry.body, style = MaterialTheme.typography.bodyLarge)
            if (entry.isSample) {
                Spacer(Modifier.height(13.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    val tile = Modifier.weight(1f).aspectRatio(1.8f).clip(RoundedCornerShape(12.dp))
                    SampleLandscape(0, tile)
                    SampleLandscape(1, tile)
                }
            } else if (entry.images.isNotEmpty()) {
                Spacer(Modifier.height(13.dp))
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    entry.images.chunked(2).forEach { photos ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            photos.forEach { uri ->
                                val frame = if (photos.size == 1) {
                                    Modifier.fillMaxWidth(.55f).aspectRatio(.70f)
                                } else {
                                    Modifier.weight(1f).aspectRatio(2f)
                                }
                                EntryImage(uri, frame, ContentScale.Fit)
                            }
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
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("♡  今天的情绪", style = MaterialTheme.typography.titleMedium, color = Ink)
                        EmotionDetail(vm, entry)
                    }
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
        Canvas(Modifier.align(Alignment.TopStart).offset(x = 12.dp, y = (-8).dp).size(19.dp, 29.dp)) {
            rotate(24f) {
                drawRoundRect(journalPeach, Offset(size.width * .15f, 0f),
                    androidx.compose.ui.geometry.Size(size.width * .7f, size.height),
                    androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()), style = Stroke(1.7.dp.toPx()))
                drawRoundRect(Color(0xFFB67B60), Offset(size.width * .31f, 3.dp.toPx()),
                    androidx.compose.ui.geometry.Size(size.width * .37f, size.height * .69f),
                    androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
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
                    DiaryAnalysisRow(vm, entry, outcomes, thumbnail = true)
                }
            }
        }
    }
}

internal val LocalDiaryStorageKey = staticCompositionLocalOf { "" }

@Composable
fun EntryImage(uri: String, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current
    val storageKey = LocalDiaryStorageKey.current
    val bitmap by produceState<ImageBitmap?>(null, uri, context, storageKey) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                require(DiaryImages.storedImageName.matches(uri))
                val file = java.io.File(diaryImageDirectory(context, storageKey), uri)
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
    val image = bitmap
    if (image == null) {
        val placeholder = if (contentScale == ContentScale.Fit) modifier else modifier.background(PeachSoft)
        Box(placeholder, contentAlignment = Alignment.Center) { Glyph(DiaryGlyph.PHOTO, tint = Muted) }
    } else {
        Image(
            image,
            contentDescription = "日记图片",
            modifier = modifier,
            contentScale = contentScale
        )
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
