package ai.openmaic.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The learning report's arithmetic.
 *
 * Split from the store precisely so it can run here: `LearningProgress` needs
 * `SharedPreferences`, but the numbers the report shows are a pure function of
 * the record and the scene list. That is also the half where a mistake is
 * visible to a learner — a report that says "5 / 4 个场景" is worse than no
 * report.
 */
class CourseProgressTest {

    private fun scene(
        id: String,
        index: Int = 1,
        quiz: Quiz? = null,
        slide: SlideCanvas? = null,
    ) = SceneRow(
        id = id,
        title = "Scene $id",
        index = index,
        kind = if (quiz != null) "quiz" else "slide",
        slide = slide,
        quiz = quiz,
    )

    private fun quizWithPoints(vararg points: Int): Quiz = Quiz(
        points.mapIndexed { i, p ->
            QuizQuestion(
                id = "q$i",
                type = QuizQuestionType.Single,
                question = "?",
                options = listOf(QuizOption("A", "A")),
                answer = listOf("A"),
                analysis = null,
                points = p,
            )
        },
    )

    @Test
    fun `counts visited scenes against the real total`() {
        val scenes = listOf(scene("a"), scene("b", 2), scene("c", 3))
        val progress = computeProgress(visitedIds = setOf("a", "b"), scores = emptyMap(), scenes = scenes)
        assertEquals(2, progress.visited)
        assertEquals(3, progress.sceneCount)
        assertEquals(2f / 3f, progress.fraction, 0.0001f)
        assertFalse(progress.isComplete)
    }

    @Test
    fun `complete when every scene has been opened`() {
        val scenes = listOf(scene("a"), scene("b", 2))
        val progress = computeProgress(visitedIds = setOf("a", "b"), scores = emptyMap(), scenes = scenes)
        assertTrue(progress.isComplete)
        assertEquals(1f, progress.fraction, 0.0001f)
    }

    @Test
    fun `an empty course is not complete`() {
        // 0 / 0 must not read as 100%: `isComplete` guards on a positive count.
        val progress = computeProgress(visitedIds = emptySet(), scores = emptyMap(), scenes = emptyList())
        assertEquals(0f, progress.fraction, 0.0001f)
        assertFalse(progress.isComplete)
        assertNull(progress.quizPercent)
    }

    @Test
    fun `a record mentioning unknown scenes cannot exceed the total`() {
        // A course that lost a scene after the record was written would otherwise
        // report "3 / 2 个场景".
        val scenes = listOf(scene("a"), scene("b", 2))
        val progress = computeProgress(
            visitedIds = setOf("a", "b", "gone"),
            scores = emptyMap(),
            scenes = scenes,
        )
        assertEquals(2, progress.visited)
        assertEquals(2, progress.sceneCount)
        assertEquals(1f, progress.fraction, 0.0001f)
    }

    @Test
    fun `quiz points add up across quiz scenes only`() {
        val scenes = listOf(
            scene("s1"),
            scene("q1", 2, quiz = quizWithPoints(1, 1)),
            scene("q2", 3, quiz = quizWithPoints(2)),
        )
        val progress = computeProgress(
            visitedIds = setOf("s1", "q1", "q2"),
            scores = mapOf("q1" to (2 to 2), "q2" to (1 to 2)),
            scenes = scenes,
        )
        assertEquals(3, progress.quizEarned)
        assertEquals(4, progress.quizTotal)
        assertEquals(75, progress.quizPercent)
    }

    @Test
    fun `a quiz with no recorded score is left out of the total`() {
        // The denominator follows what was actually marked; an unattempted quiz
        // must not drag the percentage down.
        val scenes = listOf(
            scene("q1", 1, quiz = quizWithPoints(1)),
            scene("q2", 2, quiz = quizWithPoints(1)),
        )
        val progress = computeProgress(
            visitedIds = setOf("q1"),
            scores = mapOf("q1" to (1 to 1)),
            scenes = scenes,
        )
        assertEquals(1, progress.quizEarned)
        assertEquals(1, progress.quizTotal)
        assertEquals(100, progress.quizPercent)
    }

    @Test
    fun `no quiz at all leaves the percentage null rather than zero`() {
        // The report prints "—" for null and "0%" for zero; a course without
        // quizzes has no score to be zero about.
        val progress = computeProgress(
            visitedIds = setOf("a"),
            scores = emptyMap(),
            scenes = listOf(scene("a")),
        )
        assertEquals(0, progress.quizTotal)
        assertNull(progress.quizPercent)
    }

    @Test
    fun `a perfect score is 100 percent`() {
        val scenes = listOf(scene("q", 1, quiz = quizWithPoints(3)))
        val progress = computeProgress(
            visitedIds = setOf("q"),
            scores = mapOf("q" to (3 to 3)),
            scenes = scenes,
        )
        assertEquals(100, progress.quizPercent)
    }

    @Test
    fun `fraction is clamped to one even if the record is inconsistent`() {
        // Defence in depth: the count cannot exceed the list length, but the
        // fraction feeds a `fillMaxWidth`, which would draw outside its parent
        // if it ever did.
        val progress = CourseProgress(visited = 9, sceneCount = 4, quizEarned = 0, quizTotal = 0)
        assertEquals(1f, progress.fraction, 0.0001f)
    }

    @Test
    fun `clearing a course finds the visited key and every quiz key`() {
        // The bug this pins: the visited key is `visited:<id>` with no trailing
        // separator, so a prefix match on `"visited:<id>:"` matched nothing and
        // "clear progress" left the progress line untouched.
        val restored = setOf(
            visitedKey("stage-1"),
            quizEarnedKey("stage-1", "scene-a"),
            quizTotalKey("stage-1", "scene-a"),
        )
        val found = keysForCourse("stage-1", restored).toSet()
        assertEquals(restored, found)
    }

    @Test
    fun `clearing one course leaves another course alone`() {
        val keys = setOf(
            visitedKey("stage-1"),
            quizEarnedKey("stage-1", "s"),
            visitedKey("stage-2"),
            quizTotalKey("stage-2", "s"),
            // A course id that merely starts with another's: prefix matching
            // without a separator would sweep this one up too.
            visitedKey("stage-10"),
        )
        val found = keysForCourse("stage-1", keys).toSet()
        assertEquals(
            setOf(visitedKey("stage-1"), quizEarnedKey("stage-1", "s")),
            found,
        )
    }

    @Test
    fun `key shapes are the ones the writer uses`() {
        // Pinned literally: `clear` and the writers share these, and a silent
        // change to either would break the other without a compile error.
        assertEquals("visited:stage-1", visitedKey("stage-1"))
        assertEquals("quiz:stage-1:scene-a:earned", quizEarnedKey("stage-1", "scene-a"))
        assertEquals("quiz:stage-1:scene-a:total", quizTotalKey("stage-1", "scene-a"))
    }
}
