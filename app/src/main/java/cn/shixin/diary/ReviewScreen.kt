package cn.shixin.diary

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

private val moodColors = mapOf(
    Mood.HAPPY to Color(0xFFF6C667), Mood.CALM to Color(0xFFBDCD92),
    Mood.TIRED to Color(0xFF9FB9DA), Mood.WARM to Color(0xFFF2A496),
    Mood.SAD to Color(0xFFA7A8CC), Mood.NERVOUS to Color(0xFFE6B98A)
)
private val trendValues = mapOf(
    Mood.HAPPY to .9f, Mood.WARM to .76f, Mood.CALM to .60f,
    Mood.TIRED to .38f, Mood.NERVOUS to .25f, Mood.SAD to .12f
)
private val peachLine = Color(0xFFD67554)
private val undecided = Color(0xFFD9C6B9)
private data class Slice(
    val title: String, val count: Int, val color: Color,
    val mood: Mood? = null, val symbol: String? = null
)

@Composable
fun ReviewScreen(vm: DiaryViewModel, entries: List<Entry>) {
    var month by rememberSaveable { mutableStateOf(false) }
    var showAnalysis by rememberSaveable { mutableStateOf(false) }
    var onlyPersonal by rememberSaveable { mutableStateOf(false) }
    var showMoods by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val from = if (month) today.withDayOfMonth(1) else today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val days = if (month) today.lengthOfMonth() else 7
    val to = from.plusDays(days.toLong())
    val period = if (month) "本月" else "本周"
    val review = selectReviewRecords(entries, vm.demoEntries, from, to, onlyPersonal)
    val records = review.entries
    val sampleCount = review.sampleCount

    val moodCounts = records.mapNotNull { it.mood }.groupingBy { it }.eachCount()
    val moodSlices = moodColors.mapNotNull { (mood, color) ->
        moodCounts[mood]?.let { Slice(mood.title, it, color, mood) }
    } + listOfNotNull((records.size - moodCounts.values.sum()).takeIf { it > 0 }?.let { Slice("未标记", it, undecided) })
    val outcomes by vm.emotionOverview.collectAsState()
    val emotionCounts = review.emotionBuckets(outcomes)
    val analyses = (EmotionLabel.entries.map { it.title } + listOf("无明显情绪", "无法判断", "未分析"))
        .mapNotNull { title ->
            emotionCounts[title]?.let { Slice(title, it, analysisColor(title), symbol = analysisSymbol(title)) }
        }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        StoryHeading("回顾")
        PeriodTabs(month) { month = it }
        Box {
            Surface(Modifier.matchParentSize().offset(y = 4.dp).padding(horizontal = 5.dp),
                shape = PaperShape, color = Apricot) {}
            PaperCard(innerPadding = PaddingValues(11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FeatureIcon(PeachSoft) { Glyph(DiaryGlyph.DRAFT, tint = Accent) }
                    Column(Modifier.weight(1f).padding(start = 9.dp)) {
                        Text(
                            androidx.compose.ui.text.buildAnnotatedString {
                                append("${period}共记录 ")
                                pushStyle(androidx.compose.ui.text.SpanStyle(color = Accent, fontSize = 25.sp))
                                append(records.size.toString())
                                pop()
                                append(" 篇日记")
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (sampleCount > 0) {
                            Caption("含 $sampleCount 篇示例日记", Modifier.padding(bottom = 3.dp))
                        }
                        Text("${from.format(shortDate)} – ${to.minusDays(1).format(shortDate)}",
                            color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    CatPortrait(Modifier.size(76.dp, 48.dp))
                }
                if (review.samplesAvailable) {
                    TextButton(onClick = { onlyPersonal = !onlyPersonal }) {
                        Text(if (onlyPersonal) "包含示例" else "只看我的")
                    }
                }
            }
        }

        PaperCard(innerPadding = PaddingValues(13.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("情绪分布", Modifier.weight(1f)) {
                    Icon(Icons.Default.FavoriteBorder, null, tint = Accent, modifier = Modifier.size(21.dp))
                }
                TextButton(onClick = { showAnalysis = !showAnalysis }) {
                    Text(if (showAnalysis) "看手选心情" else "看主要情绪", fontSize = 12.sp)
                }
            }
            val distributionNote = when {
                sampleCount > 0 && showAnalysis -> "含示例模拟情绪，每篇日记计一次"
                sampleCount > 0 -> "按手选和示例标注的心情统计"
                showAnalysis -> "按整篇主要情绪统计，每篇日记计一次"
                else -> "按日记里手选的心情统计"
            }
            Caption(distributionNote, Modifier.padding(bottom = 11.dp))
            if (records.isEmpty()) {
                Caption("这段时间还没有日记。", Modifier.padding(vertical = 9.dp))
            } else {
                Distribution(if (showAnalysis) analyses else moodSlices, records.size)
            }
        }

        PaperCard(innerPadding = PaddingValues(13.dp)) {
            SectionTitle(if (showAnalysis) "${period}主要情绪变化" else "${period}心情趋势") { Glyph(DiaryGlyph.CHART, tint = Accent, modifier = Modifier.size(21.dp)) }
            val spans = (0 until days).chunked(if (month) 5 else 1)
            val points = spans.map { span ->
                val start = from.plusDays(span.first().toLong())
                val end = from.plusDays(span.last().toLong())
                val values = records.filter { !it.date.isBefore(start) && !it.date.isAfter(end) }
                    .mapNotNull { trendValues[it.mood] }
                values.takeIf { it.isNotEmpty() }?.average()?.toFloat()
            }
            if (showAnalysis) {
                val groups = spans.mapNotNull { span ->
                    val start = from.plusDays(span.first().toLong())
                    val end = from.plusDays(span.last().toLong())
                    val bucketRecords = records.filter { it.date >= start && it.date <= end }
                    val counts = review.emotionBuckets(outcomes, bucketRecords)
                    if (counts.isEmpty()) null else start to counts
                }
                if (groups.isEmpty()) Caption("这段时间还没有日记。", Modifier.padding(top = 10.dp))
                groups.forEach { (date, counts) ->
                    val summary = counts.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key} ${it.value}" }
                    Caption("${date.format(shortDate)}  $summary", Modifier.padding(top = 5.dp))
                }
            } else if (points.none { it != null }) {
                Caption("有心情标记的日记会出现在这里。", Modifier.padding(top = 10.dp))
            } else {
                Caption(if (month) "按 5 天汇总手选心情" else "按天展示手选心情", Modifier.padding(top = 5.dp))
                MoodTrend(points, spans.map { from.plusDays(it.first().toLong()) }, month)
            }
        }

        PaperCard(innerPadding = PaddingValues(13.dp)) {
            SectionTitle("${period}的小回顾") {
                Text("✧", color = Accent, fontSize = 23.sp)
            }
            Spacer(Modifier.height(11.dp))
            val happy = records.firstOrNull { it.mood == Mood.HAPPY } ?: records.firstOrNull { it.mood == Mood.WARM }
            val common = moodCounts.entries.sortedByDescending { it.value }.take(2).joinToString("、") { it.key.title }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RecapTile("开心的时刻", happy?.displayTitle ?: "还没有选中这类心情的日记", 1,
                    Modifier.weight(1f), happy?.let { { vm.detail(it) } })
                RecapTile("${period}常见心情", common.ifBlank { "还没有心情标记" }, 0,
                    Modifier.weight(1f), if (common.isNotBlank()) ({ showMoods = true }) else null)
            }
        }
    }

    if (showMoods) {
        AlertDialog(
            onDismissRequest = { showMoods = false },
            title = { Text("${period}的心情") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                moodCounts.entries.sortedByDescending { it.value }.forEach { (mood, count) ->
                    Text("${mood.title}  $count 篇")
                }
            } },
            confirmButton = { TextButton(onClick = { showMoods = false }) { Text("关闭") } }
        )
    }
}

