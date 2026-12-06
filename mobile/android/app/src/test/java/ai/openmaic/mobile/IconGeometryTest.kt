package ai.openmaic.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * The launcher icon, checked against the rules an adaptive icon has to follow.
 *
 * Neither rule is visible by reading the XML, and neither shows up in a build:
 *
 *  - **The safe circle.** The canvas is 108×108, but only a circle of radius 33
 *    around the centre is guaranteed to survive every launcher mask. A stroke
 *    that reaches past it gets its tips filed off on some devices and not
 *    others. The first version of this icon used a 6.4 stroke on a hexagon whose
 *    vertices are 30.02 out, which reached 33.22 — a fifth of a unit into the
 *    clipped region, on a mark made almost entirely of its outline.
 *
 *  - **The monochrome layer's alpha.** A themed icon (Android 13+) discards
 *    colour and uses the alpha channel as the silhouette. So the first version's
 *    trick — a black stroke drawn over a white fill to "carve" the interior
 *    edges — carved nothing: black is opaque, so those lines *added* to the
 *    silhouette. The result would have been a solid hexagon with no visible
 *    structure once tinted. The fix is real holes via `evenOdd`.
 *
 * The numbers below are derived, not copied: the test recomputes the geometry
 * from the path data so an edit to one file cannot silently invalidate a comment.
 */
class IconGeometryTest {

    private val resDir = File("src/main/res")
    private val center = 54.0
    private val safeRadius = 33.0

    private fun read(name: String): String {
        val file = File(resDir, name)
        assertTrue("${file.absolutePath} must exist", file.isFile)
        return file.readText()
    }

    /** Every `<path …>` element, with its pathData and stroke width. */
    private fun paths(xml: String): List<Pair<String, Double>> {
        val out = mutableListOf<Pair<String, Double>>()
        for (match in Regex("<path\\b([\\s\\S]*?)/>").findAll(xml)) {
            val body = match.groupValues[1]
            val pathData = Regex("android:pathData=\"([\\s\\S]*?)\"")
                .find(body)?.groupValues?.get(1) ?: continue
            val stroke = Regex("android:strokeWidth=\"([0-9.]+)\"")
                .find(body)?.groupValues?.get(1)?.toDouble() ?: 0.0
            out.add(pathData to stroke)
        }
        return out
    }

