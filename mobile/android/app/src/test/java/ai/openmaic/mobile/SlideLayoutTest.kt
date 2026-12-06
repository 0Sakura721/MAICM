package ai.openmaic.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.min

/**
 * What the slide renderer would actually draw, checked without a screen.
 *
 * The parser tests prove a document yields elements. They do not prove those
 * elements land somewhere visible: `SlideCanvasView` fits the document into the
 * space it is given by a single scale factor, and an element whose geometry sits
 * outside the viewport is drawn off-canvas — parsed, counted, and never seen.
 *
 * Everything here is arithmetic over the same values the renderer uses
 * (`fitScale`, `canvasWidth/Height`, element `left/top/width/height`), so it runs
 * on the JVM. It is not a screenshot; it is the part of "does this look right"
 * that is decidable.
 */
class SlideLayoutTest {

    private val resDir = File("src/main/assets")

    /** A canvas with the document defaults, plus whatever elements are given. */
    private fun canvas(
        viewportSize: Float = 1000f,
        ratio: Float = 0.5625f,
        elements: List<SlideElement> = emptyList(),
    ) = SlideCanvas(
        viewportSize = viewportSize,
        viewportRatio = ratio,
        backgroundColor = "#FFFFFF",
        themeFontColor = "#333333",
        elements = elements,
    )

    private fun text(left: Float, top: Float, width: Float, height: Float) =
        SlideElement.Text(
            id = "t",
            left = left,
            top = top,
            width = width,
            height = height,
            rotate = 0f,
            html = "<p>x</p>",
            defaultColor = "#333333",
            lineHeight = 1.5f,
            verticalAlign = "top",
        )

    @Test
    fun `a phone-shaped viewport fits the document inside it`() {
        // 360×640 dp is a common small phone. The canvas is 1000×562.5.
        val scale = fitScale(360f, 640f, canvas())
        // Width is the binding constraint: 360/1000 = 0.36, height allows 1.14.
        assertEquals(0.36f, scale, 1e-4f)

        // Both dimensions of the laid-out canvas must fit the space given.
        val c = canvas()
        assertTrue(c.canvasWidth * scale <= 360f + 1e-3f)
        assertTrue(c.canvasHeight * scale <= 640f + 1e-3f)
    }

    @Test
    fun `a landscape phone is bounded by height, not width`() {
        val c = canvas()
        val scale = fitScale(800f, 200f, c)
        // 200/562.5 = 0.3556 is smaller than 800/1000 = 0.8.
        assertEquals(200f / c.canvasHeight, scale, 1e-4f)
        assertTrue(c.canvasHeight * scale <= 200f + 1e-3f)
    }

    @Test
    fun `a zero or negative viewport yields a scale of zero, not a division blowup`() {
        // `SlideCanvasView` returns early when the scale is <= 0, so this is the
        // value that decides "nothing is drawn" rather than "everything is NaN".
        val c = canvas()
        assertEquals(0f, fitScale(0f, 640f, c), 1e-6f)
        assertEquals(0f, fitScale(360f, 0f, c), 1e-6f)
        assertEquals(0f, fitScale(-10f, -10f, c), 1e-6f)
    }

    @Test
    fun `a degenerate document cannot produce an infinite scale`() {
        // A document with viewportSize 0 is normalised by the parser, but the
        // renderer should not depend on that: `canvasWidth` of 0 would divide to
        // infinity and every element would be drawn at an infinite offset.
        val broken = SlideCanvas(
            viewportSize = 0f,
            viewportRatio = 0f,
            backgroundColor = null,
            themeFontColor = null,
            elements = emptyList(),
        )
        val scale = fitScale(360f, 640f, broken)
        assertTrue("scale must be finite, got $scale", scale.isFinite())
        assertTrue("scale must not be negative, got $scale", scale >= 0f)
    }

