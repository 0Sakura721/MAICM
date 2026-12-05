package ai.openmaic.mobile

import java.util.regex.Pattern

/**
 * The subset of HTML a slide's text element actually contains.
 *
 * PPTist stores text as HTML because the editor is a contenteditable. The
 * documents this app renders use only `<p>`, `<br>` and `<span>` with
 * `font-size`, `color`, `font-weight` and `text-align` — checked against the
 * bundled guide course rather than assumed. A full HTML engine here would be
 * a second browser; this parser covers what the data contains and degrades to
 * plain text for anything else.
 */
data class SlideParagraph(
    val text: String,
    /** Document pixels, or null when the paragraph inherits the element's size. */
    val fontSizePx: Float?,
    val color: String?,
    val bold: Boolean,
    /** `left` / `center` / `right`. */
    val align: String,
)

private val PARAGRAPH = Pattern.compile(
    "<p([^>]*)>(.*?)</p>",
    Pattern.CASE_INSENSITIVE or Pattern.DOTALL,
)
private val STYLE_ATTR = Pattern.compile(
    "style\\s*=\\s*\"([^\"]*)\"",
    Pattern.CASE_INSENSITIVE,
)
private val BREAK = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE)
private val TAG = Pattern.compile("<[^>]+>")

fun parseSlideHtml(html: String): List<SlideParagraph> {
    if (html.isBlank()) return emptyList()

    val matcher = PARAGRAPH.matcher(html)
    val paragraphs = mutableListOf<SlideParagraph>()
    while (matcher.find()) {
        val attrs = matcher.group(1) ?: ""
        val inner = matcher.group(2) ?: ""
        paragraphs.add(paragraph(attrs, inner))
    }

    if (paragraphs.isEmpty()) {
        val text = decodeEntities(BREAK.matcher(html).replaceAll("\n").let { TAG.matcher(it).replaceAll("") })
        if (text.isNotBlank()) {
            paragraphs.add(SlideParagraph(text, null, null, false, "left"))
        }
    }
    return paragraphs
}

private fun paragraph(attrs: String, inner: String): SlideParagraph {
    val style = mutableMapOf<String, String>()
    val styleMatcher = STYLE_ATTR.matcher(attrs)
    if (styleMatcher.find()) {
        val body = styleMatcher.group(1) ?: ""
        for (declaration in body.split(';')) {
            val colon = declaration.indexOf(':')
            if (colon <= 0) continue
            val key = declaration.substring(0, colon).trim().lowercase()
            val value = declaration.substring(colon + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) style[key] = value
        }
    }

    val text = decodeEntities(
        TAG.matcher(BREAK.matcher(inner).replaceAll("\n")).replaceAll(""),
    )

    val weight = style["font-weight"]
    val bold = weight == "bold" || (weight?.toIntOrNull() ?: 0) >= 600
    val size = style["font-size"]?.removeSuffix("px")?.trim()?.toFloatOrNull()

    return SlideParagraph(
        text = text,
        fontSizePx = size,
        color = style["color"],
        bold = bold,
        align = style["text-align"] ?: "left",
    )
}

private fun decodeEntities(text: String): String = text
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
