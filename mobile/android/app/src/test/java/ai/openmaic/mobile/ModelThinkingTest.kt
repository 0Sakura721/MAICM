package ai.openmaic.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The thinking row's two pure halves: reading the server's view, and turning a
 * tap into the body the server accepts.
 *
 * Both are worth testing away from a device because both have a failure mode
 * that looks like success on screen. A parse that picks the vendor's default
 * instead of the saved level draws a control in the wrong position, and the
 * next tap then *changes* the setting the user only meant to look at. A body
 * that drops the assignment's other fields (a fallback model, an agent
 * transport) saves cleanly and silently unfixes something else.
 *
 * The fixtures below are trimmed real responses: the slot tree, the provider
 * list and the model's `capabilities.thinking` exactly as
 * `lib/server/model-config/settings.ts` serialises them.
 */
class ModelThinkingTest {

    /** A view for one model, with whatever `thinking` object the vendor gives it. */
    private fun view(
        thinking: String?,
        assignment: String = "\"deepseek:deepseek-flash\"",
        locked: Boolean = false,
        revision: String = "7",
    ): String {
        val capabilities = if (thinking == null) "{}" else """{"thinking":$thinking}"""
        return """
            {
              "revision": $revision,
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
                          "capabilities": $capabilities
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
                  "locked": $locked,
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
    }

    private val deepseekEffort = """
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

    @Test
    fun `an effort model offers its own levels and the saved one`() {
        // Saved as max: the row must show max, not the vendor default (high).
        val state = parseModelThinking(
            view(
                deepseekEffort,
                assignment = """{"model":"deepseek:deepseek-flash","thinking":{"mode":"enabled","effort":"max"}}""",
            ),
        )
        assertNotNull(state)
        assertTrue(state!!.available)
        assertEquals("effort", state.control)
        assertEquals(listOf("none", "high", "max"), state.values)
        assertEquals("max", state.current)
        assertEquals("deepseek:deepseek-flash", state.modelRef)
        assertEquals("DeepSeek V4 Flash", state.modelLabel)
        assertEquals(7, state.revision ?: -1)
    }

    @Test
    fun `an unset effort follows the vendor default`() {
        // A plain string assignment carries no thinking, so nothing has been
        // chosen yet. Showing `high` (the default) means the row agrees with
        // what the server would send, rather than showing the first level and
        // claiming the user picked "off".
        val state = parseModelThinking(view(deepseekEffort))!!
        assertEquals("high", state.current)
    }

    @Test
    fun `a model without thinking says so instead of drawing an empty row`() {
        val state = parseModelThinking(view(null))!!
        assertTrue(!state.available)
        assertNotNull(state.note)
        assertTrue(state.note!!.isNotBlank())
        // Nothing to draw: no levels, and a body that would be refused anyway.
        assertNull(modelThinkingChangeBody(state, "high"))
    }

    @Test
    fun `a locked slot cannot be changed`() {
        val state = parseModelThinking(view(deepseekEffort, locked = true))!!
        assertTrue(!state.available)
        assertNull(modelThinkingChangeBody(state, "max"))
    }

    @Test
    fun `no assigned model is an instruction, not an empty row`() {
        val json = """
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
        """.trimIndent()
        val state = parseModelThinking(json)!!
        assertTrue(!state.available)
        assertTrue(state.note!!.contains("课程模型"))
    }

    @Test
    fun `a body that is not json is null rather than a crash`() {
        assertNull(parseModelThinking("<html>404</html>"))
        assertNull(parseModelThinking(""))
    }

    @Test
    fun `a change keeps the fields it does not touch`() {
        // The web control merges the same way (`thinkingChange` keeps
        // `{...rest, model}`): a fallback model must survive a level change, or
        // adjusting the thinking strength would quietly remove the safety net.
        val state = parseModelThinking(
            view(
                deepseekEffort,
                assignment = """{"model":"deepseek:deepseek-flash","fallback":"openai:gpt-5.5","thinking":{"mode":"enabled","effort":"high"}}""",
            ),
        )!!
        val body = JSONObject(modelThinkingChangeBody(state, "max")!!)
        assertEquals(7, body.getInt("revision"))
        val change = body.getJSONObject("change")
        assertEquals("slots", change.getString("kind"))
        val assignment = change.getJSONObject("set").getJSONObject("llm")
        assertEquals("deepseek:deepseek-flash", assignment.getString("model"))
        assertEquals("openai:gpt-5.5", assignment.getString("fallback"))
        assertEquals("max", assignment.getJSONObject("thinking").getString("effort"))
    }

    @Test
    fun `turning an effort model off sends mode disabled`() {
        // DeepSeek's adapter maps both `mode: disabled` and `effort: none` to
        // the same request, but `mode` is the field the schema documents for
        // "off": sending both leaves two statements of intent.
        val state = parseModelThinking(view(deepseekEffort))!!
        val assignment = JSONObject(modelThinkingChangeBody(state, "none")!!)
            .getJSONObject("change").getJSONObject("set").getJSONObject("llm")
        val thinking = assignment.getJSONObject("thinking")
        assertEquals("disabled", thinking.getString("mode"))
        assertEquals("none", thinking.getString("effort"))
    }

    @Test
    fun `a toggle model sends the mode it was given`() {
        val toggle = """
            {
              "control": "toggle",
              "requestAdapter": "anthropic",
              "defaultMode": "disabled",
              "toggleable": true,
              "budgetAdjustable": false,
              "defaultEnabled": false
            }
        """.trimIndent()
        val state = parseModelThinking(view(toggle))!!
        assertEquals(listOf("disabled", "enabled"), state.values)
        assertEquals("disabled", state.current)
        val assignment = JSONObject(modelThinkingChangeBody(state, "enabled")!!)
            .getJSONObject("change").getJSONObject("set").getJSONObject("llm")
        assertEquals("enabled", assignment.getJSONObject("thinking").getString("mode"))
    }

    @Test
    fun `a budget model carries the number and the mode`() {
        val budgeted = """
            {
              "control": "toggle-budget",
              "requestAdapter": "qwen",
              "budgetRange": {"min": 0, "max": 81920, "step": 1024, "disableValue": 0},
              "defaultMode": "enabled",
              "toggleable": true,
              "budgetAdjustable": true,
              "defaultEnabled": true
            }
        """.trimIndent()
        val state = parseModelThinking(
            view(
                budgeted,
                assignment = """{"model":"deepseek:deepseek-flash","thinking":{"mode":"enabled","budgetTokens":8192}}""",
            ),
        )!!
        assertEquals(8192, state.budget ?: -1)
        assertEquals(0, state.budgetMin ?: -1)
        assertEquals(81920, state.budgetMax ?: -1)
        assertEquals(1024, state.budgetStep ?: -1)

        // A new number is sent with the current mode, so stepping the budget
        // cannot switch thinking off as a side effect.
        val assignment = JSONObject(modelThinkingChangeBody(state, state.current, 9216)!!)
            .getJSONObject("change").getJSONObject("set").getJSONObject("llm")
        val thinking = assignment.getJSONObject("thinking")
        assertEquals("enabled", thinking.getString("mode"))
        assertEquals(9216, thinking.getInt("budgetTokens"))
    }

    @Test
    fun `stepping the budget stays inside the declared range`() {
        val budgeted = """
            {
              "control": "budget-only",
              "requestAdapter": "siliconflow",
              "budgetRange": {"min": 128, "max": 32768, "step": 1024},
              "defaultBudgetTokens": 4096,
              "defaultMode": "enabled",
              "toggleable": false,
              "budgetAdjustable": true,
              "defaultEnabled": true
            }
        """.trimIndent()
        val state = parseModelThinking(
            view(
                budgeted,
                assignment = """{"model":"deepseek:deepseek-flash","thinking":{"mode":"enabled","budgetTokens":128}}""",
            ),
        )!!
        // Already at the floor: stepping down must not produce 0 or a negative
        // number, which the schema (`positive`) would refuse with a message
        // about the field rather than about the tap.
        assertNull(modelThinkingChangeBody(state, state.current, 128 - 1024))
    }

    @Test
    fun `the host writes once per tap and reports the answer`() {
        // A fast double tap against the same revision would 409 on the second
        // write for a reason the user did nothing to cause, so the host refuses
        // to start a second write while one is in flight.
        val sent = mutableListOf<String>()
        val host = ModelThinkingHost { sent.add(it) }
        host.accept(view(deepseekEffort))
        host.saveThinking("max")
        host.saveThinking("none")
        assertEquals(1, sent.size)
        assertTrue(host.saving)

        // The answer adopts the new view, which re-enables the control.
        host.saved(
            view(
                deepseekEffort,
                assignment = """{"model":"deepseek:deepseek-flash","thinking":{"mode":"enabled","effort":"max"}}""",
            ),
        )
        assertEquals("max", host.state?.current)
        assertTrue(!host.saving)
    }

    @Test
    fun `a failed read leaves a sentence and no stale value`() {
        val host = ModelThinkingHost { }
        host.load()
        assertTrue(host.loading)
        host.fail("HTTP 500")
        assertTrue(!host.loading)
        assertEquals("HTTP 500", host.message)
        assertNull(host.state)
    }
}
