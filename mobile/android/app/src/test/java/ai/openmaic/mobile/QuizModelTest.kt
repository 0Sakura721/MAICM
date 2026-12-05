package ai.openmaic.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The quiz parser against the shapes a real course document takes.
 *
 * These run on the JVM, which is the point: this project's Kotlin is only ever
 * compiled by CI, so before this file nothing had ever *executed* the parser.
 * A green build proved it type-checked, not that a document with a missing
 * `answer` key produced a usable question.
 *
 * The inputs are the shapes the generator and the importer actually emit, plus
 * the malformed ones that must degrade rather than throw — a parse exception
 * here propagates out of `parseCourseDetail` and a course page shows nothing.
 */
class QuizModelTest {

    private fun content(vararg questionJson: String): JSONObject = JSONObject(
        """{"type":"quiz","questions":[${questionJson.joinToString(",")}]}""",
    )

    @Test
    fun `parses a single choice question with its key`() {
        val quiz = parseQuizContent(
            content(
                """
                {"id":"q1","type":"single","question":"Which is a fruit?",
                 "options":[{"label":"Apple","value":"A"},{"label":"Carrot","value":"B"}],
                 "answer":["A"],"points":2}
                """,
            ),
        )
        assertNotNull(quiz)
        val q = quiz!!.questions.single()
        assertEquals("q1", q.id)
        assertEquals(QuizQuestionType.Single, q.type)
        assertEquals(2, q.points)
        assertEquals(listOf("A", "B"), q.options.map { it.value })
        assertEquals(listOf("A"), q.answer)
        assertEquals(2, quiz.totalPoints)
    }

    @Test
    fun `parses a multiple choice question`() {
        val quiz = parseQuizContent(
            content(
                """
                {"id":"q2","type":"multiple","question":"Pick the primes",
                 "options":[{"label":"2","value":"A"},{"label":"3","value":"B"},{"label":"4","value":"C"}],
                 "answer":["A","B"]}
                """,
            ),
        )!!
        assertEquals(QuizQuestionType.Multiple, quiz.questions.single().type)
        assertEquals(listOf("A", "B"), quiz.questions.single().answer)
    }

    @Test
    fun `parses a short answer question, which has no options`() {
        val quiz = parseQuizContent(
            content("""{"id":"q3","type":"short_answer","question":"Explain gravity"}"""),
        )!!
        val q = quiz.questions.single()
        assertTrue(q.isShortAnswer)
        assertTrue(q.options.isEmpty())
        assertTrue(q.answer.isEmpty())
    }

    @Test
    fun `defaults points to one when the field is missing or zero`() {
        // A zero-point question would make the score banner divide by a smaller
        // total than the quiz really has, so the parser floors it at one.
        val missing = parseQuizContent(content("""{"id":"a","type":"single","question":"x","answer":["A"]}"""))!!
        assertEquals(1, missing.questions.single().points)
        val zero = parseQuizContent(
            content("""{"id":"b","type":"single","question":"y","answer":["A"],"points":0}"""),
        )!!
        assertEquals(1, zero.questions.single().points)
    }

    @Test
    fun `accepts options authored as bare strings`() {
        // Older documents and imports carry `["A. apple", "B. pear"]` instead of
        // objects. The position supplies the value, which is what the web
        // renderer does too.
        val quiz = parseQuizContent(
            content("""{"id":"q","type":"single","question":"?","options":["apple","pear"],"answer":["A"]}"""),
        )!!
        val q = quiz.questions.single()
        assertEquals(listOf("A", "B"), q.options.map { it.value })
        assertEquals(listOf("apple", "pear"), q.options.map { it.label })
    }

    @Test
    fun `drops a question with no id instead of throwing`() {
        // Results are keyed by question id; one without an id cannot be graded
        // or reported, so it is skipped rather than allowed to collide.
        val quiz = parseQuizContent(
            content(
                """{"type":"single","question":"no id","answer":["A"]}""",
                """{"id":"ok","type":"single","question":"has id","options":[{"label":"A","value":"A"}],"answer":["A"]}""",
            ),
        )!!
        assertEquals(1, quiz.questions.size)
        assertEquals("ok", quiz.questions.single().id)
    }

    @Test
    fun `returns null when there is nothing usable`() {
        // The caller keeps routing to the web surface in this case; a native
        // screen with no questions would be a dead end.
        assertNull(parseQuizContent(null))
        assertNull(parseQuizContent(JSONObject("""{"type":"slide"}""")))
        assertNull(parseQuizContent(JSONObject("""{"type":"quiz"}""")))
        assertNull(parseQuizContent(JSONObject("""{"type":"quiz","questions":[]}""")))
        assertNull(
            parseQuizContent(content("""{"type":"single","question":"no id"}""")),
        )
    }

