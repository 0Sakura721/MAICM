package ai.openmaic.mobile

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * A slide, as the classroom stores it.
 *
 * The web app renders these through PPTist's React canvas; the phone renders the
 * same document with Compose. That is only possible because a slide is data, not
 * markup: a viewport, a background, and a list of elements positioned in
 * viewport coordinates with a handful of primitive fields each.
 *
 * Coordinates are the document's own units (`left`/`top` from a
 * `viewportSize`-wide canvas), not pixels. [SlideScene] scales them once, so the
 * renderers never think about screen density.
 */
data class SlideCanvas(
    val viewportSize: Float,
    val viewportRatio: Float,
    val backgroundColor: String?,
    val themeFontColor: String?,
    val elements: List<SlideElement>,
) {
    /** Document width/height in viewport units. */
    val canvasWidth: Float get() = viewportSize
    val canvasHeight: Float get() = viewportSize * viewportRatio
}

sealed class SlideElement {
    abstract val id: String
    abstract val left: Float
    abstract val top: Float
    abstract val width: Float
    abstract val height: Float
    abstract val rotate: Float

    data class Text(
        override val id: String,
        override val left: Float,
        override val top: Float,
        override val width: Float,
        override val height: Float,
        override val rotate: Float,
        val html: String,
        val defaultColor: String,
        val lineHeight: Float,
        val verticalAlign: String,
    ) : SlideElement()

    data class Shape(
        override val id: String,
        override val left: Float,
        override val top: Float,
        override val width: Float,
        override val height: Float,
        override val rotate: Float,
        val path: String,
        val viewBoxWidth: Float,
        val viewBoxHeight: Float,
        val fill: String?,
        val gradient: SlideGradient?,
        val outlineColor: String?,
        val outlineWidth: Float,
        val opacity: Float,
    ) : SlideElement()

    data class Picture(
        override val id: String,
        override val left: Float,
        override val top: Float,
        override val width: Float,
        override val height: Float,
        override val rotate: Float,
        val src: String,
        val radius: Float,
        val clipShape: String?,
        /** `[[x0,y0],[x1,y1]]` in percent, or null when the image is uncropped. */
        val clipRange: FloatArray?,
        val opacity: Float,
    ) : SlideElement()

    data class Line(
        override val id: String,
        override val left: Float,
        override val top: Float,
        override val width: Float,
        override val height: Float,
        override val rotate: Float,
        val start: Pair<Float, Float>,
        val end: Pair<Float, Float>,
        val color: String,
        val style: String,
        val strokeWidth: Float,
    ) : SlideElement()

    /**
     * A type this build does not draw (chart, table, latex, video, …).
     *
     * Kept in the list rather than dropped: the placeholder is visible, so a
     * missing element reads as "not drawn yet" instead of a silently wrong
     * slide.
     */
    data class Unsupported(
        override val id: String,
        override val left: Float,
        override val top: Float,
        override val width: Float,
        override val height: Float,
        override val rotate: Float,
        val kind: String,
    ) : SlideElement()
}

data class SlideGradient(
    val type: String,
    val colors: List<Pair<Float, String>>,
)

/**
 * Parse `scene.content` for a slide scene. Returns null when the payload is not
 * a slide or is missing its canvas — the caller falls back to the web surface
 * rather than rendering a blank page over a real lesson.
 */
fun parseSlideContent(content: JSONObject?): SlideCanvas? {
    if (content == null) return null
    if (content.optString("type") != "slide") return null
    val canvas = content.optJSONObject("canvas") ?: return null

    val viewportSize = canvas.optDouble("viewportSize", 1000.0).toFloat().takeIf { it > 0 }
        ?: 1000f
    val ratio = canvas.optDouble("viewportRatio", 0.5625).toFloat().takeIf { it > 0 }
        ?: 0.5625f

    val background = canvas.optJSONObject("background")
    val backgroundColor = when (background?.optString("type")) {
        "solid" -> background.optString("color").ifEmpty { null }
        // Gradients and image fills are drawn by the web renderer only; a solid
        // theme colour is the closest honest approximation natively.
        else -> null
    }
    val theme = canvas.optJSONObject("theme")
    val themeFontColor = theme?.optString("fontColor")?.ifEmpty { null }

    val elements = mutableListOf<SlideElement>()
    val array = canvas.optJSONArray("elements") ?: JSONArray()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        parseElement(obj)?.let { elements.add(it) }
    }

    return SlideCanvas(
        viewportSize = viewportSize,
        viewportRatio = ratio,
        backgroundColor = backgroundColor,
        themeFontColor = themeFontColor,
        elements = elements,
    )
}

