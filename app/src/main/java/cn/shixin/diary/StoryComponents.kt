package cn.shixin.diary

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

@Composable
fun StoryHeading(title: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(title, style = MaterialTheme.typography.headlineLarge, color = Ink)
            Canvas(Modifier.width(76.dp).height(5.dp)) {
                drawPath(Path().apply {
                    moveTo(0f, size.height * .8f)
                    quadraticTo(size.width * .47f, 0f, size.width, size.height * .32f)
                }, Peach, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        PawMark(Modifier.padding(start = 9.dp, bottom = 3.dp).size(23.dp), Peach)
    }
}

@Composable
fun PawMark(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawOval(color, Offset(w * .25f, h * .48f), Size(w * .51f, h * .37f))
        listOf(.12f to .34f, .32f to .15f, .58f to .12f, .79f to .29f).forEach { (x, y) ->
            drawOval(color, Offset(w * x, h * y), Size(w * .16f, h * .23f))
        }
    }
}

@Composable
fun FeatureIcon(color: Color, content: @Composable () -> Unit) {
    Surface(color = color, shape = RoundedCornerShape(13.dp)) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
fun SectionTitle(title: String, modifier: Modifier = Modifier, icon: @Composable () -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        FeatureIcon(Color(0xFFFFEDDA), icon)
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = Ink)
    }
}
