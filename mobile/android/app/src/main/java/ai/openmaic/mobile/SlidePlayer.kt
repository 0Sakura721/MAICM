package ai.openmaic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * A slide, drawn entirely on the device.
 *
 * This screen exists to replace a WebView load with a Compose frame: the scene
 * list is already parsed (see [SceneRow.slide]), so opening a slide costs a
 * recomposition rather than a network round trip through the classroom route.
 *
 * The chrome mirrors the web player's native bars — back, course name, `3 / 12`
 * on top; previous, scene title, next at the bottom — because the two players
 * sit in the same navigation stack and must not change shape as you cross from
 * one to the other.
 */
@Composable
internal fun SlidePlayerScreen(
    courseTitle: String,
    scenes: List<SceneRow>,
    index: Int,
    onBack: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val scene = scenes.getOrNull(index)

    Column(modifier = Modifier.fillMaxSize().background(Color.White)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = 2.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChevronTarget(pointsLeft = true, enabled = true, large = true, onClick = onBack)
            Text(
                text = courseTitle.ifEmpty { "课程" },
                style = MiuixTheme.textStyles.headline1,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = if (scenes.isEmpty()) "" else "${index + 1} / ${scenes.size}",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFFF4F4F6)),
            contentAlignment = Alignment.Center,
        ) {
            val slide = scene?.slide
            if (slide != null) {
                SlideCanvasView(
                    canvas = slide,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 10.dp),
                )
            } else {
                Text(
                    text = "这个场景需要网页版",
                    style = MiuixTheme.textStyles.body1,
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))
        Row(
            modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChevronTarget(pointsLeft = true, enabled = index > 0, onClick = onPrev)
            Text(
                text = scene?.title ?: "",
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            ChevronTarget(
                pointsLeft = false,
                enabled = index < scenes.lastIndex,
                onClick = onNext,
            )
        }
    }
}
