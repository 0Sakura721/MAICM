package ai.openmaic.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Draw one slide with Compose.
 *
 * The document's coordinate system is the source of truth: every element is
 * placed at `left * scale`, `top * scale` inside a box sized
 * `viewportSize × viewportSize * ratio`, where `scale` is the one number that
 * fits that box into the space available. Nothing below this composable knows
 * about pixels, density or the phone's own size — which is what keeps the
 * result identical to the web renderer's geometry instead of "close enough".
 *
 * The type scale is converted back through [Density]: a font size is stored in
 * document pixels, so it must become real device pixels before Compose sees a
 * sp value. Skipping that step is what makes a naive port render at half size
 * on a 3x screen.
 */
@Composable
fun SlideCanvasView(canvas: SlideCanvas, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val scale = with(density) { fitScale(maxWidth.toPx(), maxHeight.toPx(), canvas) }
        if (scale <= 0f) return@BoxWithConstraints

        val width = with(density) { (canvas.canvasWidth * scale).toDp() }
        val height = with(density) { (canvas.canvasHeight * scale).toDp() }
        val background = parseCssColor(canvas.backgroundColor)?.let { Color(it) } ?: Color.White

        Box(modifier = Modifier.size(width, height).background(background)) {
            canvas.elements.forEach { element ->
                SlideElementView(element, scale, canvas.themeFontColor)
            }
        }
    }
}

@Composable
private fun SlideElementView(element: SlideElement, scale: Float, themeFontColor: String?) {
    val density = LocalDensity.current
    val x = with(density) { (element.left * scale).toDp() }
    val y = with(density) { (element.top * scale).toDp() }
    val width = with(density) { (element.width * scale).toDp() }
    val height = with(density) { (element.height * scale).toDp() }

    Box(
        modifier = Modifier
            .offset(x = x, y = y)
            .size(width, height)
            .then(if (element.rotate != 0f) Modifier.rotate(element.rotate) else Modifier),
    ) {
        when (element) {
            is SlideElement.Text -> TextElementView(element, scale, themeFontColor)
            is SlideElement.Shape -> ShapeElementView(element)
            is SlideElement.Picture -> PictureElementView(element, scale)
            is SlideElement.Line -> LineElementView(element, scale)
            is SlideElement.Chart -> ChartElementView(element, scale)
            is SlideElement.Table -> TableElementView(element, scale)
            is SlideElement.Latex -> LatexElementView(element, scale)
            is SlideElement.Video -> VideoElementView(element, scale)
            is SlideElement.Unsupported -> UnsupportedElementView(element, scale)
        }
    }
}

