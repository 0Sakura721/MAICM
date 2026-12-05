package ai.openmaic.mobile

import android.content.Context
import org.json.JSONObject

/**
 * The course that ships inside the APK.
 *
 * It exists so the app can be shown without a configured model, a network or a
 * second of waiting: the demo *is* the product's own guided tour, rendered by
 * the same native player as any other slide.
 *
 * Only slide scenes are kept. The bundled file has slide scenes only, and this
 * loader enforces that rather than trusting it: the tour's whole reason to
 * exist is to be demonstrable on a fresh install — no model, no network — so a
 * scene whose rendering needed either would turn the demo's last page into a
 * dead end. A quiz is the case that matters: the native quiz screen grades
 * choice questions locally, but a short answer is scored by the classroom model
 * through `POST /api/quiz-grade`.
 */
data class BuiltInCourse(
    val title: String,
    val scenes: List<SceneRow>,
)

fun loadBuiltInCourse(context: Context): BuiltInCourse? = runCatching {
    val json = context.assets.open("guide-course.json").bufferedReader().use { it.readText() }
    val root = JSONObject(json)
    val name = root.optJSONObject("stage")?.optString("name").orEmpty().ifEmpty { "导览课" }
    val array = root.optJSONArray("scenes") ?: return@runCatching null

    val scenes = mutableListOf<SceneRow>()
    for (index in 0 until array.length()) {
        val scene = array.optJSONObject(index) ?: continue
        if (scene.optString("type") != "slide") continue
        val slide = parseSlideContent(scene.optJSONObject("content")) ?: continue
        scenes.add(
            SceneRow(
                id = scene.optString("id"),
                title = scene.optString("title").ifEmpty { "未命名场景" },
                // Renumbered: the scenes removed above would otherwise leave
                // gaps in the player's "3 / 5" counter.
                index = scenes.size + 1,
                kind = "slide",
                slide = slide,
                quiz = null,
            ),
        )
    }
    if (scenes.isEmpty()) null else BuiltInCourse(name, scenes)
}.getOrNull()
