package ai.openmaic.mobile

import android.content.Context
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The player's chrome, drawn natively above and below the one thing the
 * WebView keeps: the canvas.
 *
 * Why two bars instead of one overlay: a full-screen ComposeView would eat
 * every touch destined for the canvas. These are two narrow views at the top
 * and bottom edges, with nothing in between — the WebView is inset to sit
 * exactly in that gap, so a tap in the middle reaches the scene itself.
 *
 * Everything shown here comes from the page. The scene counter, the prev/next
 * availability and the transport state are reported by `EmbedBridge` (which the
 * page runs when `?embed=1`), because the native side never loads the course
 * document — it only maps what the classroom already knows. The buttons call
 * back into the same `gatedSceneSwitch` / `handlePlayPause` the page's own
 * controls use.
 *
 * The play/pause button lives here rather than in the page because `?embed=1`
 * hides `.mobile-canvas-chrome` by CSS, and that strip is where the web one
 * lives. Without this button a slide started from here can never be paused
 * again. Re-hosting the single control is the trade: un-hiding the strip would
 * bring back the double chrome the embed mode exists to remove.
 */
class PlayerChromeHost(context: Context) {

    private var courseTitle by mutableStateOf("")
    private var sceneTitle by mutableStateOf("")
    private var index by mutableStateOf(0)
    private var total by mutableStateOf(0)
    private var canPrev by mutableStateOf(false)
    private var canNext by mutableStateOf(false)
    private var playing by mutableStateOf(false)
    private var canPlay by mutableStateOf(false)

    /** Invoked by the top bar's back arrow: leave the player, keep the course. */
    var onBack: Runnable? = null
    var onPrev: Runnable? = null
    var onNext: Runnable? = null
    var onTogglePlay: Runnable? = null

    /**
     * Heights in dp, including the 1dp divider, so the activity insets the
     * WebView by exactly the space these occupy. Kept as plain numbers rather
     * than measured at runtime: the bars are fixed-height by design, and a
     * measured value would arrive a frame too late (the page would paint under
     * the bar once on every entry).
     */
    val topHeightDp = 57
    val bottomHeightDp = 61

    val topBar: ComposeView = ComposeView(context).apply {
        setContent {
            MiuixTheme(colors = maicmColors()) {
                PlayerTopBar(
                    title = courseTitle,
                    index = index,
                    total = total,
                    onBack = { onBack?.run() },
                )
            }
        }
    }

    val bottomBar: ComposeView = ComposeView(context).apply {
        setContent {
            MiuixTheme(colors = maicmColors()) {
                PlayerBottomBar(
                    sceneTitle = sceneTitle,
                    canPrev = canPrev,
                    canNext = canNext,
                    canPlay = canPlay,
                    playing = playing,
                    onPrev = { onPrev?.run() },
                    onNext = { onNext?.run() },
                    onTogglePlay = { onTogglePlay?.run() },
                )
            }
        }
    }

    /** The course name the top bar shows; the shell already knows it. */
    fun updateCourseTitle(title: String) {
        courseTitle = title
    }

    /**
     * Receive `{ index, total, title, canPrev, canNext, playing, canPlay }` from
     * `EmbedBridge`.
     *
     * Called on the UI thread by the activity. A malformed report is dropped:
     * this runs while the user is navigating, and an exception here would take
     * down the app over a cosmetic label.
     */
    fun onSceneJson(json: String) {
        if (json.isEmpty()) return
        try {
            val obj = JSONObject(json)
            sceneTitle = obj.optString("title", "")
            index = obj.optInt("index", 0)
            total = obj.optInt("total", 0)
            canPrev = obj.optBoolean("canPrev", false)
            canNext = obj.optBoolean("canNext", false)
            playing = obj.optBoolean("playing", false)
            canPlay = obj.optBoolean("canPlay", false)
        } catch (_: Exception) {
            // Ignored on purpose.
        }
    }

    /** Reset when a different course starts playing. */
    fun reset(courseTitle: String) {
        this.courseTitle = courseTitle
        sceneTitle = ""
        index = 0
        total = 0
        canPrev = false
        canNext = false
        // Nothing is running until the page says so; a stale `playing` here
        // would draw a pause glyph over a scene that has not started.
        playing = false
        canPlay = false
    }

