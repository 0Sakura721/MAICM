package ai.openmaic.mobile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * The thinking-strength control, drawn natively instead of behind "网页版".
 *
 * Until this file existed the only way to change a course model's reasoning
 * depth on a phone was to leave the native shell, open the WebView, find the
 * settings gear and open 课程模型配置. That is a strange detour for a switch
 * that changes what every generated course looks like, so the shell now reads
 * the same server view (`GET /api/model-config`) and writes the same change
 * (`PUT`, `{kind:'slots'}`) the web control writes.
 *
 * What it deliberately does NOT do is reimplement the picker: choosing a
 * provider, a key and a model still belongs to the web screen, which has a
 * keyboard and a form. This is one row per course model: its name, and the
 * levels the vendor's API accepts for it.
 *
 * The shape of the control comes from the server, not from a table here: a
 * model's `capabilities.thinking.control` says whether it takes an effort
 * (`none/high/max` for DeepSeek), a level (Gemini), a plain on/off, or a token
 * budget. Hard-coding that list would drift the day a model is added.
 */

/** The slot this control edits: the course model every stage follows by default. */
internal const val THINKING_SLOT = "llm"

/**
 * One course model's thinking settings, as the settings view describes them.
 *
 * `assignmentJson` is the slot's own assignment verbatim, kept as text so this
 * stays a plain value: a thinking change has to keep the fields it does not
 * touch (a fallback model, an agent transport), and re-serialising only the
 * parts this screen knows would silently drop them.
 */
// Public rather than `internal`: `ModelThinkingHost.state` is a public property,
// and Kotlin refuses a public declaration that exposes an internal type
// ("'public' property exposes its 'internal' type"). The class is a value with
// no behaviour, so widening it costs nothing.
data class ModelThinkingState(
    val revision: Int?,
    val available: Boolean,
    val locked: Boolean,
    val modelLabel: String,
    val modelRef: String,
    val providerId: String,
    val modelId: String,
    /** `effort`, `level`, `toggle`, `mode`, `toggle-budget`, `budget-only`, or `none`. */
    val control: String,
    /** The choices the segmented control offers, in the vendor's order. */
    val values: List<String>,
    val current: String,
    val budgetMin: Int?,
    val budgetMax: Int?,
    val budgetStep: Int?,
    val budget: Int?,
    val assignmentJson: String?,
    /** Why the control cannot be used, when it cannot. */
    val note: String?,
)

private fun unavailable(revision: Int?, note: String) = ModelThinkingState(
    revision = revision,
    available = false,
    locked = false,
    modelLabel = "",
    modelRef = "",
    providerId = "",
    modelId = "",
    control = "none",
    values = emptyList(),
    current = "",
    budgetMin = null,
    budgetMax = null,
    budgetStep = null,
    budget = null,
    assignmentJson = null,
    note = note,
)

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONObject.strings(key: String): List<String> {
    val array = optJSONArray(key) ?: return emptyList()
    // A lambda, not `String::isNotEmpty`: that is an extension on CharSequence,
    // and a reference to it resolves less obviously than the call.
    return (0 until array.length()).mapNotNull { index ->
        array.optString(index).takeIf { it.isNotEmpty() }
    }
}

/**
 * Read the settings view into the one row this screen draws.
 *
 * Returns null only for a body that is not JSON at all. Every other awkward
 * case — no slot, no model assigned, a model the catalogue describes without
 * thinking — comes back as `available = false` with a sentence saying why,
 * because a silently missing row is indistinguishable from a broken screen.
 */
