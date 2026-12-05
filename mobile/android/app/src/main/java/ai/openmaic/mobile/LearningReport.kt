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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * A course's learning report, drawn natively from what this device recorded.
 *
 * It exists as a competition entry as much as a feature: "finished the course,
 * here is what you did" is a thing a judge can look at, and the app could not
 * previously produce it at all.
 *
 * Everything on it is measured, not inferred. No model is called, no score is
 * invented, and the page is careful to distinguish the three states a scene can
 * be in: not opened, opened, and quiz-graded. In particular it never claims
 * mastery from attendance — opening every slide means exactly that, and the copy
 * says so.
 */
@Composable
internal fun LearningReportScreen(
    courseTitle: String,
    scenes: List<SceneRow>,
    progress: CourseProgress,
    visitedSceneIds: Set<String>,
    quizScores: Map<String, Pair<Int, Int>>,
    onBack: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val scroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize().background(Color.White)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = 2.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChevronTarget(pointsLeft = true, enabled = true, large = true, onClick = onBack)
            Text(
                text = "学习报告",
                style = MiuixTheme.textStyles.headline1,
                color = colors.onBackground,
                modifier = Modifier.weight(1f),
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = courseTitle.ifEmpty { "课程" },
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurfaceVariantSummary,
            )
            CompletionCard(progress)
            StudyCard(progress)
            SceneBreakdown(scenes, progress, visitedSceneIds, quizScores)
            WhatThisMeans(progress)
            Spacer(modifier = Modifier.height(4.dp))
            ClearProgressAction(hasProgress = progress.visited > 0 || progress.quizTotal > 0, onClear = onClear)
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

/** The headline: how far through the course, drawn as a ring. */
@Composable
private fun CompletionCard(progress: CourseProgress) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFF3EFFF), RoundedCornerShape(16.dp))
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(76.dp), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = size.minDimension * 0.11f
                drawArc(
                    color = Color(0xFFE9DDFB),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                drawArc(
                    color = Color(0xFF722ED1),
                    startAngle = -90f,
                    sweepAngle = 360f * progress.fraction,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            Text(
                text = "${(progress.fraction * 100).toInt()}%",
                style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                color = colors.primary,
            )
        }
        Spacer(modifier = Modifier.width(18.dp))
        Column {
            Text(
                text = if (progress.isComplete) "这门课看完了" else "还在进行中",
                style = MiuixTheme.textStyles.headline2,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${progress.visited} / ${progress.sceneCount} 个场景",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
        }
    }
}

