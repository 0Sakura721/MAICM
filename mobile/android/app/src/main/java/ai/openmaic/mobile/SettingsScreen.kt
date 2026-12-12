package ai.openmaic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * What the settings screen shows and edits.
 *
 * Kept as a plain state holder rather than letting the screen read
 * [DeviceSettings] directly: the screen is a view, and the three switches have
 * a save step — reading them per-recomposition would make an abandoned edit
 * look applied, and Cancel has to mean cancel.
 *
 * `allowLocalNetworks` is the one switch that does not take effect until the
 * next launch (the server reads it once at boot), which is why the label says so
 * instead of letting the user wonder why nothing changed.
 */
data class SettingsState(
    val allowLocalNetworks: Boolean,
    val autoCheckUpdates: Boolean,
    val channel: String,
    val versionName: String,
)

/** Read the current stored settings. Called once by the activity. */
fun readSettingsState(context: android.content.Context, versionName: String): SettingsState =
    SettingsState(
        allowLocalNetworks = DeviceSettings.readAllowLocalNetworks(context),
        autoCheckUpdates = DeviceSettings.readAutoCheckUpdates(context),
        channel = DeviceSettings.readUpdateChannel(context),
        versionName = versionName,
    )

/**
 * Build the settings view for the activity.
 *
 * A factory taking a `ComposeView` back to the caller, rather than the activity
 * calling `setContent` itself: `setContent` takes a Kotlin `Function0<Unit>`, and
 * a Java lambda for it needs a `return kotlin.Unit.INSTANCE` that reads like a
 * mistake and breaks outright if the signature ever changes. One typed entry
 * point here keeps that in Kotlin.
 */
fun buildSettingsView(
    context: android.content.Context,
    initial: SettingsState,
    onCancel: () -> Unit,
    onSave: (SettingsState) -> Unit,
    onCheckNow: (String) -> Unit,
): ComposeView = ComposeView(context).apply {
    // A ComposeView added with MATCH_PARENT still measures its content unless
    // the content itself asks to fill: a composable with no `fillMaxSize` is
    // measured at its intrinsic width, and the view is then only that wide even
    // though its LayoutParams say MATCH_PARENT. On this screen that produced a
    // settings panel occupying the left two-fifths of the display, with the live
    // page showing through to the right of it — a dialog that looks like it
    // failed to open.
    //
    // `fillMaxSize` on a Box that wraps the screen is the fix, and it has to be
    // here rather than inside `SettingsScreen`: that composable is also used at
    // whatever size its parent gives it, and the requirement belongs to the host
    // that mounts it full-screen.
    setContent {
        MiuixTheme(colors = maicmColors()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White),
            ) {
                SettingsScreen(
                    initial = initial,
                    onCancel = onCancel,
                    onSave = onSave,
                    onCheckNow = onCheckNow,
                )
            }
        }
    }
}

/**
 * The app's own switches, drawn natively.
 *
 * This replaces a Java `AlertDialog` full of `CheckBox` and `RadioButton` rows.
 * The logic is identical — same [DeviceSettings] keys, same "local network takes
 * effect next launch" caveat — because the complaint was never about behaviour;
 * it was that the one screen with system-styled widgets looked like a different
 * app from everything around it.
 *
 * Deliberately still minimal: providers and model settings already have a web
 * screen. This is only for switches that belong to the shell around the page.
 */
