package ai.openmaic.mobile

import org.json.JSONArray
import org.json.JSONObject

/**
 * A quiz, as the classroom stores it.
 *
 * The web app draws these with `QuizView` (components/scene-renderers/quiz-view.tsx),
 * a five-phase React machine: cover → answering → submitting → grading →
 * review. The phone draws the same document with Compose, which is possible for
 * the same reason a slide is: a quiz is data, not markup. The questions, their
 * options, their answer keys and their explanations are all plain fields.
 *
 * What does *not* survive the port unchanged is grading. Two of the three
 * question kinds grade without a model — a choice question is a set comparison
 * against `answer` — but a short answer is scored by `POST /api/quiz-grade`,
 * which calls the classroom model. That call needs a configured provider and a
 * running local server, and a phone that has neither must still be able to open
 * the scene. So this model carries the *rule* and the renderer carries the
 * fallback; see [QuizQuestion.isShortAnswer] and `QuizScreen`'s grading step.
 */
data class Quiz(
    val questions: List<QuizQuestion>,
) {
    /** Points the whole quiz is worth; `points` defaults to 1 per question. */
    val totalPoints: Int get() = questions.sumOf { it.points }
}

/**
 * One question.
 *
 * `options` is empty for a short answer and non-empty for both choice kinds.
 * `answer` is the key as stored: either option values (`["A"]`, `["A","C"]`) or,
 * for a short answer, nothing — the grading service decides.
 */
data class QuizQuestion(
    val id: String,
    val type: QuizQuestionType,
    val question: String,
    val options: List<QuizOption>,
    val answer: List<String>,
    val analysis: String?,
    val points: Int,
) {
    val isShortAnswer: Boolean get() = type == QuizQuestionType.ShortAnswer

    /**
     * Resolve one stored answer-key entry to an option value.
     *
     * Mirrors `resolveAnswerKeyToValue` in lib/quiz/grading.ts: an entry that
     * exactly matches one option's `value` wins; otherwise one that exactly
     * matches one option's `label`; otherwise it is returned unchanged. Exact
     * and unique only — a fuzzy match here would grade an answer the web app
     * would have marked wrong.
     */
    fun resolveKey(entry: String): String {
        if (options.isEmpty()) return entry
        val byValue = options.filter { it.value == entry }
        if (byValue.size == 1) return byValue[0].value
        val byLabel = options.filter { it.label == entry }
        if (byLabel.size == 1) return byLabel[0].value
        return entry
    }

    /** The answer key, normalized through [resolveKey]. */
    val resolvedAnswer: List<String> get() = answer.map { resolveKey(it) }
}

data class QuizOption(
    /** Display text. */
    val label: String,
    /** Selection key: "A", "B", "C", "D". */
    val value: String,
)

enum class QuizQuestionType {
    Single,
    Multiple,
    ShortAnswer;

    companion object {
        fun parse(raw: String): QuizQuestionType = when (raw) {
            "multiple" -> Multiple
            "short_answer" -> ShortAnswer
            // An unknown kind is treated as single choice: it still has options
            // and a key, so it can be answered and graded, whereas demoting it
            // to a text box would throw away the options the document carries.
            else -> Single
        }
    }
}

/**
 * Parse `scene.content` for a quiz scene.
 *
 * Returns null when the payload is not a quiz or carries no usable questions —
 * the caller keeps routing the scene to the web surface rather than opening a
 * native screen with nothing on it. A question with no id is dropped for the
 * same reason a scene without one is: results are keyed by it.
 */
fun parseQuizContent(content: JSONObject?): Quiz? {
    if (content == null) return null
    if (content.optString("type") != "quiz") return null
    val array = content.optJSONArray("questions") ?: return null
    val questions = ArrayList<QuizQuestion>(array.length())
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        parseQuizQuestion(obj)?.let { questions.add(it) }
    }
    if (questions.isEmpty()) return null
    return Quiz(questions)
}

