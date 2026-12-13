package ai.openmaic.mobile

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The settings screen with the thinking row on it, composed for real.
 *
 * The parser tests in `ModelThinkingTest` prove the row's data is right; this
 * proves the row can be drawn with that data. The failures it catches are the
 * ones a parser test cannot see: a level label that crashes `Text`, a
 * `return@Column` that leaves the rest of the screen unrendered, a tap wired to
 * the wrong segment.
 *
 * `w480dp-h1600dp` for the same reason `ScreenRenderTest` uses it: this screen
 * scrolls, and a node below the fold is "exists but is not displayed".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1600dp")
class SettingsThinkingRowTest {

    @get:Rule
    val compose = createComposeRule()

    private val initial = SettingsState(
        allowLocalNetworks = false,
        autoCheckUpdates = true,
        channel = DeviceSettings.CHANNEL_PREVIEW,
        versionName = "1.6.3-m4",
    )

    private fun view(
        thinking: String,
        assignment: String = """{"model":"deepseek:deepseek-flash","thinking":{"mode":"enabled","effort":"high"}}""",
    ): String = """
        {
          "revision": 3,
          "allowUserKeys": true,
          "presets": [],
          "providers": [
            {
              "id": "deepseek",
              "preset": "deepseek",
              "presetName": "DeepSeek",
              "source": "workspace",
              "capabilities": {
                "chat": {
                  "models": [
                    {
                      "id": "deepseek-flash",
                      "name": "DeepSeek V4 Flash",
                      "capabilities": {"thinking": $thinking}
                    }
                  ]
                }
              }
            }
          ],
          "slots": [
            {
              "slot": "llm",
              "parent": null,
              "capability": "chat",
              "configOnly": false,
              "locked": false,
              "source": {"kind": "workspace"},
              "assignment": $assignment,
              "effective": {
                "status": "assigned",
                "resolvedAt": "llm",
                "source": "workspace",
                "providerId": "deepseek",
                "modelId": "deepseek-flash",
                "presetId": "deepseek",
                "registryId": "deepseek",
                "providerSource": "workspace"
              }
            }
          ]
        }
    """.trimIndent()

    private val effort = """
        {
          "control": "effort",
          "requestAdapter": "deepseek",
          "effortValues": ["none", "high", "max"],
          "defaultEffort": "high",
          "defaultMode": "enabled",
          "toggleable": true,
          "budgetAdjustable": true,
          "defaultEnabled": true
        }
    """.trimIndent()

    private fun mount(host: ModelThinkingHost) {
        compose.setContent {
            MiuixTheme(colors = maicmColors()) {
                SettingsScreen(
                    initial = initial,
                    thinking = host,
                    onCancel = {},
                    onSave = {},
                    onCheckNow = {},
                )
            }
        }
    }

    @Test
    fun `the row draws the model and its levels`() {
        val host = ModelThinkingHost { }
        host.accept(view(effort))
        mount(host)

        compose.onNodeWithText("DeepSeek V4 Flash").assertIsDisplayed()
        compose.onNodeWithText("deepseek:deepseek-flash").assertIsDisplayed()
        // Each level is drawn, including the one that means "off": a user who
        // wants DeepSeek to stop thinking has to be able to see that choice.
        compose.onNodeWithText("关闭").assertIsDisplayed()
        compose.onNodeWithText("高").assertIsDisplayed()
        compose.onNodeWithText("最大").assertIsDisplayed()
        // The rest of the screen is still below it — a `return@Column` that
        // escaped the branch would drop these.
        compose.onNodeWithText("允许访问局域网模型服务").assertIsDisplayed()
    }

    @Test
    fun `tapping a level writes that level`() {
        val sent = mutableListOf<String>()
        val host = ModelThinkingHost { sent.add(it) }
        host.accept(view(effort))
        mount(host)

        compose.onNodeWithText("最大").performClick()
        compose.waitForIdle()

        assertEquals(1, sent.size)
        // The body is what the server validates, so the check is on it rather
        // than on the visible state, which only changes once the write answers.
        val body = sent.single()
        assertTrue(body.contains("\"effort\":\"max\""))
        assertTrue(body.contains("\"revision\":3"))
    }

    @Test
    fun `a workspace with no model says so instead of drawing an empty control`() {
        val host = ModelThinkingHost { }
        host.accept(
            """
            {
              "revision": 1,
              "allowUserKeys": true,
              "presets": [],
              "providers": [],
              "slots": [
                {
                  "slot": "llm",
                  "parent": null,
                  "capability": "chat",
                  "configOnly": false,
                  "locked": false,
                  "source": {"kind": "unconfigured"},
                  "effective": {"status": "unassigned"}
                }
              ]
            }
            """.trimIndent(),
        )
        mount(host)

        // The instruction, not a blank gap: this is the state a fresh install
        // is in, and it is the one where a user most needs to be told the next
        // step rather than shown nothing.
        compose.onNodeWithText("还没有设置课程模型。先在「网页版」里填一个服务商和模型。")
            .assertIsDisplayed()
        // The rest of the settings screen is still there.
        compose.onNodeWithText("允许访问局域网模型服务").assertIsDisplayed()
    }

    @Test
    fun `a failed read shows the reason and keeps the rest of the screen`() {
        val host = ModelThinkingHost { }
        host.load()
        host.fail("HTTP 500")
        mount(host)

        compose.onNodeWithText("HTTP 500").assertIsDisplayed()
        compose.onNodeWithText("允许访问局域网模型服务").assertIsDisplayed()
    }
}