internal fun parseModelThinking(json: String): ModelThinkingState? {
    val root = try {
        JSONObject(json)
    } catch (_: Exception) {
        return null
    }
    val revision = if (root.isNull("revision")) null else root.optInt("revision")
    val slot = root.optJSONArray("slots").objects().firstOrNull {
        it.optString("slot") == THINKING_SLOT
    } ?: return unavailable(revision, "这个版本没有可配置的课程模型。")

    if (slot.optBoolean("locked")) {
        return unavailable(revision, "管理员已固定课程模型，不能在这里更改。")
    }

    val effective = slot.optJSONObject("effective")
    if (effective == null || effective.optString("status") != "assigned") {
        return unavailable(revision, "还没有设置课程模型。先在「网页版」里填一个服务商和模型。")
    }
    val providerId = effective.optString("providerId")
    val modelId = effective.optString("modelId")
    if (providerId.isEmpty() || modelId.isEmpty()) {
        return unavailable(revision, "课程模型还没有选定具体模型。")
    }

    val provider = root.optJSONArray("providers").objects().firstOrNull {
        it.optString("id") == providerId
    }
    val model = provider?.optJSONObject("capabilities")?.optJSONObject("chat")
        ?.optJSONArray("models").objects().firstOrNull { it.optString("id") == modelId }
    val label = model?.optString("name").orEmpty().ifEmpty { modelId }

    val thinking = model?.optJSONObject("capabilities")?.optJSONObject("thinking")
    val control = thinking?.optString("control").orEmpty()
    val adapter = thinking?.optString("requestAdapter").orEmpty()
    // The same gate the web control applies: no adapter means nothing to send.
    if (thinking == null || control.isEmpty() || control == "none" ||
        adapter.isEmpty() || adapter == "none"
    ) {
        return unavailable(revision, "这个模型没有可调的思考强度。")
    }

    val assignment = slot.opt("assignment")
    val assignmentJson = when {
        assignment is JSONObject -> assignment.toString()
        assignment is String -> assignment
        else -> null
    }
    // Thinking belongs to an assignment, and the web control says the same: it
    // is offered only where the slot names a model itself. Without this guard a
    // level change would write an explicit assignment where the slot merely
    // followed the server's default, silently pinning a model the user never
    // chose here.
    if (assignmentJson == null) {
        return unavailable(revision, "课程模型用的是服务端默认值。先在「网页版」→ 设置 → 课程模型配置里选一次。")
    }
    val config = (assignment as? JSONObject)?.optJSONObject("thinking")

    val effort = config?.optString("effort").orEmpty()
    val level = config?.optString("level").orEmpty()
    val mode = config?.optString("mode").orEmpty().ifEmpty {
        if (config?.optBoolean("enabled") == true) "enabled" else ""
    }
    val defaultMode = thinking.optString("defaultMode").ifEmpty {
        if (thinking.optBoolean("defaultEnabled", true)) "enabled" else "disabled"
    }
    // `optInt` answers 0 for a key that is absent, so every read is guarded by
    // `has`: a model with no declared budget must show "—", not "0".
    val rangeJson = thinking.optJSONObject("budgetRange")
    val budgetMin = rangeJson?.takeIf { it.has("min") }?.optInt("min")
    val budgetMax = rangeJson?.takeIf { it.has("max") }?.optInt("max")
    val budgetStep = rangeJson?.takeIf { it.has("step") }?.optInt("step")
    val budget = config?.takeIf { it.has("budgetTokens") }?.optInt("budgetTokens")
        ?: if (thinking.has("defaultBudgetTokens")) thinking.optInt("defaultBudgetTokens") else null

    // The levels to offer, and which one is in effect. Both come from the
    // server's description of the model, never from a table kept here: a new
    // model whose vendor adds a level should appear without a code change.
    val levels: Pair<List<String>, String> = when (control) {
        "effort" -> {
            val allowed = thinking.strings("effortValues")
            if (allowed.isEmpty()) return unavailable(revision, "这个模型没有可调的思考强度。")
            allowed to (
                effort.takeIf { it in allowed }
                    ?: thinking.optString("defaultEffort").takeIf { it in allowed }
                    ?: allowed.first()
                )
        }
        "level" -> {
            val allowed = thinking.strings("levelValues")
            if (allowed.isEmpty()) return unavailable(revision, "这个模型没有可调的思考强度。")
            allowed to (
                level.takeIf { it in allowed }
                    ?: thinking.optString("defaultLevel").takeIf { it in allowed }
                    ?: allowed.first()
                )
        }
        "toggle", "mode" -> {
            val allowed =
                if (control == "mode") listOf("disabled", "enabled", "auto")
                else listOf("disabled", "enabled")
            allowed to (mode.takeIf { it.isNotEmpty() && it != "default" } ?: defaultMode)
        }
        "toggle-budget" -> {
            val on = when {
                // A budget of -1 means "let the model decide". The server's
                // schema refuses a non-positive budget, so the state is shown
                // as "on" and `checkedBudget` keeps the number out of the next
                // write.
                budget != null && budget <= 0 -> "enabled"
                mode.isNotEmpty() && mode != "default" -> mode
                else -> defaultMode
            }
            listOf("disabled", "enabled") to on
        }
        // No switch to draw: the number is the whole control.
        "budget-only" -> emptyList<String>() to "enabled"
        else -> return unavailable(revision, "这个模型的思考强度还不能在这里调整。")
    }
    val values = levels.first
    val current = levels.second

    return ModelThinkingState(
        revision = revision,
        available = true,
        locked = false,
        modelLabel = label,
        modelRef = "$providerId:$modelId",
        providerId = providerId,
        modelId = modelId,
        control = control,
        values = values,
        current = current,
        budgetMin = budgetMin,
        budgetMax = budgetMax,
        budgetStep = budgetStep,
        budget = budget,
        assignmentJson = assignmentJson,
        note = null,
    )
}

