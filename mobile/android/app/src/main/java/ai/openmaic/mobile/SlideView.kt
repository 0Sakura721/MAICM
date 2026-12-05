package ai.openmaic.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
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