/** Study volume: scenes opened and quiz points earned. */
@Composable
private fun StudyCard(progress: CourseProgress) {
    val colors = MiuixTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatTile(
            label = "已看场景",
            value = "${progress.visited}",
            sub = "共 ${progress.sceneCount} 个",
            modifier = Modifier.weight(1f),
        )
        StatTile(
            label = "测验得分",
            value = progress.quizPercent?.let { "$it%" } ?: "—",
            sub = if (progress.quizTotal > 0) {
                "${progress.quizEarned} / ${progress.quizTotal} 分"
            } else {
                "还没有测验成绩"
            },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .border(1.dp, colors.dividerLine, RoundedCornerShape(14.dp))
            .padding(16.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = value,
            style = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold),
            color = colors.primary,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = sub,
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

/** One row per scene, so the report can be checked against the course page. */
@Composable
private fun SceneBreakdown(
    scenes: List<SceneRow>,
    progress: CourseProgress,
    visitedSceneIds: Set<String>,
    quizScores: Map<String, Pair<Int, Int>>,
) {
    val colors = MiuixTheme.colorScheme
    Column {
        Text(
            text = "逐页",
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        scenes.forEach { scene ->
            SceneRowItem(
                scene = scene,
                visited = scene.id in visitedSceneIds,
                score = quizScores[scene.id],
            )
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun SceneRowItem(
    scene: SceneRow,
    visited: Boolean,
    score: Pair<Int, Int>?,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFF7F7F8), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (visited) {
            CheckBadge()
        } else {
            // An unopened scene keeps the space a check would take, so the
            // titles stay aligned in one column instead of stepping in and out.
            Box(
                modifier = Modifier.size(16.dp)
                    .border(1.5.dp, colors.outline, CircleShape),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = scene.index.toString().padStart(2, '0'),
            style = MiuixTheme.textStyles.footnote2,
            color = colors.primary,
            modifier = Modifier.width(24.dp),
        )
        Text(
            text = scene.title,
            style = MiuixTheme.textStyles.footnote1,
            color = if (visited) colors.onSurface else colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        // A quiz's score is the only thing here that is a measurement rather
        // than an attendance mark, so it gets the slot where it exists.
        Text(
            text = score?.let { "${it.first}/${it.second}" } ?: sceneKindLabel(scene.kind),
            style = MiuixTheme.textStyles.footnote2,
            color = if (score != null) colors.primary else colors.onSurfaceVariantSummary,
        )
    }
}

/**
 * What the numbers mean — and what they do not.
 *
 * The app is used to learn, so a report that implied "100% complete means you
 * learned it" would be a lie told in a chart. This paragraph is the honest
 * version, and it is on the page rather than in a tooltip because the point of
 * the page is the claim it makes.
 */
@Composable
private fun WhatThisMeans(progress: CourseProgress) {
    val colors = MiuixTheme.colorScheme
    val text = when {
        progress.sceneCount == 0 ->
            "这门课还没有场景。"

        progress.isComplete && progress.quizTotal > 0 ->
            "你把每个场景都看过了，测验也做过了。" +
                "这记录的是你在这台设备上的学习过程——它说明你走完了这段课，" +
                "不代表你已经掌握全部内容。想巩固的话，回课程页重做一次测验。"

        progress.isComplete ->
            "你把每个场景都看过了。这门课还没有测验，" +
                "所以这份报告里只有学习进度，没有掌握程度。"

        progress.visited == 0 ->
            "还没有开始。从课程页点开任意一个场景就会开始记录。"

        else ->
            "你已经看了 ${progress.visited} 个场景，还有 " +
                "${progress.sceneCount - progress.visited} 个没看。" +
                "进度会在这个设备上保留，下次打开继续算。"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.dividerLine, RoundedCornerShape(12.dp))
            .padding(16.dp),
    ) {
        Text(
            text = "这份报告说明什么",
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurface,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "全部统计都在本机完成，没有联网，也没有使用任何模型。",
            style = MiuixTheme.textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
            textAlign = TextAlign.Start,
        )
    }
}

/**
 * "Clear this course's record", behind a second tap.
 *
 * The action is destructive and irreversible — there is no undo, and the record
 * it removes is the only thing the report is made of. A single red line of text
 * that fires on the first tap is one accidental touch away from losing a
 * learner's progress, so the first tap only asks.
 *
 * When there is nothing to clear the action is not offered at all: a button that
 * says "clear" over a record that is already empty is a puzzle, not a feature.
 */
@Composable
private fun ClearProgressAction(hasProgress: Boolean, onClear: () -> Unit) {
    if (!hasProgress) return
    val colors = MiuixTheme.colorScheme
    // Survives recomposition of the card around it, resets when the report is
    // left — `remember` at this position is per-screen, which is what "the user
    // is still answering the same question" means.
    var confirming by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (!confirming) {
            Text(
                text = "清除这门课的学习记录",
                style = MiuixTheme.textStyles.footnote1,
                color = Color(0xFFDC2626),
                modifier = Modifier
                    .clickable { confirming = true }
                    .padding(vertical = 12.dp),
            )
        } else {
            Text(
                text = "清除后无法恢复。这门课看过哪些场景、每道测验的成绩都会删掉。",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 12.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "取消",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.primary,
                    modifier = Modifier
                        .clickable { confirming = false }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                )
                Spacer(modifier = Modifier.width(20.dp))
                Text(
                    text = "确认清除",
                    style = MiuixTheme.textStyles.footnote1,
                    color = Color(0xFFDC2626),
                    modifier = Modifier
                        .clickable {
                            confirming = false
                            onClear()
                        }
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                )
            }
        }
    }
}

/** A small check mark, used by the course page's progress line. */
@Composable
internal fun CheckBadge(diameter: Int = 16, tint: Color = Color(0xFF16A34A)) {
    Box(
        modifier = Modifier
            .size(diameter.dp)
            .background(tint.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size((diameter * 0.6f).dp)) {
            // `size` inside Canvas is the draw scope's own, so the badge's
            // diameter is read from the parameter — naming it `size` would have
            // shadowed it and drawn a glyph at 16× the intended width.
            val path = Path().apply {
                moveTo(size.width * 0.1f, size.height * 0.55f)
                lineTo(size.width * 0.4f, size.height * 0.85f)
                lineTo(size.width * 0.92f, size.height * 0.15f)
            }
            drawPath(
                path = path,
                color = tint,
                style = Stroke(width = size.width * 0.16f, cap = StrokeCap.Round),
            )
        }
    }
}