/**
 * A budget the server will accept, or null when the number is not one.
 *
 * `openmaic.yml`'s schema declares `budgetTokens` as `int().positive()`, and a
 * value outside the model's declared range is refused by the vendor rather than
 * clamped. A stepper cannot produce either case (see `stepBudget`), but a
 * caller passing a number directly can, and the failure would arrive as a
 * message about a field name instead of about the tap that caused it.
 */
private fun checkedBudget(state: ModelThinkingState, requested: Int?): Int? {
    val tokens = requested ?: return null
    if (tokens <= 0) return null
    if (state.budgetMin != null && tokens < state.budgetMin) return null
    if (state.budgetMax != null && tokens > state.budgetMax) return null
    return tokens
}

/** The thinking config a chosen level means, in the shape `openmaic.yml` validates. */
private fun thinkingJsonFor(
    state: ModelThinkingState,
    value: String,
    budget: Int?,
): JSONObject? {
    // A block body, not `= when (...)`: `budget-only` has to bail out of the
    // function when there is no usable number, and Kotlin refuses `return` in a
    // function written with an expression body.
    when (state.control) {
        "effort" -> return JSONObject()
            .put("mode", if (value == "none") "disabled" else "enabled")
            .put("effort", value)
        "level" -> return JSONObject().put("mode", "enabled").put("level", value)
        "toggle", "mode" -> return JSONObject().put("mode", value)
        "toggle-budget" -> {
            val json = JSONObject().put("mode", value)
            // The budget is carried on every change so switching thinking back
            // on restores the number the user last set, not the vendor's
            // default. A number the schema would refuse is left out rather than
            // sent: keeping the mode is the part that matters here.
            checkedBudget(state, budget ?: state.budget)?.let { json.put("budgetTokens", it) }
            return json
        }
        // This control has no mode to fall back on: without a usable number
        // there is nothing to write at all.
        "budget-only" -> return checkedBudget(state, budget ?: state.budget)
            ?.let { JSONObject().put("mode", "enabled").put("budgetTokens", it) }
    }
    return null
}

/**
 * The `PUT /api/model-config` body for one thinking change.
 *
 * Keeps every field of the slot's own assignment except `thinking`, which is
 * replaced — the same merge `thinkingChange` does on the web. Returns null
 * when the change cannot be made (unavailable, locked, or no level offered),
 * so a tap on a disabled control cannot write a half-formed assignment.
 */
