package ai.openmaic.mobile

import android.content.Context

/**
 * What this device remembers about a learner's progress through one course.
 *
 * Stored next to the app's other switches, in `SharedPreferences`, rather than in
 * the course document: the document belongs to the server (or, for the bundled
 * tour, to the APK), and writing progress into it would mean the record of
 * "what I have seen" lived in the thing being seen. Progress is per device and
 * per install, which is exactly what a preferences file is.
 *
 * Deliberately small: which scenes were opened, and the best result of each quiz
 * scene. That is everything the course page's progress line and the learning
 * report need — and anything more would be a claim this app cannot back up.
 */
internal class LearningProgress(context: Context) {

    private val prefs =
        context.getSharedPreferences("maicm.progress", Context.MODE_PRIVATE)

    /** Scenes of a course that have been opened, keyed by course id. */
    fun visitedScenes(courseId: String): Set<String> =
        prefs.getStringSet(keyVisited(courseId), emptySet())?.toSet() ?: emptySet()

    /**
     * Record that a scene was opened.
     *
     * `StringSet` from `getStringSet` must not be mutated in place — the
     * platform may hand back the same instance it stored — so this copies,
     * adds, and writes the copy back.
     */
    fun markVisited(courseId: String, sceneId: String) {
        val current = visitedScenes(courseId)
        if (current.contains(sceneId)) return
        prefs.edit().putStringSet(keyVisited(courseId), current + sceneId).apply()
    }

    /**
     * The best score a quiz scene has been given, as `earned/total`.
     *
     * Best, not latest: a learner who retries a quiz to check their understanding
     * should not watch their report get worse for it. A retry that scores lower
     * keeps the earlier score, which is also how the web app's own completion
     * summary treats an already-reviewed page.
     */
    fun quizScore(courseId: String, sceneId: String): Pair<Int, Int>? {
        val earned = prefs.getInt(keyQuizEarned(courseId, sceneId), -1)
        val total = prefs.getInt(keyQuizTotal(courseId, sceneId), -1)
        return if (earned >= 0 && total > 0) earned to total else null
    }

    fun recordQuizScore(courseId: String, sceneId: String, earned: Int, total: Int) {
        if (total <= 0) return
        val previous = quizScore(courseId, sceneId)
        // Compare by ratio, not by points: a quiz could be re-taken after the
        // course was edited and no longer be worth the same total.
        val better = previous == null ||
            earned.toFloat() / total > previous.first.toFloat() / previous.second
        if (!better) return
        prefs.edit()
            .putInt(keyQuizEarned(courseId, sceneId), earned)
            .putInt(keyQuizTotal(courseId, sceneId), total)
            .apply()
    }

    /** Forget one course's progress (offered from the report screen). */
    /**
     * Forget one course's progress.
     *
     * The visited key is `visited:<courseId>` with no trailing separator, and
     * the quiz keys are `quiz:<courseId>:<sceneId>:<field>`. Matching
     * `"visited:$courseId:"` — with a colon — never hit the first one, so the
     * visited set survived "clear" and the progress line kept its old value.
     * [keysForCourse] is the single place that decides this, and it is tested.
     */
    fun clear(courseId: String) {
        val editor = prefs.edit()
        keysForCourse(courseId, prefs.all.keys).forEach { editor.remove(it) }
        editor.apply()
    }

    // Delegates to the shared definitions in this file: two spellings of the
    // same key is how `clear` and the writers drifted apart the first time.
    private fun keyVisited(courseId: String) = visitedKey(courseId)
    private fun keyQuizEarned(courseId: String, sceneId: String) = quizEarnedKey(courseId, sceneId)
    private fun keyQuizTotal(courseId: String, sceneId: String) = quizTotalKey(courseId, sceneId)
}

/**
 * A course's progress, reduced to the three numbers the UI shows.
 *
 * Computed from [LearningProgress] plus the course's own scene list, so a course
 * that gained scenes since it was last opened shows the new total rather than a
 * stale one.
 */
internal data class CourseProgress(
    val visited: Int,
    val sceneCount: Int,
    /** Points earned and available across every quiz scene that has a score. */
    val quizEarned: Int,
    val quizTotal: Int,
) {
    val fraction: Float
        get() = if (sceneCount <= 0) 0f else (visited.toFloat() / sceneCount).coerceIn(0f, 1f)

    val isComplete: Boolean get() = sceneCount > 0 && visited >= sceneCount

    val quizPercent: Int?
        get() = if (quizTotal <= 0) null else Math.round(quizEarned.toFloat() / quizTotal * 100)
}

/** Fold the stored progress and the scene list into [CourseProgress]. */
internal fun computeProgress(
    progress: LearningProgress,
    courseId: String,
    scenes: List<SceneRow>,
): CourseProgress = computeProgress(
    visitedIds = progress.visitedScenes(courseId),
    scores = scenes
        .filter { it.quiz != null }
        .mapNotNull { scene -> progress.quizScore(courseId, scene.id)?.let { scene.id to it } }
        .toMap(),
    scenes = scenes,
)

/**
 * The arithmetic, without the store.
 *
 * Split out so it can be tested without a `Context`: `LearningProgress` needs
 * `SharedPreferences`, which on a plain JVM unit test is a mock or nothing at
 * all. This half is a pure function of the scene list and the record, and it is
 * the half where a mistake would be visible in the report.
 */
internal fun computeProgress(
    visitedIds: Set<String>,
    scores: Map<String, Pair<Int, Int>>,
    scenes: List<SceneRow>,
): CourseProgress {
    // Count only scenes that are actually in the course: a record from a course
    // that has since lost a scene must not push the count above the total.
    val visited = scenes.count { it.id in visitedIds }
    var earned = 0
    var total = 0
    for (scene in scenes) {
        if (scene.quiz == null) continue
        val score = scores[scene.id] ?: continue
        earned += score.first
        total += score.second
    }
    return CourseProgress(
        visited = visited,
        sceneCount = scenes.size,
        quizEarned = earned,
        quizTotal = total,
    )
}

/** The preference key holding a course's visited-scene set. */
internal fun visitedKey(courseId: String): String = "visited:$courseId"

/** The preference key holding one scene's best earned points. */
internal fun quizEarnedKey(courseId: String, sceneId: String): String =
    "quiz:$courseId:$sceneId:earned"

/** The preference key holding one scene's best available points. */
internal fun quizTotalKey(courseId: String, sceneId: String): String =
    "quiz:$courseId:$sceneId:total"

/**
 * Which stored keys belong to one course.
 *
 * Split out from [LearningProgress.clear] so it can be tested without
 * `SharedPreferences` — and it needs a test, because the shape of these keys is
 * exactly where the first version was wrong: the visited key has no trailing
 * separator (`visited:<id>`), so a prefix match on `"visited:<id>:"` silently
 * matched nothing and "clear progress" left the progress line untouched.
 *
 * Two shapes, two rules: an exact key, and a prefix *with* its separator.
 */
internal fun keysForCourse(courseId: String, allKeys: Set<String>): List<String> {
    val visited = visitedKey(courseId)
    val quizPrefix = "quiz:$courseId:"
    return allKeys.filter { it == visited || it.startsWith(quizPrefix) }
}
