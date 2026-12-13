package cn.shixin.diary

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
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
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
private val specificTitles = EmotionLabel.entries.map { it.title } +
    listOf("无明显情绪", "具体情绪不确定", "无法判断", "未分析")

private data class ReviewSlice(val title: String, val count: Int, val color: Color, val symbol: String)

private fun reviewAnalysisSlices(titles: List<String>, counts: Map<String, Int>): List<ReviewSlice> =
    titles.mapNotNull { title ->
        counts[title]?.let { ReviewSlice(title, it, analysisColor(title), analysisSymbol(title)) }
    }

@Composable
fun ReviewScreen(vm: DiaryViewModel, entries: List<Entry>, bottomPadding: Dp) {
    var month by rememberSaveable { mutableStateOf(false) }
    var onlyPersonal by rememberSaveable { mutableStateOf(false) }
    var periodOffset by rememberSaveable { mutableStateOf(0) }
    var showAnalysis by rememberSaveable { mutableStateOf(false) }
    val today = LocalDate.now()
    val from = if (month) today.withDayOfMonth(1).plusMonths(periodOffset.toLong())
        else today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(periodOffset.toLong())
    // 范围包含周期起始日、不包含下一周或下一月首日。前端只统计这个范围内的本地记录。
    val until = if (month) from.plusMonths(1) else from.plusWeeks(1)
    val review = remember(entries, vm.demoEntries, from, until, onlyPersonal) {
        selectReviewRecords(entries, vm.demoEntries, from, until, onlyPersonal)
    }
    val outcomes by vm.emotionOverview.collectAsState()
    val moodSummary = remember(review) { review.moodSummary() }
    val moodSlices = remember(moodSummary) {
        moodColors.mapNotNull { (mood, color) ->
            moodSummary.counts[mood]?.let { ReviewSlice(mood.title, it, color, mood.symbol) }
        }
    }
    val (specificSlices, polaritySlices) = remember(review, outcomes) {
        reviewAnalysisSlices(specificTitles, review.emotionBuckets(outcomes)) to
            reviewAnalysisSlices(polarityBucketTitles, review.polarityBuckets(outcomes))
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        StoryHeading("回顾")
        PeriodTabs(month) { month = it; periodOffset = 0 }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { periodOffset-- }) { Text(if (month) "上一月" else "上一周") }
            TextButton(enabled = periodOffset != 0, onClick = { periodOffset = 0 }) { Text(if (month) "回到本月" else "回到本周") }
            TextButton(enabled = periodOffset < 0, onClick = { periodOffset++ }) { Text(if (month) "下一月" else "下一周") }
        }
        ReviewOverview(review, outcomes, from, until, onlyPersonal) { onlyPersonal = !onlyPersonal }

        EmotionTrendCard(review.entries, outcomes, from, until, vm)

        PaperCard(innerPadding = PaddingValues(14.dp)) {
            SectionTitle("心情") {
                Icon(Icons.Default.FavoriteBorder, null, tint = Accent, modifier = Modifier.size(21.dp))
            }
            when {
                review.entries.isEmpty() -> Caption("这段时间还没有日记。", Modifier.padding(top = 8.dp))
                moodSummary.markedCount == 0 -> Caption(
                        "暂无心情记录", Modifier.padding(top = 8.dp)
                )
                else -> {
                    ReviewDistribution(moodSlices, moodSummary.markedCount, compact = !month)
                }
            }
        }

        PaperCard(innerPadding = PaddingValues(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("分析分布", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { showAnalysis = !showAnalysis }) { Text(if (showAnalysis) "收起" else "展开") }
            }
            if (showAnalysis) {
            if (review.entries.isEmpty()) {
                Caption("这段时间还没有日记。", Modifier.padding(top = 8.dp))
            } else {
                Text("具体情绪", style = MaterialTheme.typography.titleSmall, color = Ink)
                Spacer(Modifier.height(6.dp))
                ReviewDistribution(specificSlices, review.entries.size, compact = !month)

                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Line)
                Text("情绪倾向", style = MaterialTheme.typography.titleSmall, color = Ink)
                Spacer(Modifier.height(6.dp))
                ReviewDistribution(polaritySlices, review.entries.size, compact = !month)
            }
            }
        }
    }

}