    fun setVisible(visible: Boolean) {
        val state = if (visible) View.VISIBLE else View.GONE
        topBar.visibility = state
        bottomBar.visibility = state
    }
}

private val PlayerDivider = Color(0xFFEBEBEB)
private val PlayerMuted = Color(0xFF8E8E93)
private val PlayerDisabled = Color(0xFFC7C7CC)
private val PlayerAccent = Color(0xFF722ED1)

@Composable
private fun PlayerTopBar(title: String, index: Int, total: Int, onBack: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth().background(Color.White)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = 2.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChevronTarget(pointsLeft = true, enabled = true, large = true, onClick = onBack)
            Text(
                text = title.ifEmpty { "课程" },
                style = MiuixTheme.textStyles.headline1,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = if (total > 0) "${(index + 1).coerceAtMost(total)} / $total" else "",
                style = MiuixTheme.textStyles.footnote1,
                color = PlayerMuted,
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(PlayerDivider))
    }
}

@Composable
private fun PlayerBottomBar(
    sceneTitle: String,
    canPrev: Boolean,
    canNext: Boolean,
    canPlay: Boolean,
    playing: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().background(Color.White)) {
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(PlayerDivider))
        Row(
            modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChevronTarget(pointsLeft = true, enabled = canPrev, onClick = onPrev)
            Text(
                text = sceneTitle,
                style = MiuixTheme.textStyles.body1,
                color = PlayerMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            // The transport `?embed=1` hides with the rest of the web control
            // strip, re-hosted here.
            //
            // Rendered even when the scene has no transport, disabled rather
            // than removed: a slot that appears only on slides would shift the
            // title and the right chevron every time the user turns a page, and
            // the disabled tint is already this bar's way of saying "not here".
            PlayPauseTarget(
                enabled = canPlay,
                playing = playing,
                onClick = onTogglePlay,
            )
            ChevronTarget(pointsLeft = false, enabled = canNext, onClick = onNext)
        }
    }
}

/**
 * Play / pause, drawn rather than imported for the same reason as the chevrons.
 *
 * The glyph follows `playing` from the page rather than a local flag: the
 * engine can stop on its own (end of scene, a live session taking over), and a
 * button that trusted its own last tap would then claim the wrong state.
 */
@Composable
private fun PlayPauseTarget(enabled: Boolean, playing: Boolean, onClick: () -> Unit) {
    val tint = if (enabled) PlayerAccent else PlayerDisabled
    Box(
        modifier = Modifier
            .size(56.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            if (playing) {
                val barWidth = size.width * 0.28f
                val gap = size.width * 0.20f
                drawRect(
                    color = tint,
                    topLeft = Offset(0f, 0f),
                    size = Size(barWidth, size.height),
                )
                drawRect(
                    color = tint,
                    topLeft = Offset(barWidth + gap, 0f),
                    size = Size(barWidth, size.height),
                )
            } else {
                val path = Path().apply {
                    moveTo(size.width * 0.22f, 0f)
                    lineTo(size.width, size.height * 0.5f)
                    lineTo(size.width * 0.22f, size.height)
                    close()
                }
                drawPath(path = path, color = tint)
            }
        }
    }
}

/**
 * A chevron with a touch target.
 *
 * Drawn rather than imported: the shell has no icon dependency, and a two-line
 * path is smaller than any icon set. The disabled tint is the same grey the web
 * uses for unavailable controls, so the two surfaces agree on what "cannot go
 * further" looks like.
 */
@Composable
internal fun ChevronTarget(
    pointsLeft: Boolean,
    enabled: Boolean,
    large: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (enabled) PlayerAccent else PlayerDisabled
    Box(
        modifier = Modifier
            .size(if (large) 48.dp else 56.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(if (large) 20.dp else 22.dp)) {
            val width = size.width
            val height = size.height
            val path = Path().apply {
                if (pointsLeft) {
                    moveTo(width * 0.64f, height * 0.18f)
                    lineTo(width * 0.30f, height * 0.50f)
                    lineTo(width * 0.64f, height * 0.82f)
                } else {
                    moveTo(width * 0.36f, height * 0.18f)
                    lineTo(width * 0.70f, height * 0.50f)
                    lineTo(width * 0.36f, height * 0.82f)
                }
            }
            drawPath(
                path = path,
                color = tint,
                style = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}