@Composable
private fun PeriodTabs(month: Boolean, onSelect: (Boolean) -> Unit) {
    Surface(color = Paper, shape = CircleShape, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Row(Modifier.fillMaxWidth().selectableGroup().padding(3.dp)) {
            listOf("本周", "本月").forEachIndexed { index, title ->
                val active = month == (index == 1)
                Row(
                    Modifier.weight(1f).height(44.dp).clip(CircleShape)
                        .background(if (active) Peach else Color.Transparent)
                        .selectable(active, role = Role.Tab, onClick = { onSelect(index == 1) }),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.DateRange, null, tint = if (active) Ink else Muted, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(title, color = if (active) Ink else Muted, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun Distribution(slices: List<Slice>, total: Int) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        Box(Modifier.weight(.33f).aspectRatio(1f).semantics {
            contentDescription = "共 $total 篇日记"
        }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val band = size.minDimension * .20f
                inset(band / 2f, band / 2f) {
                    var start = -90f
                    slices.filter { it.count > 0 }.forEach { item ->
                        val sweep = 360f * item.count / total
                        val gap = if (sweep == 360f) 0f else minOf(2.5f, sweep * .23f)
                        drawArc(item.color, start + gap / 2f, sweep - gap, false, style = Stroke(band))
                        start += sweep
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$total 篇", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text("日记", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
        Column(Modifier.weight(.67f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            slices.forEach { item ->
                val portion = item.count.toFloat() / total
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val legendColor = if (item.symbol == null) item.color.copy(alpha = .27f) else item.color
                    val legendTitle = item.symbol?.let { "$it ${item.title}" } ?: item.title
                    Surface(color = legendColor, shape = CircleShape) {
                        Text(legendTitle, Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            color = Ink, fontSize = 11.sp, maxLines = 1)
                    }
                    Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(Color(0xFFF5E5D8))) {
                        if (portion > 0) Box(Modifier.fillMaxWidth(portion).fillMaxHeight().background(item.color, CircleShape))
                    }
                    Text("${item.count} 篇 · ${(portion * 100).roundToInt()}%", color = Muted,
                        fontSize = 10.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MoodTrend(values: List<Float?>, dates: List<LocalDate>, month: Boolean) {
    val points = values.mapIndexedNotNull { index, value -> value?.let { "${dates[index].dayOfMonth}日" } }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Column(Modifier.width(26.dp).height(85.dp), verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally) {
            listOf("☀" to Color(0xFFA9661A), "♡" to peachLine, "○" to Color(0xFF648049), "☾" to Color(0xFF6884A2))
                .forEach { (symbol, color) ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(symbol, color = color, fontSize = 14.sp, lineHeight = 16.sp)
                    }
                }
        }
        Column(Modifier.weight(1f)) {
            Canvas(Modifier.fillMaxWidth().height(85.dp).semantics {
                contentDescription = "有心情标记的日期：${points.joinToString("、")}"
            }) {
                val pad = 7.dp.toPx()
                val bottom = size.height - pad
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                repeat(4) { index ->
                    val y = pad + (bottom - pad) * index / 3
                    drawLine(Line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = dash)
                }
                val coordinates = values.mapIndexed { index, value ->
                    value?.let {
                        Offset(size.width * (index + .5f) / values.size, bottom - (bottom - pad) * it)
                    }
                }
                val streak = mutableListOf<Offset>()
                fun drawStreak() {
                    if (streak.size < 2) return
                    val curve = Path().apply {
                        moveTo(streak.first().x, streak.first().y)
                        streak.zipWithNext().forEach { (a, b) ->
                            val middleX = (a.x + b.x) / 2
                            cubicTo(middleX, a.y, middleX, b.y, b.x, b.y)
                        }
                    }
                    val area = Path().apply {
                        addPath(curve)
                        lineTo(streak.last().x, bottom)
                        lineTo(streak.first().x, bottom)
                        close()
                    }
                    drawPath(area, Brush.verticalGradient(listOf(Peach.copy(alpha = .47f), Peach.copy(alpha = .04f))))
                    drawPath(curve, peachLine, style = Stroke(2.1.dp.toPx(), cap = StrokeCap.Round))
                }
                coordinates.forEach { point ->
                    if (point == null) { drawStreak(); streak.clear() } else streak.add(point)
                }
                drawStreak()
                coordinates.filterNotNull().forEach { point ->
                    drawCircle(Paper, 3.5.dp.toPx(), point)
                    drawCircle(peachLine, 3.5.dp.toPx(), point, style = Stroke(1.5.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth()) {
                dates.forEach { date ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (month) "${date.dayOfMonth}日" else "${date.monthValue}.${date.dayOfMonth}",
                            color = Muted, fontSize = 10.sp, maxLines = 1)
                        if (!month) Text(listOf("一", "二", "三", "四", "五", "六", "日")[date.dayOfWeek.value - 1],
                            color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun RecapTile(title: String, detail: String, image: Int, modifier: Modifier, onOpen: (() -> Unit)?) {
    val shape = RoundedCornerShape(15.dp)
    Surface(modifier.clip(shape).then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier),
        color = Color(0xFFFFF5E9), shape = shape, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Row(Modifier.padding(7.dp), verticalAlignment = Alignment.CenterVertically) {
            ReviewLandscape(image, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f).padding(start = 7.dp)) {
                Text(title, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(detail, color = Muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (onOpen != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted, modifier = Modifier.size(13.dp))
        }
    }
}