@Composable
private fun ReviewOverview(
    review: ReviewRecords,
    outcomes: Map<String, EmotionOverview>,
    from: LocalDate,
    until: LocalDate,
    onlyPersonal: Boolean,
    onChangeSampleFilter: () -> Unit
) {
    PaperCard(innerPadding = PaddingValues(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${from.format(shortDate)} — ${until.minusDays(1).format(shortDate)}",
                    color = Ink, style = MaterialTheme.typography.titleMedium)
                if (review.sampleCount > 0) {
                    Caption("含 ${review.sampleCount} 篇示例日记", Modifier.padding(top = 3.dp))
                }
            }
            if (review.samplesAvailable) {
                TextButton(onClick = onChangeSampleFilter) {
                    Text(if (onlyPersonal) "包含示例" else "只看我的")
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Line)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReviewMetric(review.entries.size.toString(), "日记篇数", Modifier.weight(1f))
            ReviewMetric(review.recordedDayCount.toString(), "记录天数", Modifier.weight(1f))
            ReviewMetric(review.completedModelCount(outcomes).toString(), "已分析", Modifier.weight(1f))
        }
    }
}

@Composable
private fun ReviewMetric(value: String, title: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, color = Accent, style = MaterialTheme.typography.headlineSmall)
        Text(title, color = Muted, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun MonthWeekSummaries(
    review: ReviewRecords,
    outcomes: Map<String, EmotionOverview>,
    from: LocalDate,
    until: LocalDate,
    today: LocalDate
) {
    val starts = remember(from, until) {
        generateSequence(from) { day -> day.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).takeIf { it < until } }.toList()
    }
    val lastVisible = maxOf(today, review.entries.maxOfOrNull(Entry::date) ?: today)
    val weeks = remember(review.entries, starts, until, lastVisible) {
        starts.mapIndexedNotNull { index, start ->
            if (start > lastVisible) return@mapIndexedNotNull null
            val end = starts.getOrElse(index + 1) { until }
            ReviewWeek(start, end, review.entries.filter { it.date >= start && it.date < end })
        }
    }
    PaperCard(innerPadding = PaddingValues(14.dp)) {
        SectionTitle("按周回看") { Glyph(DiaryGlyph.CHART, tint = Accent, modifier = Modifier.size(21.dp)) }
        if (review.entries.isEmpty()) {
            Caption("这个月还没有记录可汇总。", Modifier.padding(top = 8.dp))
            return@PaperCard
        }
        if (weeks.count { it.records.isNotEmpty() } < 2) {
            Caption("目前只有一周有记录。", Modifier.padding(top = 5.dp))
        }
        weeks.forEachIndexed { index, week ->
            if (index != 0) HorizontalDivider(color = Line)
            Column(Modifier.padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${week.from.format(shortDate)} — ${week.until.minusDays(1).format(shortDate)}",
                        color = Ink, style = MaterialTheme.typography.titleSmall)
                    Text("${week.records.size} 篇", color = Accent, style = MaterialTheme.typography.labelMedium)
                }
                if (week.records.isEmpty()) return@Column
                val handPicked = review.moodSummary(week.records).counts.entries
                    .sortedByDescending { it.value }.joinToString("　") { "${it.key.title} ${it.value}" }
                val specific = review.emotionBuckets(outcomes, week.records)
                val polarity = review.polarityBuckets(outcomes, week.records)
                Caption("手选心情　${handPicked.ifBlank { "未标记" }}")
                Caption("具体情绪　${specific.summary(specificTitles)}")
                Caption("情绪倾向　${polarity.summary(polarityBucketTitles)}")
            }
        }
    }
}

private fun Map<String, Int>.summary(order: List<String>): String =
    order.mapNotNull { title -> get(title)?.let { "$title $it" } }.joinToString("　")

private data class ReviewWeek(val from: LocalDate, val until: LocalDate, val records: List<Entry>)

@Composable
private fun PeriodTabs(month: Boolean, onSelect: (Boolean) -> Unit) {
    Surface(color = Paper, shape = CircleShape, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Row(Modifier.fillMaxWidth().selectableGroup().padding(3.dp)) {
            listOf("本周", "本月").forEachIndexed { index, title ->
                val active = month == (index == 1)
                Row(
                    Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewDistribution(slices: List<ReviewSlice>, total: Int, compact: Boolean) {
    if (slices.isEmpty() || total == 0) return
    if (compact) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            slices.forEach { slice ->
                Surface(shape = CircleShape, color = slice.color.copy(alpha = .45f)) {
                    Text("${slice.symbol} ${slice.title} ${slice.count} 篇",
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        color = Ink, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        slices.forEach { slice ->
            val portion = slice.count.toFloat() / total
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${slice.symbol} ${slice.title}", Modifier.weight(1f),
                        color = Ink, style = MaterialTheme.typography.labelMedium)
                    Text("${slice.count} 篇 · ${(portion * 100).roundToInt()}%",
                        color = Muted, style = MaterialTheme.typography.labelSmall)
                }
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(Cream)) {
                    Box(Modifier.fillMaxWidth(portion).fillMaxHeight().background(slice.color, CircleShape))
                }
            }
        }
    }
}
