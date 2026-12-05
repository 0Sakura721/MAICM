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
 * Only slide scenes are kept. The original tour also has an interactive scene
 * and a quiz — both of which route to the web surface, and there is no web
 * copy of a course that was never written to the database. Dropping them
 * leaves a demo with no dead ends, which matters more here than completeness.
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
            ),
        )
    }
    if (scenes.isEmpty()) null else BuiltInCourse(name, scenes)
}.getOrNull()
