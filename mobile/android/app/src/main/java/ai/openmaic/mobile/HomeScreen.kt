package ai.openmaic.mobile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The first screen: say what you want to learn.
 *
 * This replaces the web home page. The page it used to show was a gradient, a
 * wordmark, a large question and one input, drawn by CSS inside a WebView — the
 * one surface in the app that looked and scrolled like a website. Drawing it
 * here means the app opens on something native, and the first tap no longer
 * waits for a page load.
 *
 * The composer is a single text field plus a send action. Attachments and voice
 * are not wired: the web composer supports both, and a button that opens nothing
 * is worse than a button that is not there. It is a text send, and the course
 * starts generating from it.
 */
@Composable
internal fun HomeScreen(
    status: String,
    ready: Boolean,
    courses: List<CourseRow>,
    builtIn: BuiltInCourse?,
    onOpenBuiltIn: () -> Unit,
    onOpenCourse: (String) -> Unit,
    onGenerate: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    var prompt by remember { mutableStateOf("") }
    val scroll = rememberScrollState()

    // The brand gradient: pale violet at the top fading to a warmer lavender at
    // the bottom, borrowed from the web page so the two surfaces agree.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFFF4F6FF), Color(0xFFFDF4FF), Color(0xFFFBF7FF)),
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .imePadding()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(8.dp))

            // Top row: settings on the left, the web escape hatch on the right.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onOpenSettings),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⚙", fontSize = 20.sp, color = Color(0xFF3A3A44))
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "网页版",
                    style = MiuixTheme.textStyles.footnote1,
                    color = Color(0xFF7A7A88),
                    modifier = Modifier
                        .clickable(onClick = onOpenWeb)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            Spacer(Modifier.height(56.dp))

            // Wordmark: the cube drawn in code, not a bitmap that could go
            // missing from a build variant.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MaicmMark(size = 40.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "MAICM",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF14141A),
                )
            }

            Spacer(Modifier.height(28.dp))

            Text(
                text = "今天想学什么？",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF14141A),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            Text(
                text = "说说你想学什么，AI 为你生成互动课堂",
                style = MiuixTheme.textStyles.footnote1,
                color = Color(0xFF8A8A99),
            )

            Spacer(Modifier.height(20.dp))

            // The service state. A first launch spends seconds unpacking the
            // runtime, and without this the composer looks ready while nothing
            // can start — so the field is disabled until the server answers.
            if (!ready || status.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x0F722ED1), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (ready) Color(0xFF34C759) else Color(0xFFFF9F0A)),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = status.ifBlank { if (ready) "服务已就绪" else "正在准备…" },
                        style = MiuixTheme.textStyles.footnote1,
                        color = Color(0xFF6A6A78),
                    )
                }
                Spacer(Modifier.height(16.dp))
            }

            Composer(
                prompt = prompt,
                onPromptChange = { prompt = it },
                enabled = ready,
                onSend = {
                    val trimmed = prompt.trim()
                    if (trimmed.isEmpty()) return@Composer
                    prompt = ""
                    onGenerate(trimmed)
                },
            )

            Spacer(Modifier.height(36.dp))

            // The built-in tour, then the user's own courses. Both were on the
            // previous home; keeping them here means the library is still one
            // screen away rather than behind the web surface.
            if (builtIn != null) {
                SectionLabel("先看看")
                Spacer(Modifier.height(8.dp))
                CourseCard(
                    title = builtIn.title,
                    subtitle = "${builtIn.scenes.size} 个场景 · 内置",
                    onClick = onOpenBuiltIn,
                )
                Spacer(Modifier.height(20.dp))
            }

            SectionLabel(if (courses.isEmpty()) "我的课程" else "我的课程 · ${courses.size}")
            Spacer(Modifier.height(8.dp))

            if (courses.isEmpty()) {
                Text(
                    text = "还没有课程。在上面说一句想学什么，AI 会生成第一门。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = Color(0xFF9A9AA8),
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                for (course in courses) {
                    CourseCard(
                        title = course.title,
                        subtitle = course.meta,
                        onClick = { onOpenCourse(course.id) },
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }

            Spacer(Modifier.height(48.dp))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        fontWeight = FontWeight.Medium,
        color = Color(0xFF7A7A88),
    )
}

@Composable
private fun CourseCard(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .border(1.dp, Color(0x14000000), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF1A1A22),
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MiuixTheme.textStyles.footnote1,
                color = Color(0xFF9A9AA8),
            )
        }
    }
}

/**
 * The mark: a cube in the brand purple, the same geometry as the launcher icon.
 *
 * Brought back from `IntroScreen.kt`, which was removed as dead code. It has a
 * caller again — the wordmark on this screen — so the two surfaces draw the same
 * shape rather than one bitmap and one path. The vertices describe a hexagon of
 * radius 0.46 of the box with the three spokes meeting at the centre, which is
 * the launcher's hexagon scaled to this size.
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
        // A faint body under the strokes, for the reason the launcher icon has
        // one: an outline alone loses its interior on a pale background.
        drawPath(path = outline, color = color.copy(alpha = 0.14f), style = Fill)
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

/**
 * The input and its send action.
 *
 * A `BasicTextField` rather than a Miuix text field: the web composer is a
 * rounded card with a placeholder and no label, and Miuix's field draws a label
 * row this design does not have. The shape and the border are the whole styling.
 */
@Composable
private fun Composer(
    prompt: String,
    onPromptChange: (String) -> Unit,
    enabled: Boolean,
    onSend: () -> Unit,
) {
    val canSend = enabled && prompt.isNotBlank()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White)
            .border(1.dp, Color(0x14000000), RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            value = prompt,
            onValueChange = onPromptChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
            enabled = enabled,
            textStyle = TextStyle(
                fontSize = 16.sp,
                color = if (enabled) Color(0xFF1A1A22) else Color(0xFFB0B0BC),
            ),
            cursorBrush = SolidColor(Color(0xFF722ED1)),
            decorationBox = { inner ->
                if (prompt.isEmpty()) {
                    Text(
                        text = if (enabled) "输入学习主题…" else "正在准备服务…",
                        fontSize = 16.sp,
                        color = Color(0xFFB0B0BC),
                    )
                }
                inner()
            },
        )

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (canSend) Color(0xFF722ED1) else Color(0xFFEDEDF2))
                    .then(if (canSend) Modifier.clickable(onClick = onSend) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "↑",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (canSend) Color.White else Color(0xFFB8B8C4),
                )
            }
        }
    }
}
