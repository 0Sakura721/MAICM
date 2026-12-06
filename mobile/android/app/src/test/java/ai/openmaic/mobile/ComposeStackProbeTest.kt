package ai.openmaic.mobile

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Proves the composition actually runs on the JVM.
 *
 * This is a probe, not a coverage test: it exists so the rest of the UI suite can
 * assume a working Compose + Robolectric + Miuix stack. If it fails, the failure
 * is about the toolchain, not about the screen — which is worth knowing before
 * writing twenty tests against it.
 *
 * `sdk = 35` rather than the project's compileSdk 37: Robolectric ships
 * instrumented runtime jars per platform level, and 35 is the newest one this
 * version documents support for. The composables under test do not branch on the
 * platform version.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComposeStackProbeTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a composable renders and is queryable`() {
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                Box {
                    Text("MAICM")
                }
            }
        }
        compose.onNodeWithText("MAICM").assertIsDisplayed()
    }
}