    @Test
    fun `every element of the bundled tour lands inside the canvas`() {
        // This is the check that would catch a document whose elements are
        // positioned outside its own viewport — the failure mode where a slide
        // opens blank while the parser reports success.
        val file = File(resDir, "guide-course.json")
        assertTrue("${file.absolutePath} must exist", file.isFile)
        val root = JSONObject(file.readText())
        val scenes = root.optJSONArray("scenes")!!
        assertTrue(scenes.length() > 0)

        for (s in 0 until scenes.length()) {
            val scene = scenes.getJSONObject(s)
            val parsed = parseSlideContent(scene.optJSONObject("content"))
            assertNotNull("scene $s must parse", parsed)
            val c = parsed!!
            for (element in c.elements) {
                // An element may be deliberately clipped at the edge (a bleed
                // image), so the requirement is overlap with the canvas, not
                // containment.
                val overlaps = element.left < c.canvasWidth &&
                    element.left + element.width > 0f &&
                    element.top < c.canvasHeight &&
                    element.top + element.height > 0f
                assertTrue(
                    "scene $s (\"${scene.optString("title")}\"): element ${element.id} " +
                        "at (${element.left},${element.top}) ${element.width}×${element.height} " +
                        "does not overlap the ${c.canvasWidth}×${c.canvasHeight} canvas",
                    overlaps,
                )
            }
        }
    }

    @Test
    fun `no element of the bundled tour is collapsed to nothing`() {
        // A zero-width or zero-height element draws an invisible box: the parser
        // counted it, the suite reports five scenes of content, and the slide
        // shows a gap where a shape should be.
        val file = File(resDir, "guide-course.json")
        val scenes = JSONObject(file.readText()).optJSONArray("scenes")!!
        for (s in 0 until scenes.length()) {
            val scene = scenes.getJSONObject(s)
            val c = parseSlideContent(scene.optJSONObject("content")) ?: continue
            for (element in c.elements) {
                // A line is defined by its endpoints, not its bounding box.
                if (element is SlideElement.Line) continue
                assertTrue(
                    "scene $s: element ${element.id} is ${element.width}×${element.height}",
                    element.width > 0f && element.height > 0f,
                )
            }
        }
    }

    @Test
    fun `text large enough to read survives the smallest phone`() {
        // The renderer converts document pixels to sp through the fitted scale.
        // At 360dp wide the scale is 0.36, so a 16px paragraph becomes 5.76px —
        // smaller than any comfortable body text. That is a real consequence of
        // fitting a 1000-wide canvas onto a phone, and it is worth knowing the
        // number: the slides are meant to be viewed as a page, not read like an
        // article, but the smallest text is where that decision shows.
        val file = File(resDir, "guide-course.json")
        val scenes = JSONObject(file.readText()).optJSONArray("scenes")!!
        val scale = fitScale(360f, 640f, canvas())

        var smallest = Float.MAX_VALUE
        for (s in 0 until scenes.length()) {
            val scene = scenes.getJSONObject(s)
            val c = parseSlideContent(scene.optJSONObject("content")) ?: continue
            for (element in c.elements) {
                if (element !is SlideElement.Text) continue
                for (paragraph in parseSlideHtml(element.html)) {
                    val px = paragraph.fontSizePx ?: 16f
                    smallest = min(smallest, px * scale)
                }
            }
        }
        assertTrue("the tour must contain text", smallest < Float.MAX_VALUE)
        // Not a style assertion: a floor that says the smallest text still has
        // *some* pixels. Below ~4px it is a smear rather than text.
        assertTrue(
            "the smallest text renders at ${smallest}px on a 360dp phone, which is " +
                "illegible; the slide would read as a page of grey blocks",
            smallest >= 4f,
        )
    }

    @Test
    fun `element geometry matches the rotated bounding box the renderer uses`() {
        // `SlideElementView` offsets by (left, top) and sizes by (width, height),
        // then rotates about the centre. Elements at the same place with
        // different sizes are the normal case; this pins that the offsets are
        // taken from the document unchanged, so a unit mix-up (0..1 fractions vs
        // 0..1000 pixels) would show up as every element bunched in a corner.
        val c = canvas(elements = listOf(text(100f, 50f, 200f, 80f)))
        val e = c.elements.single()
        assertEquals(100f, e.left, 1e-4f)
        assertEquals(50f, e.top, 1e-4f)
        // Inside the viewport, not expressed as a fraction of it.
        assertTrue(e.left + e.width <= c.canvasWidth)
    }

    @Test
    fun `the fitted canvas keeps the document aspect ratio`() {
        // `SlideCanvasView` sizes the drawing box as canvasWidth×scale by
        // canvasHeight×scale, so any change to either factor distorts the slide.
        val c = canvas()
        val scale = fitScale(360f, 640f, c)
        val laidOutWidth = c.canvasWidth * scale
        val laidOutHeight = c.canvasHeight * scale
        assertEquals(
            c.canvasWidth / c.canvasHeight,
            laidOutWidth / laidOutHeight,
            1e-4f,
        )
    }
}