    /** Absolute `M`/`L` coordinates in order. */
    private fun vertices(pathData: String): List<Pair<Double, Double>> =
        Regex("[ML]\\s*(-?[0-9.]+)[,\\s]+(-?[0-9.]+)")
            .findAll(pathData)
            .map { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
            .toList()

    private fun farthestFromCenter(points: List<Pair<Double, Double>>): Double =
        points.maxOf { (x, y) -> hypot(x - center, y - center) }

    @Test
    fun `every stroked path stays inside the safe circle`() {
        val files = listOf(
            "drawable/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml",
        )
        for (file in files) {
            for ((index, path) in paths(read(file)).withIndex()) {
                val (pathData, stroke) = path
                if (stroke <= 0.0) continue // a fill has no outward extent
                val vertex = farthestFromCenter(vertices(pathData))
                // A stroke is centred on the path, so half of it extends outward.
                val outer = vertex + stroke / 2
                assertTrue(
                    "$file path ${index + 1}: a $stroke stroke on a path reaching " +
                        "$vertex from the centre extends to $outer, outside the " +
                        "$safeRadius-unit safe circle; a launcher mask may clip it",
                    outer <= safeRadius,
                )
            }
        }
    }

    @Test
    fun `the fallback icons are the same mark on the brand tile`() {
        // API 24–25 have no adaptive icon, so the fallback bakes in everything.
        // It used to be two white rectangles on dark grey — matching neither the
        // brand nor the adaptive icon, so the same app looked like two products.
        for (name in listOf("mipmap-anydpi/ic_launcher.xml", "mipmap-anydpi/ic_launcher_round.xml")) {
            val xml = read(name)
            assertTrue(
                "$name must use the brand purple as its tile",
                xml.contains("#722ED1", ignoreCase = true),
            )
            assertTrue(
                "$name must draw the cube, not two rectangles",
                xml.contains("M54,26 L79,41"),
            )
        }
    }

    @Test
    fun `both adaptive icons declare the monochrome layer`() {
        // Without it the launcher synthesises a silhouette from the foreground.
        // For a mark made of thin strokes that produces a faint broken outline,
        // which is the "unclear in dark mode" case: the tile goes dark and the
        // synthesised shape all but disappears.
        for (name in listOf(
            "mipmap-anydpi-v26/ic_launcher.xml",
            "mipmap-anydpi-v26/ic_launcher_round.xml",
        )) {
            val xml = read(name)
            assertTrue("$name must declare <monochrome>", xml.contains("<monochrome"))
            assertTrue(
                "$name must point the monochrome layer at ic_launcher_monochrome",
                xml.contains("@drawable/ic_launcher_monochrome"),
            )
        }
    }

    @Test
    fun `the monochrome layer carves holes instead of painting over itself`() {
        val xml = read("drawable/ic_launcher_monochrome.xml")

        // A themed icon tints by alpha, so an opaque stroke is part of the shape
        // however dark it is. Carving has to be a hole in the path.
        assertFalse(
            "the monochrome layer must not use an opaque stroke to fake a cut: " +
                "a themed icon keeps only alpha, so the stroke becomes silhouette",
            Regex("android:strokeColor=\"#[0-9A-Fa-f]{6,8}\"").containsMatchIn(xml),
        )
        assertTrue(
            "the monochrome layer must fill with evenOdd so inner subpaths subtract",
            xml.contains("android:fillType=\"evenOdd\""),
        )

        // Three holes: one per visible face edge of the cube.
        val subpaths = read("drawable/ic_launcher_monochrome.xml")
            .let { Regex("android:pathData=\"([\\s\\S]*?)\"").find(it)!!.groupValues[1] }
            .split(Regex("(?=M)"))
            .filter { it.trimStart().startsWith("M") }
        assertEquals("one outline plus three spoke holes", 4, subpaths.size)
    }

    @Test
    fun `the icon xml files are parseable`() {
        // A `--` inside an XML comment is a fatal parse error, and it fails the
        // *resource* task — `parseReleaseLocalResources` — with a message that
        // names the file and a row/column rather than the comment. It cost a
        // build round trip to find, so it is checked here instead: prose in these
        // files is written with commas, not em dashes.
        for (name in listOf(
            "drawable/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml",
            "mipmap-anydpi/ic_launcher.xml",
            "mipmap-anydpi/ic_launcher_round.xml",
            "mipmap-anydpi-v26/ic_launcher.xml",
            "mipmap-anydpi-v26/ic_launcher_round.xml",
        )) {
            val xml = read(name)
            for (comment in Regex("<!--([\\s\\S]*?)-->").findAll(xml)) {
                assertFalse(
                    "$name has a '--' inside a comment, which is not permitted in XML " +
                        "and fails resource compilation: ${comment.groupValues[1].take(60)}",
                    comment.groupValues[1].contains("--"),
                )
            }
            // Unbalanced tags would fail later and less clearly.
            assertTrue("$name must close its root element", xml.trimEnd().endsWith(">"))
        }
    }

    @Test
    fun `the spoke holes reach their vertices`() {
        // The first attempt at this layer hand-wrote the hole coordinates and
        // three of them stopped halfway — 15 units short of the vertices, so the
        // cube would have had stubs instead of edges. The generator in
        // `tools/gen-monochrome-path.mjs` derives them; this checks the result.
        val xml = read("drawable/ic_launcher_monochrome.xml")
        val pathData = Regex("android:pathData=\"([\\s\\S]*?)\"").find(xml)!!.groupValues[1]
        val subpaths = pathData
            .split(Regex("(?=M)"))
            .filter { it.trimStart().startsWith("M") }
            .map { vertices(it) }

        val outline = subpaths[0]
        val spokes = subpaths.drop(1)

        // The corners a spoke should aim at: top, lower right, lower left.
        val targets = listOf(outline[0], outline[2], outline[4])
        for ((index, hole) in spokes.withIndex()) {
            assertEquals("spoke ${index + 1} must be a quad", 4, hole.size)

            val far = hole.maxOf { (x, y) -> hypot(x - center, y - center) }
            val spokeLength = farthestFromCenter(listOf(targets[index]))
            // Long enough to read as an edge, short enough not to break the rim.
            assertTrue(
                "spoke ${index + 1} reaches $far of $spokeLength — too short to read as an edge",
                far > spokeLength * 0.9,
            )
            assertTrue(
                "spoke ${index + 1} reaches $far of $spokeLength — it touches the rim, " +
                    "which under evenOdd would open the outline",
                far < spokeLength,
            )

            // Wide enough to read as an edge rather than a hairline.
            val width = hole.flatMapIndexed { _, p ->
                hole.map { q -> hypot(p.first - q.first, p.second - q.second) }
            }.filter { it > 0.01 }.min()
            assertTrue(
                "spoke ${index + 1} is $width wide at its narrowest — a hairline, not an edge",
                width > 1.5,
            )

            // Centred on the line from the centre to its vertex: every corner
            // must lie within half the spoke's width of that line, which fails
            // if the quad leans.
            val (tx, ty) = targets[index]
            val axisLength = hypot(tx - center, ty - center)
            val ux = (tx - center) / axisLength
            val uy = (ty - center) / axisLength
            val maxOffset = hole.maxOf { (x, y) ->
                val dx = x - center
                val dy = y - center
                abs(dx * uy - dy * ux)
            }
            assertTrue(
                "spoke ${index + 1} leans off its axis: a corner sits $maxOffset " +
                    "from it, wider than the spoke's half-width ${width / 2}",
                maxOffset <= width / 2 + 0.05,
            )
        }
    }
}