private fun parseQuizQuestion(obj: JSONObject): QuizQuestion? {
    val id = obj.optString("id")
    if (id.isEmpty()) return null
    val text = obj.optString("question")
    if (text.isEmpty()) return null

    val type = QuizQuestionType.parse(obj.optString("type"))
    val options = parseQuizOptions(obj.optJSONArray("options"), type)
    val answer = parseStringList(obj.optJSONArray("answer"))
    return QuizQuestion(
        id = id,
        type = type,
        question = text,
        options = options,
        answer = answer,
        analysis = obj.optString("analysis").ifEmpty { null },
        // `points` is optional and the web app treats a missing or nonsensical
        // value as one point; a zero would make the question worth nothing and
        // the score banner divide by a smaller total than the quiz really has.
        points = obj.optInt("points", 1).coerceAtLeast(1),
    )
}

/**
 * Options arrive as `{label, value}` objects from the generator, but older
 * documents and imports carry bare strings. Both are accepted; the string form
 * gets its value from its position (`A`, `B`, …) to match what the web renderer
 * uses when it has to derive one.
 */
private fun parseQuizOptions(array: JSONArray?, type: QuizQuestionType): List<QuizOption> {
    if (array == null || type == QuizQuestionType.ShortAnswer) return emptyList()
    val options = ArrayList<QuizOption>(array.length())
    for (i in 0 until array.length()) {
        val fallback = optionLetter(i)
        // `optJSONObject` first, then the string form: `opt(i)` returns an
        // `Object`, and matching on that would need a cast the reader has to
        // verify. Two typed accessors say the same thing without the cast.
        val asObject = array.optJSONObject(i)
        if (asObject != null) {
            val value = asObject.optString("value").ifEmpty { fallback }
            val label = asObject.optString("label").ifEmpty { value }
            options.add(QuizOption(label = label, value = value))
        } else {
            val raw = array.optString(i)
            if (raw.isNotEmpty()) options.add(QuizOption(label = raw, value = fallback))
        }
    }
    return options
}

internal fun parseStringList(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    val values = ArrayList<String>(array.length())
    for (i in 0 until array.length()) {
        val value = array.optString(i)
        if (value.isNotEmpty()) values.add(value)
    }
    return values
}

/**
 * `A`, `B`, … for an option's position.
 *
 * Written out instead of `'A' + index` because that expression is Char
 * arithmetic: it silently produces a Char up to 25 and wraps past that, and
 * the wrap is the kind of bug that only shows up on the one imported quiz with
 * 27 options.
 */
internal fun optionLetter(index: Int): String {
    if (index < 0) return ""
    val letter = ('A'.code + index).toChar()
    return if (letter in 'A'..'Z') letter.toString() else "#${index + 1}"
}

/**
 * Grade one choice question locally.
 *
 * The rule is the web app's (`gradeChoiceQuestions` in lib/quiz/grading.ts): a
 * question is correct when the set of picked values is exactly the set of
 * resolved key values, order-insensitive and length-equal. Anything looser —
 * "contains the right answer" — would mark a multiple-choice question with an
 * extra wrong pick as correct.
 */
fun gradeChoiceQuestion(question: QuizQuestion, picked: List<String>): QuizGrade {
    val key = question.resolvedAnswer
    val correct = key.isNotEmpty() &&
        picked.size == key.size &&
        picked.toSet() == key.toSet()
    return QuizGrade(
        questionId = question.id,
        correct = correct,
        earned = if (correct) question.points else 0,
        graded = true,
    )
}

/**
 * One question's outcome.
 *
 * `graded` is false only for a short answer that could not be scored because no
 * model is configured. Such a question is reported as unanswered-by-the-machine
 * rather than as wrong: silently awarding zero would tell a learner they got
 * something wrong that nobody ever read.
 */
data class QuizGrade(
    val questionId: String,
    val correct: Boolean?,
    val earned: Int,
    val graded: Boolean,
    val comment: String? = null,
)

/** A quiz's whole outcome, plus the arithmetic the report shows. */
data class QuizResult(
    val grades: List<QuizGrade>,
    val totalPoints: Int,
) {
    val earned: Int get() = grades.sumOf { it.earned }
    val correctCount: Int get() = grades.count { it.correct == true }
    val gradedCount: Int get() = grades.count { it.graded }
    val pendingCount: Int get() = grades.count { !it.graded }
}
