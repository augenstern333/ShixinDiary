package cn.shixin.diary

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Composable
internal fun EmotionTrendCard(entries: List<Entry>, outcomes: Map<String, EmotionOverview>,
    from: LocalDate, until: LocalDate, vm: DiaryViewModel) {
    var selected by remember(from, until) { mutableStateOf<LocalDate?>(null) }
    val dates = remember(from, until) { List(ChronoUnit.DAYS.between(from, until).toInt()) { from.plusDays(it.toLong()) } }
    // 把日记按日期分组，组内逐篇按有效情绪累计。点图表日期取出该组日记。
    val groups = remember(entries) { entries.groupBy(Entry::date) }
    val colors = listOf(Color(0xFFF6C667), Color(0xFFBDCD92), Color(0xFFA7A8CC), Line)
    val bars = remember(entries, outcomes, from, until) {
        dates.map { date ->
            val values = IntArray(4)
            groups[date].orEmpty().forEach { entry ->
                val emotion = if (entry.isSample) {
                    EffectiveDiaryEmotion(InferenceStatus.PREDICTED, EmotionLabel.fromCode(entry.demoEmotionCode))
                } else entry.effectiveDiaryEmotion(outcomes)
                val index = when {
                    emotion.polarity == DiaryPolarity.POSITIVE -> 0
                    emotion.label == EmotionLabel.CALM -> 1
                    emotion.polarity == DiaryPolarity.NEGATIVE -> 2
                    else -> 3
                }
                values[index]++
            }
            values
        }
    }
    val maximum = bars.maxOfOrNull { it.sum() }?.coerceAtLeast(1) ?: 1
    PaperCard {
        Text("每日情绪变化", style = MaterialTheme.typography.titleMedium)
        Caption("点日期查看日记")
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("偏正向", "平静", "偏负向", "未确定").forEachIndexed { i, title ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(colors[i], RoundedCornerShape(2.dp)))
                    Text(" $title", color = Muted, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            dates.forEachIndexed { index, date ->
                Surface(onClick = { selected = if (selected == date) null else date },
                    color = if (selected == date) PeachSoft else Color.Transparent, shape = RoundedCornerShape(11.dp)) {
                    Column(Modifier.width(42.dp).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(bars[index].sum().takeIf { it > 0 }?.toString() ?: "–", color = Muted, fontSize = 10.sp)
                        Box(Modifier.height(58.dp).width(16.dp), contentAlignment = Alignment.BottomCenter) {
                            Column {
                                bars[index].forEachIndexed { category, count ->
                                    if (count > 0) Box(Modifier.width(16.dp).height((56f * count / maximum).dp).background(colors[category]))
                                }
                            }
                        }
                        Text("${date.dayOfMonth}日", color = Ink, fontSize = 11.sp)
                    }
                }
            }
        }
        selected?.let { day ->
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Line)
            Text(day.toString(), style = MaterialTheme.typography.titleSmall)
            val matches = groups[day].orEmpty()
            if (matches.isEmpty()) Caption("这一天没有日记。")
            matches.forEach { entry -> DiaryAnalysisRow(vm, entry, outcomes) }
        }
    }
}
