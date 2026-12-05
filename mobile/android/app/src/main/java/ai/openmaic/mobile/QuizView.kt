package ai.openmaic.mobile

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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * A quiz, drawn natively.
 *
 * The web app's `QuizView` is a five-phase machine (cover → answering →
 * submitting → grading → review). This screen keeps the same four phases a
 * learner sees — cover, answering, grading, report — because the phases are the
 * product, not the framework: a quiz that dropped straight into a form would
 * lose the "3 questions, 3 points, start" moment that tells someone what they
 * are about to do.
 *
 * The difference from the web version is what grading can honestly claim.
 * Choice questions are marked locally by [gradeChoiceQuestion], the same rule
 * the web uses. A short answer has no local answer key — the web scores it with
 * the classroom model through `POST /api/quiz-grade` — so this screen reports
 * it as *not machine-graded* instead of inventing a score. That distinction is
 * visible in the report: "待老师/AI 批改" is a different sentence from "答错了".
 */
@Composable
internal fun QuizScreen(
    quiz: Quiz,
    modifier: Modifier = Modifier,
    onGraded: (QuizResult) -> Unit = {},
) {
    var phase by remember { mutableStateOf(QuizPhase.Cover) }
    var answers by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var textAnswers by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var result by remember { mutableStateOf<QuizResult?>(null) }

    Column(modifier = modifier.fillMaxSize().background(Color.White)) {
        when (phase) {
            QuizPhase.Cover -> QuizCover(
                quiz = quiz,
                onStart = { phase = QuizPhase.Answering },
            )

            QuizPhase.Answering -> QuizForm(
                quiz = quiz,
                answers = answers,
                textAnswers = textAnswers,
                onPickOption = { questionId, value ->
                    answers = toggleOption(quiz, questionId, value, answers)
                },
                onTextChange = { questionId, text ->
                    textAnswers = textAnswers + (questionId to text)
                },
                onSubmit = {
                    val graded = gradeQuiz(quiz, answers, textAnswers)
                    result = graded
                    phase = QuizPhase.Report
                    // Reported once, at submission: a report is what the course
                    // page's progress line accounts for, and re-reporting on
                    // every recomposition would rewrite the same record.
                    onGraded(graded)
                },
            )

            QuizPhase.Report -> QuizReport(
                quiz = quiz,
                answers = answers,
                textAnswers = textAnswers,
                result = result ?: QuizResult(emptyList(), quiz.totalPoints),
                onRetry = {
                    answers = emptyMap()
                    textAnswers = emptyMap()
                    result = null
                    phase = QuizPhase.Cover
                },
            )
        }
    }
}

private enum class QuizPhase { Cover, Answering, Report }

/**
 * Toggle one option on or off.
 *
 * A single-choice question replaces the selection; a multiple-choice one adds or
 * removes it. Doing it here rather than in the setter keeps both question kinds
 * on one path, because the difference is exactly "replace versus toggle" and
 * nothing else about answering differs.
 */
private fun toggleOption(
    quiz: Quiz,
    questionId: String,
    value: String,
    current: Map<String, List<String>>,
): Map<String, List<String>> {
    val question = quiz.questions.firstOrNull { it.id == questionId } ?: return current
    val picked = current[questionId].orEmpty()
    val next = when (question.type) {
        QuizQuestionType.Multiple ->
            if (picked.contains(value)) picked - value else picked + value
        else -> listOf(value)
    }
    return current + (questionId to next)
}

/**
 * Mark everything this device can mark honestly.
 *
 * Choice questions grade locally. A short answer is left `graded = false` with
 * no points, and the report says so — awarding zero would claim the learner got
 * it wrong, and awarding full marks would claim they got it right. Neither has
 * happened yet, so the score banner excludes those points and the total it
 * divides by excludes them too.
 */
private fun gradeQuiz(
    quiz: Quiz,
    answers: Map<String, List<String>>,
    textAnswers: Map<String, String>,
): QuizResult {
    val grades = quiz.questions.map { question ->
        if (question.isShortAnswer) {
            QuizGrade(
                questionId = question.id,
                correct = null,
                earned = 0,
                graded = false,
                comment = if (textAnswers[question.id].isNullOrBlank()) {
                    "未作答"
                } else {
                    "待批改"
                },
            )
        } else {
            gradeChoiceQuestion(question, answers[question.id].orEmpty())
        }
    }
    // The denominator follows what was actually graded: a quiz with one short
    // answer out of four questions is out of 3 points right now, not 4.
    val gradedPoints = quiz.questions
        .filter { !it.isShortAnswer }
        .sumOf { it.points }
    return QuizResult(grades = grades, totalPoints = gradedPoints)
}
/** How many questions have an answer worth submitting. */
private fun answeredCount(
    quiz: Quiz,
    answers: Map<String, List<String>>,
    textAnswers: Map<String, String>,
): Int = quiz.questions.count { question ->
    if (question.isShortAnswer) {
        !textAnswers[question.id].isNullOrBlank()
    } else {
        answers[question.id].orEmpty().isNotEmpty()
    }
}

