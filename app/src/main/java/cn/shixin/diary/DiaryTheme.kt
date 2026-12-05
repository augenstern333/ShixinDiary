package cn.shixin.diary

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Cream = Color(0xFFFFF2E7)
val Paper = Color(0xFFFFFAF4)
val Ink = Color(0xFF492C20)
val Muted = Color(0xFF765C50)
val Line = Color(0xFFE9D4C3)
val Peach = Color(0xFFF5A487)
val PeachSoft = Color(0xFFFFE4D4)
val Accent = Color(0xFF9F4432)
val Apricot = Color(0xFFF8C9A9)
val PaperShape = RoundedCornerShape(24.dp)

private val diaryColors = lightColorScheme(
    primary = Accent, onPrimary = Color.White, primaryContainer = PeachSoft, onPrimaryContainer = Ink,
    background = Cream, onBackground = Ink, surface = Paper, onSurface = Ink, onSurfaceVariant = Muted,
    outline = Color(0xFFA98B79), outlineVariant = Line, secondary = Color(0xFF795331)
)
private fun diaryText(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp,
    lineHeight = height.sp, letterSpacing = 0.sp
)

private val diaryTypography = Typography(
    displayLarge = diaryText(36, 44, FontWeight.Medium),
    displayMedium = diaryText(32, 40, FontWeight.Medium),
    displaySmall = diaryText(28, 36, FontWeight.Medium),
    headlineLarge = diaryText(28, 36, FontWeight.SemiBold),
    headlineMedium = diaryText(24, 32, FontWeight.SemiBold),
    headlineSmall = diaryText(22, 28, FontWeight.Medium),
    titleLarge = diaryText(18, 25, FontWeight.Medium),
    titleMedium = diaryText(15, 22, FontWeight.Medium),
    titleSmall = diaryText(14, 20, FontWeight.Medium),
    bodyLarge = diaryText(15, 23),
    bodyMedium = diaryText(13, 20),
    bodySmall = diaryText(12, 18),
    labelLarge = diaryText(13, 18, FontWeight.Medium),
    labelMedium = diaryText(12, 17, FontWeight.Medium),
    labelSmall = diaryText(11, 16)
)

@Composable
fun DiaryTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = diaryColors, typography = diaryTypography, content = content)
}

@Composable
fun PaperCard(
    modifier: Modifier = Modifier,
    innerPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = PaperShape, color = Paper,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line), shadowElevation = 2.dp) {
        Column(Modifier.padding(innerPadding), content = content)
    }
}

@Composable
fun PrimaryButton(label: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 46.dp),
        enabled = enabled,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = Peach, contentColor = Color(0xFF602719),
            disabledContainerColor = Color(0xFFF1E1D6), disabledContentColor = Color(0xFF897269)
        )
    ) { Text(label, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun NewDiaryButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        containerColor = Peach,
        contentColor = Color(0xFF682C1E)
    ) {
        Icon(Icons.Default.Add, contentDescription = "新建日记", modifier = Modifier.size(30.dp))
    }
}

@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = Muted)
}

@Composable
fun MoodBadge(mood: Mood, modifier: Modifier = Modifier) {
    val background = when (mood) {
        Mood.HAPPY -> Color(0xFFFFEDC4)
        Mood.TIRED -> Color(0xFFE4EDF3)
        Mood.WARM -> Color(0xFFFFE2DE)
        Mood.CALM -> Color(0xFFE7EDD9)
        Mood.SAD -> Color(0xFFE5E6F4)
        Mood.NERVOUS -> Color(0xFFF4E4D7)
    }
    Surface(modifier, color = background, shape = CircleShape) {
        Text("${mood.symbol} ${mood.title}", Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            color = Ink, fontSize = 12.sp, maxLines = 1)
    }
}

