package ai.openmaic.mobile

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The screens as they run, not as they compile.
 *
 * Each test here asks a question a parser test cannot: does the composition
 * survive this input, and does a tap actually change the state the next screen
 * reads. The failures these catch are the ones that ship — a blank title that
 * throws inside `Text`, a report that divides by zero on an empty course, a
 * play/pause button that flips a flag the engine never sees.
 *
 * `w480dp-h1600dp` rather than the default Robolectric screen: both screens
 * scroll, and a node below the fold is "exists but is not displayed" to
 * `assertIsDisplayed`. The assertion that matters is whether the composition
 * produced the node at all, so the window is made tall enough that scrolling
 * never enters the picture. Asserting `assertExists` everywhere instead would
 * hide a real layout bug that pushed a title off screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1600dp")
class ScreenRenderTest {

    @get:Rule
    val compose = createComposeRule()

    private fun sceneRow(
        id: String,
        index: Int = 1,
        title: String = "场景 $id",
        quiz: Quiz? = null,
    ) = SceneRow(
        id = id,
        title = title,
        index = index,
        kind = if (quiz != null) "quiz" else "slide",
        slide = null,
        quiz = quiz,
    )

    private fun quizOf(vararg questions: QuizQuestion) = Quiz(questions.toList())

    private fun singleChoice(
        id: String = "q1",
        points: Int = 1,
        answer: String = "A",
        options: Int = 3,
    ) = QuizQuestion(
        id = id,
        type = QuizQuestionType.Single,
        question = "第 $id 题",
        options = (0 until options).map {
            QuizOption(label = "选项 $it", value = ('A' + it).toString())
        },
        answer = listOf(answer),
        analysis = null,
        points = points,
    )

    // ── the report ──────────────────────────────────────────────────────────