    @Test
    fun `treats an unknown question type as single choice`() {
        // Demoting it to a text box would throw away the options the document
        // carries, and both kinds are graded the same way.
        val quiz = parseQuizContent(
            content(
                """{"id":"q","type":"matrix","question":"?","options":[{"label":"A","value":"A"}],"answer":["A"]}""",
            ),
        )!!
        assertEquals(QuizQuestionType.Single, quiz.questions.single().type)
    }

    @Test
    fun `resolves a key stored as an option label`() {
        val q = parseQuizContent(
            content(
                """{"id":"q","type":"single","question":"?",
                    "options":[{"label":"Alpha","value":"A"},{"label":"Beta","value":"B"}],
                    "answer":["Alpha"]}""",
            ),
        )!!.questions.single()
        assertEquals(listOf("A"), q.resolvedAnswer)
    }

    @Test
    fun `does not resolve an ambiguous label`() {
        // Two options share a label; picking one would be a guess, so the entry
        // falls through unchanged and grades as wrong on both sides.
        val q = parseQuizContent(
            content(
                """{"id":"q","type":"single","question":"?",
                    "options":[{"label":"Same","value":"A"},{"label":"Same","value":"B"}],
                    "answer":["Same"]}""",
            ),
        )!!.questions.single()
        assertEquals(listOf("Same"), q.resolvedAnswer)
    }

    @Test
    fun `grades a choice question by exact set equality`() {
        val q = parseQuizContent(
            content(
                """{"id":"q","type":"multiple","question":"?","points":3,
                    "options":[{"label":"A","value":"A"},{"label":"B","value":"B"},{"label":"C","value":"C"}],
                    "answer":["A","C"]}""",
            ),
        )!!.questions.single()

        // `QuizGrade.correct` is nullable — null means "not machine-graded",
        // which a choice question never is. Comparing against `true`/`false`
        // keeps that distinction visible instead of asserting it away.
        assertEquals(true, gradeChoiceQuestion(q, listOf("A", "C")).correct)
        assertEquals(true, gradeChoiceQuestion(q, listOf("C", "A")).correct)
        assertEquals(3, gradeChoiceQuestion(q, listOf("A", "C")).earned)

        // An extra pick is wrong, not "contains the answer".
        assertEquals(false, gradeChoiceQuestion(q, listOf("A", "B", "C")).correct)
        // A partial pick is wrong.
        assertEquals(false, gradeChoiceQuestion(q, listOf("A")).correct)
        // Nothing picked is wrong, even though the key is non-empty.
        assertEquals(false, gradeChoiceQuestion(q, emptyList()).correct)
        assertEquals(0, gradeChoiceQuestion(q, listOf("B")).earned)
    }

    @Test
    fun `grades an empty key as wrong rather than as everyone passing`() {
        val q = parseQuizContent(
            content("""{"id":"q","type":"single","question":"?","options":[{"label":"A","value":"A"}]}"""),
        )!!.questions.single()
        assertEquals(false, gradeChoiceQuestion(q, listOf("A")).correct)
        assertEquals(false, gradeChoiceQuestion(q, emptyList()).correct)
    }

    @Test
    fun `optionLetter past Z does not wrap into punctuation`() {
        // `'A' + 26` is '[' — a Char that would print as a bracket in a list of
        // options. Beyond the alphabet the label falls back to a number.
        assertEquals("A", optionLetter(0))
        assertEquals("Z", optionLetter(25))
        assertEquals("#27", optionLetter(26))
        assertEquals("", optionLetter(-1))
    }

    @Test
    fun `total points sums every question`() {
        val quiz = parseQuizContent(
            content(
                """{"id":"a","type":"single","question":"?","answer":["A"],"points":2}""",
                """{"id":"b","type":"single","question":"?","answer":["A"],"points":5}""",
                """{"id":"c","type":"short_answer","question":"?"}""",
            ),
        )!!
        assertEquals(8, quiz.totalPoints)
    }

    @Test
    fun `analysis survives when present and is null when absent`() {
        val withAnalysis = parseQuizContent(
            content(
                """{"id":"a","type":"single","question":"?","answer":["A"],"analysis":"because"}""",
            ),
        )!!.questions.single()
        assertEquals("because", withAnalysis.analysis)

        val without = parseQuizContent(
            content("""{"id":"b","type":"single","question":"?","answer":["A"]}"""),
        )!!.questions.single()
        assertNull(without.analysis)
    }
}
