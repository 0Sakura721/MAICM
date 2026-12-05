package ai.openmaic.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The slide parser against the element kinds this build draws.
 *
 * The four rich kinds (`chart`, `table`, `latex`, `video`) are the interesting
 * ones: they were `Unsupported` placeholders until recently, so their parsing is
 * the newest code in the file and the least exercised. A malformed chart that
 * throws here would take the whole course page down with it.
 */
class SlideModelTest {

    private fun slide(vararg elements: String): JSONObject = JSONObject(
        """
        {"type":"slide","canvas":{
          "viewportSize":1000,"viewportRatio":0.5625,
          "elements":[${elements.joinToString(",")}]
        }}
        """,
    )

    @Test
    fun `parses a text element with its default colour and line height`() {
        val canvas = parseSlideContent(
            slide(
                """{"id":"t1","type":"text","left":10,"top":20,"width":300,"height":60,
                    "content":"<p>Hello</p>","defaultColor":"#112233","lineHeight":1.4}""",
            ),
        )!!
        val text = canvas.elements.single() as SlideElement.Text
        assertEquals(10f, text.left, 0.0001f)
        assertEquals("#112233", text.defaultColor)
        assertEquals(1.4f, text.lineHeight, 0.0001f)
        assertEquals("<p>Hello</p>", text.html)
    }

    @Test
    fun `parses a chart and its series`() {
        val canvas = parseSlideContent(
            slide(
                """{"id":"c1","type":"chart","left":0,"top":0,"width":500,"height":300,
                    "chartType":"column",
                    "data":{"labels":["Jan","Feb"],"legends":["A","B"],
                            "series":[[1,2],[3,4]]}}""",
            ),
        )!!
        val chart = canvas.elements.single() as SlideElement.Chart
        assertEquals("column", chart.chartType)
        assertEquals(listOf("Jan", "Feb"), chart.labels)
        assertEquals(listOf("A", "B"), chart.legends)
        assertEquals(listOf(listOf(1f, 2f), listOf(3f, 4f)), chart.series)
    }

    @Test
    fun `a chart with no data does not throw`() {
        // A generated chart whose data was pruned must still render its frame
        // rather than take the page down.
        val canvas = parseSlideContent(
            slide("""{"id":"c","type":"chart","left":0,"top":0,"width":10,"height":10,"chartType":"pie"}"""),
        )!!
        val chart = canvas.elements.single() as SlideElement.Chart
        assertTrue(chart.labels.isEmpty())
        assertTrue(chart.series.isEmpty())
    }

    @Test
    fun `parses a table with column widths and cell styles`() {
        val canvas = parseSlideContent(
            slide(
                """
                {"id":"tb","type":"table","left":0,"top":0,"width":600,"height":200,
                 "colWidths":[0.3,0.7],"cellMinHeight":40,
                 "theme":{"color":"#722ED1","rowHeader":true,"colHeader":false},
                 "outline":{"color":"#CCCCCC","width":1},
                 "data":[
                   [{"id":"a","colspan":1,"rowspan":1,"text":"Name","style":{"bold":true,"align":"left"}},
                    {"id":"b","colspan":1,"rowspan":1,"text":"Score"}],
                   [{"id":"c","colspan":1,"rowspan":1,"text":"Ann","style":{"backcolor":"#F0F0F0","fontsize":"18px"}},
                    {"id":"d","colspan":1,"rowspan":1,"text":"90"}]
                 ]}
                """,
            ),
        )!!
        val table = canvas.elements.single() as SlideElement.Table
        assertEquals(listOf(0.3f, 0.7f), table.colWidths)
        assertEquals(2, table.rows.size)
        assertEquals("Name", table.rows[0][0].text)
        assertTrue(table.rows[0][0].bold)
        assertEquals("left", table.rows[0][0].align)
        assertEquals("#F0F0F0", table.rows[1][0].background)
        // `fontsize` is a CSS string, not a number.
        assertEquals(18f, table.rows[1][0].fontSize!!, 0.0001f)
        assertEquals("#722ED1", table.themeColor)
        assertTrue(table.rowHeader)
    }

    @Test
    fun `parses a latex element`() {
        val canvas = parseSlideContent(
            slide(
                """{"id":"l","type":"latex","left":0,"top":0,"width":200,"height":80,
                    "latex":"E = mc^2","color":"#333333","align":"center"}""",
            ),
        )!!
        val latex = canvas.elements.single() as SlideElement.Latex
        assertEquals("E = mc^2", latex.latex)
        assertEquals("#333333", latex.color)
    }