internal fun modelThinkingChangeBody(
    state: ModelThinkingState,
    value: String,
    budget: Int? = null,
): String? {
    if (!state.available || state.locked) return null
    val thinking = thinkingJsonFor(state, value, budget) ?: return null

    val assignment = JSONObject()
    // A plain string assignment ("provider:model") carries no other fields, so
    // only an object has anything worth keeping.
    val existing = state.assignmentJson
        ?.takeIf { it.trimStart().startsWith("{") }
        ?.let { runCatching { JSONObject(it) }.getOrNull() }
    if (existing != null) {
        for (key in existing.keys()) {
            if (key != "thinking") assignment.put(key, existing.get(key))
        }
    }
    assignment.put("model", state.modelRef)
    assignment.put("thinking", thinking)

    val change = JSONObject().put("kind", "slots").put("set", JSONObject().put(THINKING_SLOT, assignment))
    return JSONObject()
        .put("revision", if (state.revision == null) JSONObject.NULL else state.revision)
        .put("change", change)
        .toString()
}

/**
 * What the settings screen reads and the activity fills in.
 *
 * Compose state rather than a callback per screen: the answer arrives from the
 * WebView, which runs its `fetch` in the page (the owner cookie is HttpOnly, so
 * a native HTTP client would come back owning nothing). The page hands the JSON
 * to [accept], the state changes, the row above recomposes — no view lookup and
 * no manual re-render.
 *
 * `send` performs the write: the activity hands it to the page, which owns the
 * cookie. The merge itself happens here, in [modelThinkingChangeBody], so it can
 * be tested without a device.
 */
class ModelThinkingHost(private val send: (String) -> Unit) {
    // Backing properties with read-only accessors, not `var ... by ... private
    // set`: Kotlin refuses a private setter on a delegated property ("private
    // setters are not allowed for delegated properties"), and these have to be
    // delegated to be Compose state. The public `val`s become `getState()` and
    // friends for the Java side, which is all it needs.
    private var current by mutableStateOf<ModelThinkingState?>(null)
    private var inFlight by mutableStateOf(false)
    private var writeInFlight by mutableStateOf(false)
    private var note by mutableStateOf<String?>(null)

    val state: ModelThinkingState? get() = current
    val loading: Boolean get() = inFlight
    val saving: Boolean get() = writeInFlight
    val message: String? get() = note

    /** Starting a read: the row shows "正在读取…" instead of the last value. */
    fun load() {
        inFlight = true
        note = null
    }

    /** `GET /api/model-config` answered. */
    fun accept(json: String) {
        inFlight = false
        val parsed = parseModelThinking(json)
        if (parsed == null) {
            note = "读取模型设置失败。"
            return
        }
        current = parsed
        note = null
    }

    /** The read failed, or the page was not ready to make it. */
    fun fail(reason: String) {
        inFlight = false
        note = reason
    }

    /** `PUT` answered with the new view: adopt it, revision included. */
    fun saved(json: String) {
        writeInFlight = false
        val parsed = parseModelThinking(json)
        if (parsed == null) {
            note = "设置已保存，但读回时解析失败。"
            return
        }
        current = parsed
        note = null
    }

    fun saveFailed(reason: String) {
        writeInFlight = false
        note = reason
    }

    /**
     * Apply one level. Ignored while another write is in flight, so a fast
     * double tap cannot send two changes against the same revision — the
     * second would 409 for a reason the user did nothing to cause.
     */
    fun saveThinking(value: String, budget: Int? = null) {
        if (writeInFlight || inFlight) return
        val body = modelThinkingChangeBody(current ?: return, value, budget) ?: return
        writeInFlight = true
        note = null
        send(body)
    }

    /** The budget the stepper may move to, clamped to the model's range. */
    fun stepBudget(delta: Int) {
        val shown = current ?: return
        if (!shown.available || shown.locked) return
        val step = shown.budgetStep?.takeIf { it > 0 } ?: 1024
        val min = shown.budgetMin ?: 0
        val max = shown.budgetMax ?: Int.MAX_VALUE
        val from = shown.budget ?: (shown.budgetMin ?: step)
        val next = (from + step * delta).coerceIn(min, max)
        if (next == from) return
        saveThinking(shown.current, next)
    }
}