// ─── Cover ──────────────────────────────────────────────────────────────────

@Composable
private fun QuizCover(quiz: Quiz, onStart: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(64.dp).background(Color(0xFFF3EFFF), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "测",
                style = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, color = colors.primary),
)
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = "随堂测验",
            style = MiuixTheme.textStyles.headline1,
            color = colors.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "${quiz.questions.size} 道题 · 共 ${quiz.totalPoints} 分",
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "选择题会立刻判分；简答题这次不会自动批改。",
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(24.dp))
        PrimaryButton(text = "开始作答", onClick = onStart)
    }
}

// ─── Answering ──────────────────────────────────────────────────────────────

@Composable
private fun QuizForm(
    quiz: Quiz,
    answers: Map<String, List<String>>,
    textAnswers: Map<String, String>,
    onPickOption: (String, String) -> Unit,
    onTextChange: (String, String) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val answered = answeredCount(quiz, answers, textAnswers)
    val scroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "作答中",
                style = MiuixTheme.textStyles.headline2,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "$answered / ${quiz.questions.size}",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.weight(1f))
            // Enabled only once every question has an answer, matching the web
            // button: a submit that silently skipped an empty question would
            // produce a report the learner did not ask for.
            PrimaryButton(
                text = "交卷",
                enabled = answered == quiz.questions.size,
                compact = true,
                onClick = onSubmit,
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
            quiz.questions.forEachIndexed { index, question ->
                QuestionCard(
                    question = question,
                    number = index + 1,
                    picked = answers[question.id].orEmpty(),
                    text = textAnswers[question.id].orEmpty(),
                    onPickOption = { value -> onPickOption(question.id, value) },
                    onTextChange = { text -> onTextChange(question.id, text) },
                )
            }
        }
    }
}

@Composable
private fun QuestionCard(
    question: QuizQuestion,
    number: Int,
    picked: List<String>,
    text: String,
    onPickOption: (String) -> Unit,
    onTextChange: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.dividerLine, RoundedCornerShape(12.dp))
            .padding(16.dp),
    ) {
        Row {
            Text(
                text = "$number.",
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                color = colors.primary,
                modifier = Modifier.width(22.dp),
            )
            Text(
                text = question.question,
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurface,
            )
        }
        Spacer(modifier = Modifier.height(12.dp))

        if (question.isShortAnswer) {
            ShortAnswerField(value = text, onValueChange = onTextChange)
        } else {
            question.options.forEachIndexed { index, option ->
                OptionRow(
                    letter = optionLetter(index),
                    option = option,
                    selected = picked.contains(option.value),
                    multiple = question.type == QuizQuestionType.Multiple,
                    onClick = { onPickOption(option.value) },
                )
                if (index != question.options.lastIndex) Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun OptionRow(
    letter: String,
    option: QuizOption,
    selected: Boolean,
    multiple: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) Color(0xFFF3EFFF) else Color(0xFFF7F7F8), shape)
            .border(1.dp, if (selected) colors.primary else colors.dividerLine, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                // A square-ish box for multi-select, a circle for single: the
                // shape is the affordance that says "one of these" versus "any
                // number of these", and it costs one line.
                .background(
                    if (selected) colors.primary else Color.White,
                    if (multiple) RoundedCornerShape(6.dp) else CircleShape,
                )
                .border(
                    1.dp,
                    if (selected) colors.primary else colors.outline,
                    if (multiple) RoundedCornerShape(6.dp) else CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Text(
                    text = "✓",
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    color = Color.White,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "$letter. ",
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
        )
        Text(
            text = option.label,
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurface,
        )
    }
}

@Composable
private fun ShortAnswerField(value: String, onValueChange: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFF7F7F8), RoundedCornerShape(10.dp))
            .border(1.dp, colors.dividerLine, RoundedCornerShape(10.dp))
            .padding(12.dp),
    ) {
        if (value.isEmpty()) {
            Text(
                text = "写下你的答案…",
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurfaceVariantSummary,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().height(72.dp),
            textStyle = TextStyle(
                color = colors.onSurface,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            ),
            cursorBrush = SolidColor(colors.primary),
        )
    }
}

// ─── Report ─────────────────────────────────────────────────────────────────

@Composable
private fun QuizReport(
    quiz: Quiz,
    answers: Map<String, List<String>>,
    textAnswers: Map<String, String>,
    result: QuizResult,
    onRetry: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val scroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "测验报告",
                style = MiuixTheme.textStyles.headline2,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "重做",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.primary,
                )
            }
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
            ScoreBanner(result = result)
            quiz.questions.forEachIndexed { index, question ->
                ReviewCard(
                    question = question,
                    number = index + 1,
                    picked = answers[question.id].orEmpty(),
                    text = textAnswers[question.id].orEmpty(),
                    grade = result.grades.firstOrNull { it.questionId == question.id },
                )
            }
        }
    }
}

