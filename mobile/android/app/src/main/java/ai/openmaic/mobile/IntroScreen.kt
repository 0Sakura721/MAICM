package ai.openmaic.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * First launch only: what this thing is, in one screen.
 *
 * Without it the app opens on the web home, and the first ten seconds — the
 * only ten a judge or a new user gives it — look exactly like a browser. The
 * work that makes this an app (local runtime, native slide renderer, offline
 * playback) is real but lives one layer down.
 *
 * Two actions, because the two audiences want different things: the tour is
 * the product explaining itself, and "直接进入" is everyone who already
 * knows. Neither is hidden behind the other.
 */
@Composable
internal fun IntroScreen(
    onTour: () -> Unit,
    onStart: () -> Unit,
    tourAvailable: Boolean,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MaicmMark(size = 76.dp)
        Spacer(modifier = Modifier.height(22.dp))
        Text(
            text = "MAICM",
            style = MiuixTheme.textStyles.title1,
            color = colors.onBackground,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "把 AI 课堂装进手机",
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurfaceVariantSummary,
        )

        Spacer(modifier = Modifier.height(34.dp))
        IntroPoint("课程在手机本地生成，不上传")
        IntroPoint("幻灯片由 App 原生绘制，翻页即时")
        IntroPoint("断网也能打开已生成的课程")

        Spacer(modifier = Modifier.height(40.dp))
        // Tour button is hidden when the bundled guide asset could not be
        // read: tapping it would otherwise dismiss the intro for good and
        // land on an empty library with no explanation.
        if (tourAvailable) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .background(Color(0xFF722ED1), RoundedCornerShape(12.dp))
                    .clickable(onClick = onTour),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "看 5 分钟导览课",
                    style = MiuixTheme.textStyles.button,
                    color = Color.White,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
        Text(
            text = "直接进入",
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clickable(onClick = onStart)
                .padding(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun IntroPoint(text: String) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .background(colors.primary, CircleShape),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

/**
 * The cube, drawn rather than imported.
 *
 * The same geometry as the launcher icon and the web wordmark: six edges plus
 * the three that meet at the centre. Drawn here so the intro never depends on a
 * bitmap that could be missing from a build variant.
 */
@Composable
internal fun MaicmMark(size: Dp, color: Color = Color(0xFF722ED1)) {
    Canvas(modifier = Modifier.size(size)) {
        val radius = this.size.minDimension * 0.46f
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val stroke = this.size.minDimension * 0.075f

        val vertices = (0 until 6).map { index ->
            val angle = Math.toRadians(-90.0 + 60.0 * index)
            Offset(
                x = cx + radius * cos(angle).toFloat(),
                y = cy + radius * sin(angle).toFloat(),
            )
        }

        val outline = Path().apply {
            moveTo(vertices[0].x, vertices[0].y)
            for (index in 1 until vertices.size) lineTo(vertices[index].x, vertices[index].y)
            close()
        }
        drawPath(
            path = outline,
            color = color,
            style = Stroke(width = stroke, join = StrokeJoin.Round),
        )
        for (index in intArrayOf(0, 2, 4)) {
            drawLine(
                color = color.copy(alpha = 0.82f),
                start = Offset(cx, cy),
                end = vertices[index],
                strokeWidth = stroke * 0.82f,
                cap = StrokeCap.Round,
            )
        }
    }
}