private fun parseElement(obj: JSONObject): SlideElement? {
    val id = obj.optString("id")
    val type = obj.optString("type")
    val left = obj.optDouble("left", 0.0).toFloat()
    val top = obj.optDouble("top", 0.0).toFloat()
    val width = obj.optDouble("width", 0.0).toFloat()
    val height = obj.optDouble("height", 0.0).toFloat()
    val rotate = obj.optDouble("rotate", 0.0).toFloat()

    return when (type) {
        "text" -> SlideElement.Text(
            id = id,
            left = left,
            top = top,
            width = width,
            height = height,
            rotate = rotate,
            html = obj.optString("content"),
            defaultColor = obj.optString("defaultColor").ifEmpty { "#333333" },
            lineHeight = obj.optDouble("lineHeight", 1.5).toFloat().takeIf { it > 0 } ?: 1.5f,
            verticalAlign = obj.optString("vAlign", "top"),
        )

        "shape" -> {
            val viewBox = obj.optJSONArray("viewBox")
            val vbW = viewBox?.optDouble(0, width.toDouble())?.toFloat() ?: width
            val vbH = viewBox?.optDouble(1, height.toDouble())?.toFloat() ?: height
            val outline = obj.optJSONObject("outline")
            SlideElement.Shape(
                id = id,
                left = left,
                top = top,
                width = width,
                height = height,
                rotate = rotate,
                path = obj.optString("path"),
                viewBoxWidth = vbW.takeIf { it > 0 } ?: width,
                viewBoxHeight = vbH.takeIf { it > 0 } ?: height,
                fill = obj.optString("fill").ifEmpty { null },
                gradient = parseGradient(obj.optJSONObject("gradient")),
                outlineColor = outline?.optString("color")?.ifEmpty { null },
                outlineWidth = outline?.optDouble("width", 0.0)?.toFloat() ?: 0f,
                opacity = obj.optDouble("opacity", 1.0).toFloat(),
            )
        }

        "image" -> {
            val clip = obj.optJSONObject("clip")
            SlideElement.Picture(
                id = id,
                left = left,
                top = top,
                width = width,
                height = height,
                rotate = rotate,
                src = obj.optString("src"),
                radius = obj.optDouble("radius", 0.0).toFloat(),
                clipShape = clip?.optString("shape")?.ifEmpty { null },
                clipRange = parseClipRange(clip?.optJSONArray("range")),
                opacity = obj.optDouble("opacity", 1.0).toFloat(),
            )
        }

        "line" -> {
            val start = obj.optJSONArray("start")
            val end = obj.optJSONArray("end")
            SlideElement.Line(
                id = id,
                left = left,
                top = top,
                width = width,
                height = height,
                rotate = rotate,
                start = (start?.optDouble(0, 0.0)?.toFloat() ?: 0f) to
                    (start?.optDouble(1, 0.0)?.toFloat() ?: 0f),
                end = (end?.optDouble(0, 0.0)?.toFloat() ?: 0f) to
                    (end?.optDouble(1, 0.0)?.toFloat() ?: 0f),
                color = obj.optString("color").ifEmpty { "#333333" },
                style = obj.optString("style", "solid"),
                // The document's `width` here is the element's bounding box, not
                // the stroke: PPTist draws every line 2px wide.
                strokeWidth = 2f,
            )
        }

        else -> SlideElement.Unsupported(id, left, top, width, height, rotate, type)
    }
}

private fun parseGradient(obj: JSONObject?): SlideGradient? {
    if (obj == null) return null
    val stops = obj.optJSONArray("colorStops") ?: return null
    val colors = mutableListOf<Pair<Float, String>>()
    for (i in 0 until stops.length()) {
        val stop = stops.optJSONObject(i) ?: continue
        val offset = stop.optDouble("offset", 0.0).toFloat()
        val color = stop.optString("color")
        if (color.isNotEmpty()) colors.add(offset to color)
    }
    if (colors.isEmpty()) return null
    return SlideGradient(obj.optString("type", "linear"), colors)
}

private fun parseClipRange(array: JSONArray?): FloatArray? {
    if (array == null || array.length() < 2) return null
    val first = array.optJSONArray(0) ?: return null
    val second = array.optJSONArray(1) ?: return null
    return floatArrayOf(
        first.optDouble(0, 0.0).toFloat(),
        first.optDouble(1, 0.0).toFloat(),
        second.optDouble(0, 100.0).toFloat(),
        second.optDouble(1, 100.0).toFloat(),
    )
}

/**
 * `#RRGGBB`, `#AARRGGBB` or `rgba(r,g,b,a)` → packed ARGB.
 *
 * The documents store colours as CSS strings in both spellings; falling back to
 * opaque black would make a missing fill look like a drawn one, so an
 * unparseable value returns null and the caller skips the element's paint.
 */
fun parseCssColor(value: String?): Int? {
    if (value.isNullOrBlank()) return null
    val text = value.trim()
    if (text.startsWith("#")) {
        val hex = text.substring(1)
        return when (hex.length) {
            3 -> {
                val r = hex[0].digitToIntOrNull(16) ?: return null
                val g = hex[1].digitToIntOrNull(16) ?: return null
                val b = hex[2].digitToIntOrNull(16) ?: return null
                (0xFF shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
            }
            6 -> ("FF$hex").toLongOrNull(16)?.toInt()
            8 -> hex.toLongOrNull(16)?.toInt()
            else -> null
        }
    }
    if (text.startsWith("rgb")) {
        val inner = text.substringAfter('(').substringBefore(')')
        val parts = inner.split(',').map { it.trim() }
        if (parts.size < 3) return null
        val r = parts[0].toFloatOrNull()?.toInt() ?: return null
        val g = parts[1].toFloatOrNull()?.toInt() ?: return null
        val b = parts[2].toFloatOrNull()?.toInt() ?: return null
        val a = parts.getOrNull(3)?.toFloatOrNull()?.let { (it.coerceIn(0f, 1f) * 255).toInt() } ?: 255
        return (a shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or
            b.coerceIn(0, 255)
    }
    return null
}

/** Fit a document-sized box into the available space, centred, no crop. */
internal fun fitScale(availableWidth: Float, availableHeight: Float, canvas: SlideCanvas): Float {
    if (availableWidth <= 0f || availableHeight <= 0f) return 0f
    return min(availableWidth / canvas.canvasWidth, availableHeight / canvas.canvasHeight)
        .coerceAtLeast(0f)
}

/** Largest element edge, for progress/debug surfaces only. */
@Suppress("unused")
internal fun SlideCanvas.largestElementEdge(): Float =
    elements.maxOfOrNull { max(it.width, it.height) } ?: 0f