    @Test
    fun `the report renders a course with no scenes`() {
        // The empty course is the case where `fraction` divides by `sceneCount`.
        // It returns 0 by design; this proves the screen agrees instead of
        // drawing a ring from a division that never happened.
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                LearningReportScreen(
                    courseTitle = "空课程",
                    scenes = emptyList(),
                    progress = CourseProgress(0, 0, 0, 0),
                    visitedSceneIds = emptySet(),
                    quizScores = emptyMap(),
                    onBack = {},
                    onClear = {},
                )
            }
        }
        compose.onNodeWithText("空课程").assertIsDisplayed()
        compose.onNodeWithText("这门课还没有场景。").assertIsDisplayed()
        // Nothing to clear, so the action is not offered at all.
        compose.onAllNodesWithText("清除这门课的学习记录").assertCountEquals(0)
    }

    @Test
    fun `the report shows the score and the per-scene breakdown`() {
        val scenes = listOf(sceneRow("a", 1), sceneRow("b", 2, quiz = quizOf(singleChoice())))
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                LearningReportScreen(
                    courseTitle = "测验课",
                    scenes = scenes,
                    progress = CourseProgress(2, 2, 1, 1),
                    visitedSceneIds = setOf("a", "b"),
                    quizScores = mapOf("b" to (1 to 1)),
                    onBack = {},
                    onClear = {},
                )
            }
        }
        compose.onNodeWithText("这门课看完了").assertIsDisplayed()
        // `100%` appears twice on a finished course — once inside the progress
        // ring, once as the quiz score — so the query has to expect a
        // collection rather than a single node.
        compose.onAllNodesWithText("100%").onFirst().assertIsDisplayed()
        compose.onNodeWithText("1 / 1 分").assertIsDisplayed()
    }

    @Test
    fun `clearing asks first, and only then reports`() {
        // The action erases the record with no undo. The first tap must not
        // reach `onClear`; this is the assertion that keeps that true.
        var cleared = 0
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                LearningReportScreen(
                    courseTitle = "课",
                    scenes = listOf(sceneRow("a")),
                    progress = CourseProgress(1, 1, 0, 0),
                    visitedSceneIds = setOf("a"),
                    quizScores = emptyMap(),
                    onBack = {},
                    onClear = { cleared++ },
                )
            }
        }

        compose.onNodeWithText("清除这门课的学习记录").performClick()
        assertEquals("the first tap must only ask", 0, cleared)
        compose.onNodeWithText("确认清除").assertIsDisplayed()

        compose.onNodeWithText("确认清除").performClick()
        assertEquals("the second tap is the one that erases", 1, cleared)
    }

    @Test
    fun `cancelling the confirmation leaves the record alone`() {
        var cleared = 0
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                LearningReportScreen(
                    courseTitle = "课",
                    scenes = listOf(sceneRow("a")),
                    progress = CourseProgress(1, 1, 0, 0),
                    visitedSceneIds = setOf("a"),
                    quizScores = emptyMap(),
                    onBack = {},
                    onClear = { cleared++ },
                )
            }
        }
        compose.onNodeWithText("清除这门课的学习记录").performClick()
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, cleared)
        // Back to the resting state: the destructive action is offered again.
        compose.onNodeWithText("清除这门课的学习记录").assertIsDisplayed()
    }

    // ── the quiz ────────────────────────────────────────────────────────────

    @Test
    fun `a quiz opens on its cover, with the question count and total`() {
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                QuizScreen(
                    quiz = quizOf(singleChoice("q1", 2), singleChoice("q2", 3)),
                )
            }
        }
        compose.onNodeWithText("随堂测验").assertIsDisplayed()
        compose.onNodeWithText("2 道题 · 共 5 分").assertIsDisplayed()
        // The form is not on screen yet.
        assertEquals(0, compose.onAllNodesWithText("作答中").fetchSemanticsNodes().size)
    }

    @Test
    fun `picking an option updates the answered counter`() {
        // One question, not two: with two the label "选项 0" appears twice and the
        // test has to pick a node by index, which makes a failure ambiguous
        // between "the second question did not render" and "the counter did not
        // move".
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                QuizScreen(quiz = quizOf(singleChoice("q1")))
            }
        }
        compose.onNodeWithText("开始作答").performClick()
        compose.onNodeWithText("0 / 1").assertIsDisplayed()

        // The label sits inside a clickable row; the tap reaches the handler.
        compose.onAllNodesWithText("选项 0").onFirst().performClick()
        compose.onNodeWithText("1 / 1").assertIsDisplayed()
    }

    @Test
    fun `submitting grades the answers and reports the score`() {
        // The whole point of the native quiz: the grade is computed here, and
        // the callback carries it to the report.
        var reported: QuizResult? = null
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                QuizScreen(
                    quiz = quizOf(singleChoice("q1", 4)),
                    onGraded = { reported = it },
                )
            }
        }
        compose.onNodeWithText("开始作答").performClick()
        compose.onAllNodesWithText("选项 0").onFirst().performClick()
        compose.onNodeWithText("交卷").performClick()

        assertTrue("grading must report a result", reported != null)
        assertEquals(4, reported!!.earned)
        assertEquals(4, reported!!.totalPoints)
        // And the screen moved to the report.
        compose.onNodeWithText("测验报告").assertIsDisplayed()
    }

    @Test
    fun `a wrong answer scores zero and the report says so`() {
        var reported: QuizResult? = null
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                QuizScreen(
                    quiz = quizOf(singleChoice("q1", answer = "A")),
                    onGraded = { reported = it },
                )
            }
        }
        compose.onNodeWithText("开始作答").performClick()
        // The last option is not the key.
        compose.onAllNodesWithText("选项 2").onFirst().performClick()
        compose.onNodeWithText("交卷").performClick()

        assertEquals(0, reported!!.earned)
        compose.onNodeWithText("答错").assertIsDisplayed()
        // The key is shown, which is what a reviewed quiz is for.
        compose.onNodeWithText("正确答案").assertIsDisplayed()
    }

    @Test
    fun `a short answer is left ungraded rather than marked wrong`() {
        // The design decision this whole feature turns on: a question nobody
        // read must not be scored zero.
        var reported: QuizResult? = null
        val shortAnswer = QuizQuestion(
            id = "s1",
            type = QuizQuestionType.ShortAnswer,
            question = "解释一下",
            options = emptyList(),
            answer = emptyList(),
            analysis = null,
            points = 5,
        )
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                QuizScreen(quiz = quizOf(shortAnswer), onGraded = { reported = it })
            }
        }
        compose.onNodeWithText("开始作答").performClick()
        // Type an answer so the question counts as answered and submit enables.
        // `performTextInput` needs the field focused first; on a real device the
        // tap does that, and the test has to do it explicitly.
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput("我的回答")
        compose.onNodeWithText("交卷").performClick()

        val result = reported!!
        assertEquals("a short answer earns nothing", 0, result.earned)
        assertEquals("and is worth nothing, so the banner divides by zero", 0, result.totalPoints)
        assertEquals("but it is not marked wrong", 1, result.pendingCount)
        // The banner says how many are waiting. "全部待批改" is the wording when
        // *every* question is pending, which is a different case from this one:
        // here it has one pending and no score, so it reads "1 题待批改".
        compose.onNodeWithText("测验报告").assertIsDisplayed()
        compose.onNodeWithText("1 题待批改").assertIsDisplayed()
        // And no score line, because there is nothing to score: the "0 / 0" that
        // would be arithmetically correct is exactly what this design avoids.
        compose.onAllNodesWithText("0 / 0").assertCountEquals(0)
    }
}