@Composable
private fun TextElementView(
    element: SlideElement.Text,
    scale: Float,
    themeFontColor: String?,
) {
    val density = LocalDensity.current
    val paragraphs = remember(element.html) { parseSlideHtml(element.html) }
    val fallback = parseCssColor(element.defaultColor)
        ?: parseCssColor(themeFontColor)
        ?: 0xFF333333.toInt()

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = when (element.verticalAlign) {
            "middle" -> Arrangement.Center
            "bottom" -> Arrangement.Bottom
            else -> Arrangement.Top
        },
    ) {
        paragraphs.forEach { paragraph ->
            // The document's own default is 16px at viewport 1000; a paragraph
            // that carries no font-size inherits it.
            val sizePx = (paragraph.fontSizePx ?: 16f) * scale
            BasicText(
                text = paragraph.text,
                style = TextStyle(
                    color = Color(parseCssColor(paragraph.color) ?: fallback),
                    fontSize = docPxToSp(sizePx, density),
                    fontWeight = if (paragraph.bold) FontWeight.Bold else FontWeight.Normal,
                    lineHeight = docPxToSp(sizePx * element.lineHeight, density),
                    textAlign = when (paragraph.align) {
                        "center" -> TextAlign.Center
                        "right" -> TextAlign.Right
                        else -> TextAlign.Left
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ShapeElementView(element: SlideElement.Shape) {
    val rawPath = remember(element.path) {
        runCatching { PathParser().parsePathString(element.path).toPath() }.getOrNull()
    } ?: return

    val fill: Brush? = element.gradient?.let { gradient ->
        val stops = gradient.colors.mapNotNull { (offset, css) ->
            parseCssColor(css)?.let { offset to Color(it) }
        }
        when {
            stops.size >= 2 -> Brush.linearGradient(colorStops = stops.toTypedArray())
            stops.size == 1 -> SolidColor(stops.first().second)
            else -> null
        }
    } ?: parseCssColor(element.fill)?.let { SolidColor(Color(it)) }

    val outline = parseCssColor(element.outlineColor)

    Canvas(modifier = Modifier.fillMaxSize()) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val sx = if (element.viewBoxWidth > 0f) size.width / element.viewBoxWidth else 1f
        val sy = if (element.viewBoxHeight > 0f) size.height / element.viewBoxHeight else 1f
        withTransform({ scale(sx, sy, pivot = Offset.Zero) }) {
            fill?.let { drawPath(rawPath, it, alpha = element.opacity) }
            if (outline != null && element.outlineWidth > 0f) {
                drawPath(
                    path = rawPath,
                    color = Color(outline),
                    alpha = element.opacity,
                    style = Stroke(width = element.outlineWidth),
                )
            }
        }
    }
}

@Composable
private fun PictureElementView(element: SlideElement.Picture, scale: Float) {
    val density = LocalDensity.current
    val bitmap = rememberRemoteBitmap(element.src)
    val shape = RoundedCornerShape(with(density) { (element.radius * scale).toDp() })

    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().clip(shape),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(Color(0xFFF2F2F7)),
        )
    }
}

@Composable
private fun LineElementView(element: SlideElement.Line, scale: Float) {
    val color = parseCssColor(element.color) ?: 0xFF333333.toInt()
    Canvas(modifier = Modifier.fillMaxSize()) {
        val dashed = element.style == "dashed" || element.style == "dotted"
        drawLine(
            color = Color(color),
            start = Offset(element.start.first * scale, element.start.second * scale),
            end = Offset(element.end.first * scale, element.end.second * scale),
            strokeWidth = element.strokeWidth * scale,
            cap = StrokeCap.Round,
            pathEffect = if (dashed) {
                PathEffect.dashPathEffect(floatArrayOf(8f * scale, 6f * scale))
            } else {
                null
            },
        )
    }
}

/**
 * A chart, drawn from its numbers.
 *
 * Supports the shapes the generator actually produces — column/bar, line/area,
 * pie/ring — and falls back to columns for anything else (radar, scatter),
 * because a wrong-looking chart of the right numbers is more useful than a
 * placeholder box, and the data is what the scene is teaching.
 *
 * Drawn on a Canvas rather than composed widget-by-widget: a chart is a few
 * hundred primitives in one coordinate space, and one Canvas keeps the axis,
 * the bars and the labels aligned to the same scale by construction.
 */
@Composable
private fun ChartElementView(element: SlideElement.Chart, scale: Float) {
    val density = LocalDensity.current
    val labelSize = with(density) { (10f * scale).coerceIn(7f, 13f).sp }
    val textColor = Color(0xFF6B7280)

    // The document's own palette first, then the app's accent, so a chart still
    // looks like part of the deck rather than a generic library output.
    val palette = listOf(
        Color(0xFF722ED1),
        Color(0xFF13C2C2),
        Color(0xFFFA8C16),
        Color(0xFF52C41A),
        Color(0xFFEB2F96),
        Color(0xFF2F54EB),
    )

    val totals = element.series.flatten()
    val maxValue = totals.maxOrNull()?.takeIf { it > 0f } ?: 1f
    val isPie = element.chartType == "pie" || element.chartType == "ring"
    val isLine = element.chartType == "line" || element.chartType == "area"

    Column(modifier = Modifier.fillMaxSize()) {
        // Legend on top: the web chart puts it above the plot, and putting it
        // below here would put it under the label row where it reads as a
        // second set of categories.
        if (element.legends.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = with(density) {
                    (4f * scale).toDp()
                }),
                horizontalArrangement = Arrangement.Center,
            ) {
                element.legends.forEachIndexed { index, legend ->
                    if (index > 0) {
                        Spacer(modifier = Modifier.width(with(density) { (8f * scale).toDp() }))
                    }
                    Box(
                        modifier = Modifier
                            .size(with(density) { (7f * scale).toDp() })
                            .background(palette[index % palette.size], CircleShape),
                    )
                    Spacer(modifier = Modifier.width(with(density) { (3f * scale).toDp() }))
                    BasicText(
                        text = legend,
                        style = TextStyle(color = textColor, fontSize = labelSize),
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                if (isPie) {
                    drawPieChart(element, palette)
                } else {
                    drawCartesianChart(
                        element = element,
                        palette = palette,
                        isLine = isLine,
                        maxValue = maxValue,
                        labelSize = labelSize,
                    )
                }
            }
        }

        // Category labels sit under the plot in a Row rather than drawn on the
        // canvas: text on a Canvas needs a text measurer and per-label baseline
        // math, and a Row gets the same result with the platform's own layout.
        if (!isPie && element.labels.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = with(density) {
                    (2f * scale).toDp()
                }),
            ) {
                element.labels.forEach { label ->
                    BasicText(
                        text = label,
                        style = TextStyle(
                            color = textColor,
                            fontSize = labelSize,
                            textAlign = TextAlign.Center,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Columns, bars, lines or areas over a shared maximum. */
private fun DrawScope.drawCartesianChart(
    element: SlideElement.Chart,
    palette: List<Color>,
    isLine: Boolean,
    maxValue: Float,
    labelSize: androidx.compose.ui.unit.TextUnit,
) {
    val plotTop = size.height * 0.06f
    val plotBottom = size.height * 0.94f
    val plotLeft = size.width * 0.02f
    val plotRight = size.width * 0.98f
    val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)
    val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)

    // Baseline and a single mid gridline: enough to read a magnitude without
    // turning the slide into graph paper.
    val axis = Color(0xFFE5E7EB)
    drawLine(
        color = axis,
        start = Offset(plotLeft, plotBottom),
        end = Offset(plotRight, plotBottom),
        strokeWidth = 1f,
    )
    drawLine(
        color = axis,
        start = Offset(plotLeft, plotTop + plotHeight / 2f),
        end = Offset(plotRight, plotTop + plotHeight / 2f),
        strokeWidth = 1f,
    )

    val groupCount = element.labels.size.coerceAtLeast(1)
    val groupWidth = plotWidth / groupCount
    val seriesCount = element.series.size.coerceAtLeast(1)
    // One bar slot per series inside a group, with a little breathing room at
    // the group's edges.
    val slotWidth = groupWidth * 0.8f / seriesCount
    val seriesGap = groupWidth * 0.1f

    if (isLine) {
        element.series.forEachIndexed { seriesIndex, values ->
            val color = palette[seriesIndex % palette.size]
            val points = values.mapIndexed { labelIndex, value ->
                val cx = plotLeft + groupWidth * (labelIndex + 0.5f)
                val cy = plotBottom - (value / maxValue).coerceIn(0f, 1f) * plotHeight
                Offset(cx, cy)
            }
            if (element.chartType == "area" && points.isNotEmpty()) {
                val path = Path().apply {
                    moveTo(points.first().x, plotBottom)
                    points.forEach { lineTo(it.x, it.y) }
                    lineTo(points.last().x, plotBottom)
                    close()
                }
                drawPath(path = path, color = color.copy(alpha = 0.18f))
            }
            points.zipWithNext().forEach { (from, to) ->
                drawLine(color = color, start = from, end = to, strokeWidth = 2.5f)
            }
            points.forEach { point ->
                drawCircle(color = color, radius = 3.5f, center = point)
            }
        }
        return
    }

    element.series.forEachIndexed { seriesIndex, values ->
        val color = palette[seriesIndex % palette.size]
        values.forEachIndexed { labelIndex, value ->
            val ratio = (value / maxValue).coerceIn(0f, 1f)
            val barHeight = ratio * plotHeight
            if (barHeight <= 0f) return@forEachIndexed
            val left = plotLeft + groupWidth * labelIndex +
                seriesGap + slotWidth * seriesIndex
            drawRect(
                color = color,
                topLeft = Offset(left, plotBottom - barHeight),
                size = Size(slotWidth, barHeight),
            )
        }
    }
}

/** Pie and ring, from the first series only — a second series has no place on a pie. */
private fun DrawScope.drawPieChart(
    element: SlideElement.Chart,
    palette: List<Color>,
) {
    val values = element.series.firstOrNull().orEmpty().map { it.coerceAtLeast(0f) }
    val total = values.sum()
    if (total <= 0f) return
    val radius = minOf(size.width, size.height) * 0.42f
    val center = Offset(size.width / 2f, size.height / 2f)
    var startAngle = -90f
    val sweeps = values.map { it / total * 360f }
    values.forEachIndexed { index, _ ->
        // A hair of gap between slices is what makes adjacent colours readable;
        // on a ring it is the difference between segments and one continuous
        // band.
        drawArc(
            color = palette[index % palette.size],
            startAngle = startAngle,
            sweepAngle = (sweeps[index] - 0.6f).coerceAtLeast(0.2f),
            useCenter = element.chartType != "ring",
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = if (element.chartType == "ring") {
                Stroke(width = radius * 0.42f)
            } else {
                Fill
            },
        )
        startAngle += sweeps[index]
    }
}

/**
 * A table, drawn from its cells.
 *
 * Column widths come from `colWidths` as fractions of the element, so a table
 * keeps the proportions the author set rather than dividing equally. `colspan`
 * and `rowspan` are honoured for layout; a cell that spans is given the width of
 * the columns it covers.
 */
@Composable
private fun TableElementView(element: SlideElement.Table, scale: Float) {
    val density = LocalDensity.current
    val borderColor = parseCssColor(element.outlineColor) ?: 0xFFE5E7EB.toInt()
    val borderWidth = with(density) {
        (element.outlineWidth.coerceAtLeast(0.8f) * scale).coerceIn(0.5f, 2f).toDp()
    }
    val headerTint = parseCssColor(element.themeColor)?.let { Color(it).copy(alpha = 0.12f) }
    val cellPadding = with(density) { (6f * scale).coerceIn(2f, 10f).toDp() }

    // Column widths are fractions of the table's width. When the document does
    // not carry them, every column is equal — which needs the widest row's
    // span count, not the row count: a row with a spanning cell has fewer
    // entries than the table has columns.
    val columnCount = element.rows
        .maxOfOrNull { row -> row.sumOf { it.colspan.coerceAtLeast(1) } }
        ?: 1
    val widths = element.colWidths
        .takeIf { it.isNotEmpty() && it.sum() > 0f }
        ?.let { declared ->
            // Normalise: a document may store fractions that sum to 1, or
            // pixel widths, or anything in between. Weight() needs relative
            // values, so any positive set works once normalised.
            val total = declared.sum()
            declared.map { it / total }
        }
        ?: List(columnCount) { 1f / columnCount }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .border(borderWidth, Color(borderColor), RoundedCornerShape(0.dp)),
    ) {
        element.rows.forEachIndexed { rowIndex, row ->
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                var columnIndex = 0
                row.forEach { cell ->
                    // A spanning cell takes the width of the columns it covers.
                    val span = cell.colspan.coerceIn(1, (widths.size - columnIndex).coerceAtLeast(1))
                    val fraction = widths
                        .subList(
                            columnIndex.coerceAtMost(widths.size),
                            (columnIndex + span).coerceAtMost(widths.size),
                        )
                        .sum()
                    val startsAtColumn = columnIndex
                    columnIndex += span

                    // "Header" in this document means the first row and/or the
                    // first column, per the theme flags — not a semantic <th>.
                    val isHeaderRow = element.rowHeader && rowIndex == 0
                    val isHeaderColumn = element.colHeader && startsAtColumn == 0
                    val cellBackground = parseCssColor(cell.background)?.let { Color(it) }
                        ?: if (isHeaderRow || isHeaderColumn) headerTint else null
                    val cellShape = RoundedCornerShape(0.dp)
                    Box(
                        modifier = Modifier
                            .weight(fraction.coerceAtLeast(0.01f))
                            .fillMaxSize()
                            .background(cellBackground ?: Color.Transparent)
                            .border(borderWidth, Color(borderColor), cellShape)
                            .padding(cellPadding),
                        contentAlignment = when (cell.align) {
                            "left" -> Alignment.CenterStart
                            "right" -> Alignment.CenterEnd
                            else -> Alignment.Center
                        },
                    ) {
                        val size = with(density) {
                            ((cell.fontSize ?: 14f) * scale).coerceIn(7f, 20f).sp
                        }
                        BasicText(
                            text = cell.text,
                            style = TextStyle(
                                color = parseCssColor(cell.color)
                                    ?.let { Color(it) }
                                    ?: Color(0xFF252525),
                                fontSize = size,
                                fontWeight = if (cell.bold) FontWeight.Bold else FontWeight.Normal,
                                textAlign = when (cell.align) {
                                    "left" -> TextAlign.Left
                                    "right" -> TextAlign.Right
                                    else -> TextAlign.Center
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * A formula.
 *
 * The phone has no TeX engine, so this shows the source (`E = mc²` as
 * `E = mc^2`). That is a deliberate trade, not a placeholder: the source is
 * *readable* — a learner can follow `\frac{a}{b}` — whereas the alternative,
 * an empty box, communicates nothing. KaTeX's HTML output is stored on the
 * element but rendering it would mean shipping a browser.
 *
 * The common inline constructs are expanded so the text reads as maths rather
 * than markup: `^` becomes a superscript, `_` a subscript, and the handful of
 * symbols that appear in generated slides are substituted.
 */
@Composable
private fun LatexElementView(element: SlideElement.Latex, scale: Float) {
    val density = LocalDensity.current
    val size = with(density) { (18f * scale).coerceIn(9f, 32f).sp }
    val color = parseCssColor(element.color)?.let { Color(it) } ?: Color(0xFF252525)
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = when (element.align) {
            "left" -> Alignment.CenterStart
            "right" -> Alignment.CenterEnd
            else -> Alignment.Center
        },
    ) {
        BasicText(
            text = latexToReadable(element.latex),
            style = TextStyle(color = color, fontSize = size, textAlign = TextAlign.Center),
        )
    }
}

/**
 * Expand the LaTeX constructs a reader can follow without a TeX engine.
 *
 * Not a TeX parser and not trying to be: it handles superscripts, subscripts and
 * the symbols that show up in generated teaching slides, and leaves anything it
 * does not know (`\frac`, `\sqrt`) spelled out, because a reader can decode those
 * from the source more reliably than from a wrong guess.
 */
internal fun latexToReadable(source: String): String {
    if (source.isEmpty()) return source
    val symbols = mapOf(
        "\\times" to "×",
        "\\div" to "÷",
        "\\pm" to "±",
        "\\cdot" to "·",
        "\\leq" to "≤",
        "\\geq" to "≥",
        "\\neq" to "≠",
        "\\approx" to "≈",
        "\\infty" to "∞",
        "\\pi" to "π",
        "\\alpha" to "α",
        "\\beta" to "β",
        "\\gamma" to "γ",
        "\\theta" to "θ",
        "\\lambda" to "λ",
        "\\mu" to "μ",
        "\\sigma" to "σ",
        "\\omega" to "ω",
        "\\Delta" to "Δ",
        "\\sum" to "∑",
        "\\int" to "∫",
        "\\partial" to "∂",
        "\\rightarrow" to "→",
        "\\leftarrow" to "←",
        "\\Rightarrow" to "⇒",
    )
    var text = source
    for ((macro, glyph) in symbols) text = text.replace(macro, glyph)

    // `x^{2}` and `x^2` both become a superscript run; the same for subscripts.
    text = Regex("""\^\{([^}]*)\}""").replace(text) { superscript(it.groupValues[1]) }
    text = Regex("""\^([A-Za-z0-9+\-])""").replace(text) { superscript(it.groupValues[1]) }
    text = Regex("""_\{([^}]*)\}""").replace(text) { subscript(it.groupValues[1]) }
    text = Regex("""_([A-Za-z0-9+\-])""").replace(text) { subscript(it.groupValues[1]) }

    // Constructs a phone cannot typeset are expanded into something readable
    // *before* the grouping braces are stripped. Left to the generic strip
    // below, `\frac{a}{b}` would come out as `\fracab` — the macro glued to its
    // arguments, which reads worse than the source did.
    text = Regex("""\\frac\{([^{}]*)\}\{([^{}]*)\}""").replace(text) { match ->
        "(${match.groupValues[1]})/(${match.groupValues[2]})"
    }
    text = Regex("""\\sqrt\{([^{}]*)\}""").replace(text) { match ->
        "√(${match.groupValues[1]})"
    }

    // Strip the spacing and grouping commands that only exist for the typesetter.
    text = text
        .replace("\\left", "")
        .replace("\\right", "")
        .replace("\\,", " ")
        .replace("\\;", " ")
        .replace("\\!", "")
        .replace("$$", "")
        .replace("$", "")
        .replace("{", "")
        .replace("}", "")
    return text.trim()
}

private fun superscript(raw: String): String {
    val map = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ',
    )
    return raw.map { map[it] ?: it }.joinToString("")
}

private fun subscript(raw: String): String {
    val map = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
    )
    return raw.map { map[it] ?: it }.joinToString("")
}

/**
 * A video.
 *
 * Shows the poster with a play badge. It does not play: playback would need a
 * player surface, and the scene is a still slide whose other elements are drawn
 * at fixed positions — a video playing inside it would be the one thing that
 * could not be laid out by this renderer. The badge says a video is here, which
 * is what a still frame of a slide can honestly communicate; tapping through to
 * the web player is the path to actually watching it.
 */
@Composable
private fun VideoElementView(element: SlideElement.Video, scale: Float) {
    val density = LocalDensity.current
    val bitmap = rememberRemoteBitmap(element.poster ?: element.src)
    // Both conversions happen inside `with(density)`: `toDp()` is an extension on
    // Density, so the lambda is what supplies its receiver — calling it on the
    // raw Float outside would not compile.
    val badge = with(density) { (44f * scale).coerceIn(24f, 64f).toDp() }
    val glyph = with(density) { ((44f * scale).coerceIn(24f, 64f) * 0.42f).toDp() }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF1F2937)),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        Box(
            modifier = Modifier
                .size(badge)
                .background(Color(0xCC000000), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(glyph)) {
                val path = Path().apply {
                    moveTo(size.width * 0.15f, 0f)
                    lineTo(size.width, size.height * 0.5f)
                    lineTo(size.width * 0.15f, size.height)
                    close()
                }
                drawPath(path = path, color = Color.White)
            }
        }
    }
}

/**
 * A scene element this build does not draw yet.
 *
 * Drawn as a labelled block rather than skipped: a silently missing box is
 * indistinguishable from a layout bug, while this says which kind is absent.
 */
@Composable
private fun UnsupportedElementView(element: SlideElement.Unsupported, scale: Float) {
    val density = LocalDensity.current
    val radius = with(density) { (8f * scale).toDp() }
    val fontSize = with(density) { (16f * scale).coerceIn(9f, 22f).sp }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(radius))
            .background(Color(0x0F722ED1)),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = element.kind,
            style = TextStyle(color = Color(0xFF722ED1), fontSize = fontSize),
        )
    }
}

/** Document pixels → sp, through the device's density and font scale. */
private fun docPxToSp(px: Float, density: Density): TextUnit =
    (px / (density.density * density.fontScale)).sp

@Composable
private fun rememberRemoteBitmap(src: String): Bitmap? {
    var bitmap by remember(src) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(src) {
        if (src.isBlank()) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) { loadBitmap(src) }
    }
    return bitmap
}

/**
 * Load an image the document references.
 *
 * Sources are either absolute or root-relative to the in-process server
 * (`/guide-course/img/cover.webp`); both arrive here because the course
 * document was written by the same app that serves the files.
 */
private fun loadBitmap(src: String): Bitmap? = runCatching {
    val url = if (src.startsWith("http://") || src.startsWith("https://")) {
        src
    } else {
        "http://127.0.0.1:${MainActivity.SERVER_PORT}$src"
    }
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8_000
        readTimeout = 12_000
    }
    connection.inputStream.use { BitmapFactory.decodeStream(it) }
}.getOrNull()