    @Test
    fun `parses a video and falls back to mediaRef for its source`() {
        // Generated videos carry `mediaRef`; legacy documents carry `src`.
        val canvas = parseSlideContent(
            slide(
                """{"id":"v1","type":"video","left":0,"top":0,"width":320,"height":180,
                    "src":"http://x/v.mp4","poster":"http://x/p.png","autoplay":false}""",
            ),
        )!!
        val video = canvas.elements.single() as SlideElement.Video
        assertEquals("http://x/v.mp4", video.src)
        assertEquals("http://x/p.png", video.poster)

        val viaRef = parseSlideContent(
            slide("""{"id":"v2","type":"video","left":0,"top":0,"width":1,"height":1,"mediaRef":"asset:123"}"""),
        )!!
        assertEquals("asset:123", (viaRef.elements.single() as SlideElement.Video).src)
    }

    @Test
    fun `keeps an element kind it cannot draw as Unsupported`() {
        // Visible placeholder rather than a silent gap: a missing box reads as a
        // layout bug, this reads as "not drawn yet".
        val canvas = parseSlideContent(
            slide("""{"id":"x","type":"smartArt","left":0,"top":0,"width":10,"height":10}"""),
        )!!
        val unknown = canvas.elements.single() as SlideElement.Unsupported
        assertEquals("smartArt", unknown.kind)
    }

    @Test
    fun `returns null for content that is not a slide`() {
        assertNull(parseSlideContent(null))
        assertNull(parseSlideContent(JSONObject("""{"type":"quiz"}""")))
        // A slide with no canvas cannot be laid out at all.
        assertNull(parseSlideContent(JSONObject("""{"type":"slide"}""")))
    }

    @Test
    fun `uses the document viewport, and sane defaults when they are missing`() {
        val raw = JSONObject(
            """{"type":"slide","canvas":{"viewportSize":1280,"viewportRatio":0.75,"elements":[]}}""",
        )
        val canvas = parseSlideContent(raw)!!
        assertEquals(1280f, canvas.viewportSize, 0.0001f)
        assertEquals(0.75f, canvas.viewportRatio, 0.0001f)
        assertEquals(1280f, canvas.canvasWidth, 0.0001f)
        assertEquals(960f, canvas.canvasHeight, 0.0001f)

        // A zero or absent ratio would divide by zero when fitting.
        val defaulted = parseSlideContent(
            JSONObject("""{"type":"slide","canvas":{"viewportSize":0,"viewportRatio":0,"elements":[]}}"""),
        )!!
        assertEquals(1000f, defaulted.viewportSize, 0.0001f)
        assertEquals(0.5625f, defaulted.viewportRatio, 0.0001f)
    }

    @Test
    fun `parses a solid background and ignores the ones it cannot paint`() {
        val solid = parseSlideContent(
            JSONObject(
                """{"type":"slide","canvas":{"viewportSize":1000,"viewportRatio":0.5625,
                    "background":{"type":"solid","color":"#FFFFFF"},"elements":[]}}""",
            ),
        )!!
        assertEquals("#FFFFFF", solid.backgroundColor)

        // A gradient is drawn by the web renderer only; null here means "use the
        // theme colour", which is the closest honest approximation.
        val gradient = parseSlideContent(
            JSONObject(
                """{"type":"slide","canvas":{"viewportSize":1000,"viewportRatio":0.5625,
                    "background":{"type":"gradient","color":"#FFFFFF"},"elements":[]}}""",
            ),
        )!!
        assertNull(gradient.backgroundColor)
    }

    @Test
    fun `parses CSS colours in every spelling the documents use`() {
        // `parseCssColor` returns `Int?`, so each success is unwrapped with
        // `!!` rather than compared through `assertEquals(Int, Int?)` — that
        // overload resolves to the Object form and boxes, which works but hides
        // an accidental null behind a confusing "expected 287454020, actual
        // null" message.
        assertEquals(0xFF112233.toInt(), parseCssColor("#112233")!!)
        assertEquals(0xFFFF0000.toInt(), parseCssColor("#F00")!!)
        assertEquals(0xFF112233.toInt(), parseCssColor("#FF112233")!!)

        // rgba() with an alpha channel. 0.5 * 255 = 127.5, and `.toInt()`
        // truncates rather than rounds — 127, not 128. Pinned because "half
        // opacity" reading as 128 is the more intuitive answer and would make
        // this test lie about what the parser does.
        val rgba = parseCssColor("rgba(255,0,0,0.5)")!!
        assertEquals(255, (rgba shr 16) and 0xFF)
        assertEquals(127, (rgba shr 24) and 0xFF)

        // Unparseable values return null so the caller skips the paint, rather
        // than defaulting to black as if it had succeeded.
        assertNull(parseCssColor(null))
        assertNull(parseCssColor(""))
        assertNull(parseCssColor("notacolour"))
    }
}