@Composable
private fun ScoreBanner(result: QuizResult) {
    val colors = MiuixTheme.colorScheme
    // A quiz made only of short answers has nothing this device can mark, so
    // both the numerator and the denominator are zero. "0 / 0" reads as a
    // failure; there is no score yet, and saying so is the honest report.
    val hasScore = result.totalPoints > 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFF3EFFF), RoundedCornerShape(14.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (hasScore) {
            Text(
                text = "${result.earned} / ${result.totalPoints}",
                style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold),
                color = colors.primary,
            )
            Spacer(modifier = Modifier.height(4.dp))
        }
        Text(
            text = buildString {
                if (hasScore) append("答对 ${result.correctCount} 题")
                if (result.pendingCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("${result.pendingCount} 题待批改")
                }
            }.ifEmpty { "全部待批改" },
            style = if (hasScore) {
                MiuixTheme.textStyles.footnote1
            } else {
                MiuixTheme.textStyles.headline2
            },
            color = if (hasScore) colors.onSurfaceVariantSummary else colors.primary,
        )
        if (result.pendingCount > 0) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "简答题需要 AI 或老师批改。这台设备上没有可用的评分服务，" +
                    "所以它不计入上面的分数——这不代表你答错了。",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ReviewCard(
    question: QuizQuestion,
    number: Int,
    picked: List<String>,
    text: String,
    grade: QuizGrade?,
) {
    val colors = MiuixTheme.colorScheme
    val accent = when {
        grade == null -> colors.onSurfaceVariantSummary
        !grade.graded -> colors.onSurfaceVariantSummary
        grade.correct == true -> Color(0xFF16A34A)
        else -> Color(0xFFDC2626)
    }
    val badge = when {
        grade == null -> ""
        !grade.graded -> "待批改"
        grade.correct == true -> "答对"
        else -> "答错"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.dividerLine, RoundedCornerShape(12.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "$number.",
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                color = colors.primary,
                modifier = Modifier.width(22.dp),
            )
            Text(
                text = question.question,
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (badge.isNotEmpty()) {
                Text(
                    text = badge,
                    style = MiuixTheme.textStyles.footnote2,
                    color = accent,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))

        if (question.isShortAnswer) {
            Text(
                text = if (text.isBlank()) "（未作答）" else text,
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurface,
            )
        } else {
            question.options.forEachIndexed { index, option ->
                val isPicked = picked.contains(option.value)
                val isKey = question.resolvedAnswer.contains(option.value)
                // The key is shown for every question, not only the wrong ones:
                // after a reviewed quiz the useful object is the answer, and
                // hiding it on correct rows makes the report read as a score
                // sheet rather than a recap.
                val shape = RoundedCornerShape(8.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .background(
                            when {
                                isKey -> Color(0xFFECFDF3)
                                isPicked -> Color(0xFFFEF2F2)
                                else -> Color.Transparent
                            },
                            shape,
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = optionLetter(index),
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.width(18.dp),
                    )
                    Text(
                        text = option.label,
                        style = MiuixTheme.textStyles.body1,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    when {
                        isKey && isPicked -> Text(
                            "你的答案 ✓",
                            style = MiuixTheme.textStyles.footnote2,
                            color = Color(0xFF16A34A),
                        )
                        isKey -> Text(
                            "正确答案",
                            style = MiuixTheme.textStyles.footnote2,
                            color = Color(0xFF16A34A),
                        )
                        isPicked -> Text(
                            "你的答案",
                            style = MiuixTheme.textStyles.footnote2,
                            color = Color(0xFFDC2626),
                        )
                    }
                }
            }
        }

        if (!question.analysis.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "解析",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = question.analysis,
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurface,
            )
        }
    }
}

// ─── Shared controls ────────────────────────────────────────────────────────

/**
 * A filled button.
 *
 * Drawn rather than imported: the shell has no button dependency (Miuix's basic
 * set is `Card` / `Scaffold` / `Text`), and a rounded box with a click handler
 * is smaller than any component library's version would be. Disabled reads as a
 * grey fill with no click target, the same way the web button does.
 */
@Composable
private fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .background(
                if (enabled) colors.primary else Color(0xFFE5E5EA),
                RoundedCornerShape(if (compact) 8.dp else 12.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(
                horizontal = if (compact) 14.dp else 28.dp,
                vertical = if (compact) 7.dp else 12.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = if (compact) MiuixTheme.textStyles.footnote1 else MiuixTheme.textStyles.body1,
            color = if (enabled) Color.White else Color(0xFF8E8E93),
        )
    }
}