internal fun analysisColor(title: String): Color = when (EmotionLabel.entries.firstOrNull { it.title == title }) {
    EmotionLabel.JOY -> Color(0xFFFFE6A6)
    EmotionLabel.SATISFACTION -> Color(0xFFFFDCBF)
    EmotionLabel.ANTICIPATION -> Color(0xFFFFCC9D)
    EmotionLabel.MOVED -> Color(0xFFF9C5B7)
    EmotionLabel.AFFECTION -> Color(0xFFF4BDD3)
    EmotionLabel.CALM -> Color(0xFFDDE8CB)
    EmotionLabel.SADNESS -> Color(0xFFDCE7F2)
    EmotionLabel.ANXIETY -> Color(0xFFF2D6A0)
    EmotionLabel.ANGER -> Color(0xFFE7A394)
    EmotionLabel.HURT -> Color(0xFFEBD4E3)
    EmotionLabel.LONELINESS -> Color(0xFFDCD6E7)
    EmotionLabel.GUILT -> Color(0xFFDBCABC)
    EmotionLabel.SURPRISE -> Color(0xFFFFF2C9)
    EmotionLabel.CONFUSION -> Color(0xFFE6DDF4)
    EmotionLabel.FATIGUE -> Color(0xFFE4EDF3)
    null -> when (title) {
        DiaryPolarity.POSITIVE.title -> Color(0xFFFFE6A6)
        DiaryPolarity.NEGATIVE.title -> Color(0xFFDCE7F2)
        "无法判断", "具体情绪不确定", "倾向不确定" -> Color(0xFFE1E8ED)
        "无明显情绪" -> Color(0xFFEDE4D9)
        else -> Color(0xFFEFE6DE)
    }
}

internal fun analysisSymbol(title: String): String =
    EmotionLabel.entries.firstOrNull { it.title == title }?.symbol ?: when (title) {
        DiaryPolarity.POSITIVE.title -> DiaryPolarity.POSITIVE.symbol
        DiaryPolarity.NEGATIVE.title -> DiaryPolarity.NEGATIVE.symbol
        "无明显情绪" -> "–"
        "无法判断" -> "…"
        "待重试" -> "↻"
        else -> "…"
    }