@Composable
internal fun SettingsScreen(
    initial: SettingsState,
    onCancel: () -> Unit,
    onSave: (SettingsState) -> Unit,
    onCheckNow: (String) -> Unit,
) {
    var allowLocal by remember { mutableStateOf(initial.allowLocalNetworks) }
    var autoCheck by remember { mutableStateOf(initial.autoCheckUpdates) }
    var channel by remember { mutableStateOf(initial.channel) }
    val scroll = rememberScrollState()
    val colors = MiuixTheme.colorScheme

    Column(modifier = Modifier.fillMaxSize().background(Color.White)) {
        // Header: cancel on the left, save on the right — the same shape as the
        // player's bars, so this screen belongs to the same stack.
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextAction(text = "取消", onClick = onCancel)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "应用设置",
                style = MiuixTheme.textStyles.headline1,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.weight(1f))
            TextAction(text = "保存", emphasized = true) { onSave(
                initial.copy(
                    allowLocalNetworks = allowLocal,
                    autoCheckUpdates = autoCheck,
                    channel = channel,
                ),
            ) }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            SectionHeader("本地服务")
            SwitchRow(
                title = "允许访问局域网模型服务",
                checked = allowLocal,
                onCheckedChange = { allowLocal = it },
            )
            Hint(
                "勾选后，模型服务商可以填写局域网地址（如 LM Studio、Ollama 的 " +
                    "http://192.168.x.x:端口）。\n\n" +
                    "修改在下次启动应用后生效。\n\n" +
                    "仅在你信任所在网络时开启。",
            )

            SectionHeader("更新")
            SwitchRow(
                title = "每次启动检查更新",
                checked = autoCheck,
                onCheckedChange = { autoCheck = it },
            )
            Hint(
                "开启后，启动时向 GitHub 查询是否有新版本；关闭时只在下面手动检查。\n\n" +
                    "检查只读取公开发布信息，不需要账号，也不会发送任何使用数据。",
            )

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "接收哪个版本",
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            ChoiceRow(
                title = "正式版",
                subtitle = "只提示正式发布",
                selected = channel == DeviceSettings.CHANNEL_RELEASE,
                onSelect = { channel = DeviceSettings.CHANNEL_RELEASE },
            )
            Spacer(modifier = Modifier.height(8.dp))
            ChoiceRow(
                title = "预览版",
                subtitle = "含预发布构建",
                selected = channel == DeviceSettings.CHANNEL_PREVIEW,
                onSelect = { channel = DeviceSettings.CHANNEL_PREVIEW },
            )
            Hint(
                "目前所有已发布的构建都是预发布版，所以「正式版」暂时查不到任何更新——" +
                    "它要等第一个正式版发布后才有内容。想跟进最新修复就选「预览版」。",
            )

            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "当前版本",
                        style = MiuixTheme.textStyles.body1,
                        color = colors.onSurface,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = initial.versionName,
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                // Checking does not depend on the other switches, and does not
                // save them: it reports on the channel selected right here, so
                // trying a channel before committing to it works.
                PillButton(text = "立即检查") { onCheckNow(channel) }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    val colors = MiuixTheme.colorScheme
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = colors.onSurfaceVariantSummary,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun Hint(text: String) {
    val colors = MiuixTheme.colorScheme
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = colors.onSurfaceVariantSummary,
        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
    )
}

/**
 * A switch row.
 *
 * The whole row is the target, not just the track: a 40×24 track is a small
 * touch target on a phone, and every platform's own settings screen makes the
 * row tappable for exactly that reason. The track is drawn rather than imported
 * because the shell has no switch component.
 */
@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .size(width = 46.dp, height = 28.dp)
                .background(
                    if (checked) colors.primary else Color(0xFFE5E5EA),
                    RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

/** A radio choice drawn as a full-width row with a subtitle. */
@Composable
private fun ChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) Color(0xFFF3EFFF) else Color(0xFFF7F7F8), shape)
            .border(1.dp, if (selected) colors.primary else colors.dividerLine, shape)
            .clickable(onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .border(
                    1.5.dp,
                    if (selected) colors.primary else colors.outline,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(modifier = Modifier.size(10.dp).background(colors.primary, CircleShape))
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun TextAction(
    text: String,
    emphasized: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = TextStyle(
                fontSize = 15.sp,
                fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal,
            ),
            color = if (emphasized) colors.primary else colors.onSurface,
        )
    }
}

@Composable
private fun PillButton(text: String, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .background(colors.primary, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = Color.White,
        )
    }
}
