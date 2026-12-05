package ai.openmaic.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The parsers against the course document that actually ships in the APK.
 *
 * Every other test in this directory uses a hand-written sample, which proves
 * the parser handles the shapes I thought of. This one reads
 * `src/main/assets/guide-course.json` — the 36 KB tour a fresh install opens
 * first, and the one a demo shows — so the code is measured against a real
 * export from the generator rather than against my idea of one.
 *
 * A failure here means the app's own first screen would fail to draw, which is
 * the single worst place for a parsing bug.
 */
class GuideCourseParsingTest {

    private val document: JSONObject by lazy {
        // JVM unit tests run with the module directory as the working directory,
        // so this is the same file `BuiltInCourse` reads off the device.
        val file = File("src/main/assets/guide-course.json")
        assertTrue(
            "guide-course.json must exist at ${file.absolutePath}; it is the app's own demo",
            file.isFile,
        )
        JSONObject(file.readText())
    }

    private fun scenes(): List<JSONObject> {
        val array = document.optJSONArray("scenes")
        assertNotNull("the document must carry a scenes array", array)
        return (0 until array!!.length()).mapNotNull { array.optJSONObject(it) }
    }

    @Test
    fun `the document has the stage metadata the shell displays`() {
        val stage = document.optJSONObject("stage")
        assertNotNull("the shell's title comes from stage.name", stage)
        val name = stage!!.optString("name")
        assertTrue("stage.name must not be blank", name.isNotBlank())
    }

    @Test
    fun `every scene is a slide`() {
        // The loader keeps only slides on purpose: the tour has to work with no
        // model and no network. If a quiz or interactive scene were added to the
        // asset, this test is where that decision gets noticed.
        val kinds = scenes().map { it.optString("type") }.toSet()
        assertEquals(setOf("slide"), kinds)
    }

    @Test
    fun `every slide parses, with its elements`() {
        val rows = scenes()
        assertTrue("the tour must have scenes", rows.isNotEmpty())
        for ((index, scene) in rows.withIndex()) {
            val title = scene.optString("title")
            val canvas = parseSlideContent(scene.optJSONObject("content"))
            assertNotNull("scene $index (\"$title\") must parse", canvas)
            assertTrue(
                "scene $index (\"$title\") parsed to zero elements — it would draw a blank page",
                canvas!!.elements.isNotEmpty(),
            )
        }
    }

    @Test
    fun `no element falls through to the unsupported placeholder`() {
        // The tour is the app's showcase. An `Unsupported` block in it would be
        // visible to every first-run user, so the shapes it contains must all be
        // ones this build draws.
        val unsupported = mutableListOf<String>()
        for (scene in scenes()) {
            val canvas = parseSlideContent(scene.optJSONObject("content")) ?: continue
            canvas.elements.filterIsInstance<SlideElement.Unsupported>().forEach {
                unsupported.add("${scene.optString("title")}: ${it.kind}")
            }
        }
        assertTrue("unsupported elements in the shipped tour: $unsupported", unsupported.isEmpty())
    }

    @Test
    fun `the document totals match what the generator produced`() {
        // Pinned deliberately: these are the numbers in the committed asset, so a
        // change here means either the asset was regenerated or the parser
        // started dropping elements. Both are worth knowing about.
        val canvases = scenes().mapNotNull { parseSlideContent(it.optJSONObject("content")) }
        assertEquals("five slides ship in the tour", 5, canvases.size)
        assertEquals(
            "80 elements in total across the tour",
            80,
            canvases.sumOf { it.elements.size },
        )
        // Each kind present, and none of them empty.
        val texts = canvases.sumOf { c -> c.elements.count { it is SlideElement.Text } }
        val shapes = canvases.sumOf { c -> c.elements.count { it is SlideElement.Shape } }
        val pictures = canvases.sumOf { c -> c.elements.count { it is SlideElement.Picture } }
        val lines = canvases.sumOf { c -> c.elements.count { it is SlideElement.Line } }
        assertEquals("text elements", 30, texts)
        assertEquals("shape elements", 45, shapes)
        assertEquals("picture elements", 4, pictures)
        assertEquals("line elements", 1, lines)
    }

