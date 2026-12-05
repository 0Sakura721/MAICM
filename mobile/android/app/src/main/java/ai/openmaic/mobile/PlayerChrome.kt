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
 * Everything shown here comes from the page. The scene counter and the
 * prev/next availability are reported by `EmbedBridge` (which the page runs
 * when `?embed=1`), because the native side never loads the course document —
 * it only maps what the classroom already knows. The buttons call back into
 * the same `gatedSceneSwitch` the page's own controls use.
 */
class PlayerChromeHost(context: Context) {

    private var courseTitle by mutableStateOf("")
    private var sceneTitle by mutableStateOf("")
    private var index by mutableStateOf(0)
    private var total by mutableStateOf(0)
    private var canPrev by mutableStateOf(false)
    private var canNext by mutableStateOf(false)

    /** Invoked by the top bar's back arrow: leave the player, keep the course. */
    var onBack: Runnable? = null
    var onPrev: Runnable? = null
    var onNext: Runnable? = null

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
                    onPrev = { onPrev?.run() },
                    onNext = { onNext?.run() },
                )
            }
        }
    }

    /** The course name the top bar shows; the shell already knows it. */
    fun updateCourseTitle(title: String) {
        courseTitle = title
    }

    /**
     * Receive `{ index, total, title, canPrev, canNext }` from `EmbedBridge`.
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
    onPrev: () -> Unit,
    onNext: () -> Unit,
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
            ChevronTarget(pointsLeft = false, enabled = canNext, onClick = onNext)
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