@Composable
internal fun AnalysisBadge(title: String) {
    Surface(color = analysisColor(title), shape = CircleShape) {
        Text("${analysisSymbol(title)} $title", Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            color = Ink, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
fun EmptyPaper(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) {
    PaperCard(innerPadding = PaddingValues(22.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(5.dp))
        Caption(text)
        if (action != null) {
            Spacer(Modifier.height(14.dp))
            PrimaryButton(action, onAction)
        }
    }
}

enum class DiaryGlyph { HOME, BOOK, CHART, CAT, PHOTO, TAG, MOOD, DRAFT }

@Composable
fun Glyph(type: DiaryGlyph, modifier: Modifier = Modifier, tint: Color = Ink) {
    Canvas(modifier.size(24.dp)) {
        val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            fun polygon(vararg points: Pair<Float, Float>, close: Boolean = false) {
                val path = Path().apply {
                    moveTo(points.first().first, points.first().second)
                    points.drop(1).forEach { lineTo(it.first, it.second) }
                    if (close) this.close()
                }
                drawPath(path, tint, style = stroke)
            }
            fun line(x: Float, y: Float, bx: Float, by: Float) =
                drawLine(tint, Offset(x, y), Offset(bx, by), 1.65f, StrokeCap.Round)
            when (type) {
                DiaryGlyph.HOME -> {
                    polygon(2f to 11f, 12f to 3f, 22f to 11f)
                    polygon(5f to 10f, 5f to 21f, 10f to 21f, 10f to 15f, 14f to 15f, 14f to 21f, 19f to 21f, 19f to 10f)
                }
                DiaryGlyph.BOOK -> {
                    val book = Path().apply {
                        moveTo(12f, 6f); quadraticTo(8f, 2f, 2f, 5f); lineTo(2f, 19f)
                        quadraticTo(8f, 17f, 12f, 21f); quadraticTo(16f, 17f, 22f, 19f)
                        lineTo(22f, 5f); quadraticTo(16f, 3f, 12f, 6f)
                    }
                    drawPath(book, tint, style = stroke)
                    line(12f, 6f, 12f, 20f)
                }
                DiaryGlyph.CHART -> {
                    drawRoundRect(tint, Offset(3f, 12f), Size(4f, 9f), CornerRadius(1f), style = stroke)
                    drawRoundRect(tint, Offset(10f, 4f), Size(4f, 17f), CornerRadius(1f), style = stroke)
                    drawRoundRect(tint, Offset(17f, 9f), Size(4f, 12f), CornerRadius(1f), style = stroke)
                }
                DiaryGlyph.CAT -> {
                    val head = Path().apply {
                        moveTo(2f, 13f); lineTo(5f, 4f); lineTo(9f, 8f); quadraticTo(12f, 7f, 15f, 8f)
                        lineTo(19f, 4f); lineTo(22f, 13f); quadraticTo(24f, 21f, 12f, 21f)
                        quadraticTo(0f, 21f, 2f, 13f); close()
                    }
                    drawPath(head, tint, style = stroke)
                    drawCircle(tint, 0.9f, Offset(8f, 13f)); drawCircle(tint, 0.9f, Offset(16f, 13f))
                    line(11f, 16f, 13f, 16f)
                }
                DiaryGlyph.PHOTO -> {
                    drawRoundRect(tint, Offset(2f, 3f), Size(20f, 18f), CornerRadius(3f), style = stroke)
                    drawCircle(tint, 1.5f, Offset(8f, 8f), style = stroke)
                    polygon(3f to 17f, 9f to 12f, 13f to 16f, 16f to 11f, 21f to 17f)
                }
                DiaryGlyph.TAG -> {
                    polygon(3f to 3f, 11f to 3f, 21f to 13f, 13f to 21f, 3f to 11f, close = true)
                    drawCircle(tint, 1f, Offset(8f, 8f), style = stroke)
                }
                DiaryGlyph.MOOD -> {
                    drawCircle(tint, 9f, Offset(12f, 12f), style = stroke)
                    drawCircle(tint, 1f, Offset(9f, 10f)); drawCircle(tint, 1f, Offset(15f, 10f))
                    drawPath(Path().apply { moveTo(8f, 14f); quadraticTo(12f, 19f, 16f, 14f) }, tint, style = stroke)
                }
                DiaryGlyph.DRAFT -> {
                    drawRoundRect(tint, Offset(4f, 2f), Size(16f, 20f), CornerRadius(3f), style = stroke)
                    line(8f, 8f, 16f, 8f); line(8f, 12f, 16f, 12f); line(8f, 16f, 13f, 16f)
                }
            }
        }
    }
}

@Composable
fun CatPortrait(modifier: Modifier = Modifier, showPaws: Boolean = true) {
    Canvas(modifier) {
        scale(size.width / 108f, size.height / 68f, pivot = Offset.Zero) {
            val outline = Color(0xFF865137)
            val stroke = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val head = Path().apply {
                moveTo(9f, 47f); quadraticTo(9f, 35f, 16f, 27f)
                quadraticTo(15f, 14f, 21f, 6f); quadraticTo(27f, 1f, 40f, 14f)
                quadraticTo(50f, 10f, 65f, 13f); quadraticTo(77f, -1f, 84f, 5f)
                quadraticTo(90f, 9f, 90f, 25f); quadraticTo(100f, 35f, 100f, 47f)
                quadraticTo(103f, 63f, 54f, 65f); quadraticTo(8f, 65f, 9f, 47f); close()
            }
            drawPath(head, Color(0xFFFFF4DA))
            val patch = Path().apply {
                moveTo(16f, 27f); quadraticTo(15f, 14f, 21f, 6f)
                quadraticTo(27f, 1f, 40f, 14f); quadraticTo(49f, 12f, 54f, 12f)
                quadraticTo(48f, 30f, 17f, 35f); close()
            }
            drawPath(patch, Color(0xFFFFCA9F))
            drawPath(head, outline, style = stroke)
            drawPath(Path().apply { moveTo(21f, 23f); lineTo(24f, 11f); lineTo(35f, 20f); close() }, Color(0xFFF2A68F))
            drawPath(Path().apply { moveTo(74f, 19f); lineTo(82f, 10f); lineTo(86f, 22f); close() }, Color(0xFFF2A68F))
            drawOval(Color(0xFFF5BBA7), Offset(18f, 42f), Size(19f, 9f))
            drawOval(Color(0xFFF5BBA7), Offset(71f, 42f), Size(19f, 9f))
            drawPath(Path().apply {
                moveTo(28f, 37f); quadraticTo(33f, 31f, 40f, 37f)
                moveTo(67f, 37f); quadraticTo(74f, 31f, 80f, 37f)
                moveTo(48f, 44f); quadraticTo(52f, 49f, 54f, 44f); quadraticTo(57f, 49f, 61f, 44f)
            }, outline, style = stroke)
            drawCircle(outline, 1.8f, Offset(54f, 42f))
            listOf(0f, 5f).forEach { y ->
                drawLine(outline, Offset(6f, 43f + y), Offset(18f, 45f + y), 1.3f, StrokeCap.Round)
                drawLine(outline, Offset(90f, 45f + y), Offset(102f, 43f + y), 1.3f, StrokeCap.Round)
            }
            if (showPaws) {
                listOf(24f, 69f).forEach { x ->
                    drawOval(Color(0xFFFFF4DA), Offset(x, 54f), Size(18f, 13f))
                    drawOval(outline, Offset(x, 54f), Size(18f, 13f), style = stroke)
                }
            }
        }
    }
}

val warmBackdrop = Brush.verticalGradient(listOf(Color(0xFFFFE5D2), Cream, Color(0xFFFFF7ED)))