    @Test
    fun `every slide uses the same viewport, so the player can scale once`() {
        val canvases = scenes().mapNotNull { parseSlideContent(it.optJSONObject("content")) }
        for (canvas in canvases) {
            assertEquals(1000f, canvas.viewportSize, 0.001f)
            assertEquals(0.5625f, canvas.viewportRatio, 0.0001f)
        }
    }

    @Test
    fun `text elements carry markup the html reader can handle`() {
        // `SlideHtml` parses these into paragraphs; an element with no `content`
        // at all would render an empty text box, which reads as a layout bug.
        // `parseSlideHtml` returns a non-null list, so the useful assertion is
        // that real markup actually produces paragraphs — a reader that returned
        // an empty list for every element would still compile and still pass a
        // null check.
        var inspected = 0
        for (scene in scenes()) {
            val canvas = parseSlideContent(scene.optJSONObject("content")) ?: continue
            for (text in canvas.elements.filterIsInstance<SlideElement.Text>()) {
                inspected++
                assertTrue(
                    "a text element in \"${scene.optString("title")}\" has no content",
                    text.html.isNotBlank(),
                )
                val paragraphs = parseSlideHtml(text.html)
                assertTrue(
                    "the html reader produced no paragraph for: ${text.html.take(60)}",
                    paragraphs.isNotEmpty(),
                )
                assertTrue(
                    "a paragraph has no text: ${text.html.take(60)}",
                    paragraphs.any { it.text.isNotBlank() },
                )
            }
        }
        assertEquals("all 30 text elements were inspected", 30, inspected)
    }

    @Test
    fun `pictures reference the local guide course assets`() {
        // The tour's images are served by the on-device server from
        // `/guide-course/img/*`. A remote URL here would break the "no network"
        // promise the tour exists to demonstrate.
        var pictures = 0
        for (scene in scenes()) {
            val canvas = parseSlideContent(scene.optJSONObject("content")) ?: continue
            for (picture in canvas.elements.filterIsInstance<SlideElement.Picture>()) {
                pictures++
                assertTrue(
                    "picture in \"${scene.optString("title")}\" points off-device: ${picture.src}",
                    picture.src.startsWith("/guide-course/"),
                )
            }
        }
        assertEquals("the tour ships four pictures", 4, pictures)
    }

    @Test
    fun `scene ids and orders are unique and complete`() {
        val rows = scenes()
        val ids = rows.map { it.optString("id") }
        assertEquals("scene ids must be unique", ids.size, ids.toSet().size)
        val orders = rows.map { it.optInt("order") }
        assertEquals("orders must be unique", orders.size, orders.toSet().size)
        // The player's "3 / 5" counter is derived from the sorted list, so a gap
        // would make it disagree with the scene it is showing.
        assertEquals("orders must be 1..n", (1..rows.size).toList(), orders.sorted())
    }

    @Test
    fun `the document carries no upstream brand left over`() {
        // The tour is a course document exported by the app, and it was imported
        // from upstream — so it arrived carrying "OpenMAIC" in its stage
        // description, its first scene's title and that scene's headline text.
        // Those are the first words a new user reads, on a product called MAICM.
        //
        // Re-exporting the tour would bring the old name back, which is why this
        // is a test rather than a one-time edit. The brand lives in
        // `lib/brand/brand-config.ts` on the web side; a course document has no
        // way to reference it, so the check has to be textual.
        val raw = File("src/main/assets/guide-course.json").readText()
        val occurrences = Regex("OpenMAIC").findAll(raw).count()
        assertEquals(
            "the shipped tour still says OpenMAIC $occurrences time(s); " +
                "the first screen a new user reads must say MAICM",
            0,
            occurrences,
        )
    }

    @Test
    fun `the first scene's title is what the course library shows`() {
        // Pinned because it is the one string in this document that a
        // screenshot of the app will contain.
        val first = scenes().minByOrNull { it.optInt("order") }
        assertNotNull("the tour must have a first scene", first)
        assertEquals("MAICM 是什么", first!!.optString("title"))
    }
}
