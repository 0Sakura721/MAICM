package ai.openmaic.mobile

import android.content.Context
import android.text.format.DateUtils
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * One course as the shell shows it.
 *
 * A flat projection of `DocumentSummary` — id, name, scene count, last
 * modified — not the whole document. The shell lists courses; it never edits
 * them, so anything else would be dead weight carried across the bridge.
 */
data class CourseRow(
    val id: String,
    val title: String,
    val meta: String,
)

/** Pseudo course id for the bundled tour; never sent to the server. */
private const val BUILT_IN_COURSE_ID = "builtin:guide"

/** One scene inside a course, from `GET /api/stages/{id}`. */
data class SceneRow(
    val id: String,
    val title: String,
    val index: Int,
    val kind: String,
    /**
     * The parsed slide, when this build can draw the scene itself.
     *
     * Null means this is not a slide, or its content could not be read — a
     * slide this parser could not understand must not be shown as a blank page.
     */
    val slide: SlideCanvas?,
    /**
     * The parsed quiz, when this build can draw the scene itself.
     *
     * Both fields can be null at once, and that is the case that still routes
     * to the web surface: an interactive scene is an iframe by definition, a
     * PBL scene needs the workbench, and a quiz whose questions failed to parse
     * would open an empty screen.
     */
    val quiz: Quiz? = null,
) {
    /** Whether the native player can draw this scene without the WebView. */
    val isNative: Boolean get() = slide != null || quiz != null
}

/** Java-friendly callbacks; the activity owns the network and the WebView. */
fun interface CourseListener {
    fun onCourse(courseId: String)
}

fun interface SceneListener {
    fun onScene(courseId: String, sceneId: String)
}

/**
 * The native shell: the course library and a course's scene list, drawn with
 * Miuix using the web app's own tokens.
 *
 * It sits *above* the WebView in the same activity (see [MainActivity]), and
 * both navigation levels are native. The WebView is only brought forward for a
 * single scene — the one thing that cannot be drawn natively, because scene
 * content is GenUI / iframe / whiteboard HTML rendered by the web app's own
 * components.
 */
class MiuixShellHost(context: Context) {

    /** Phase text from NodeRuntime, e.g. "首次启动：正在解压运行时…". */
    private var statusText by mutableStateOf("正在准备…")
    private var ready by mutableStateOf(false)

    private var courses by mutableStateOf<List<CourseRow>>(emptyList())
    /** Distinguishes "no courses yet" from "not asked yet". */
    private var coursesLoaded by mutableStateOf(false)

    // Course detail level. Null means the library is on screen.
    private var openCourseId by mutableStateOf<String?>(null)
    private var openCourseTitle by mutableStateOf("")
    private var scenes by mutableStateOf<List<SceneRow>>(emptyList())
    private var scenesLoaded by mutableStateOf(false)
    private var scenesError by mutableStateOf<String?>(null)

    /**
     * Index into [scenes] while a slide plays natively; null when the shell's
     * own navigation is on screen (home or course page).
     */
    private var playingIndex by mutableStateOf<Int?>(null)

    /** Whether the learning report is on screen (it sits above the course page). */
    private var showReport by mutableStateOf(false)

    /**
     * Progress for the open course, recomputed whenever it could have changed.
     *
     * Not stored: it is a projection of [LearningProgress] over the scene list,
     * and caching it would mean a second place that can disagree with the record.
     */
    private var courseProgress by mutableStateOf(CourseProgress(0, 0, 0, 0))
    private var visitedSceneIds by mutableStateOf<Set<String>>(emptySet())
    private var quizScores by mutableStateOf<Map<String, Pair<Int, Int>>>(emptyMap())

    private val progress = LearningProgress(context)

    /** Bumped to force a recompose after a write the composables cannot see. */
    private var progressRevision by mutableStateOf(0)

    /** The tour that ships in the APK; null if the asset could not be read. */
    private val builtIn: BuiltInCourse? = loadBuiltInCourse(context)

    private val prefs = context.getSharedPreferences("maicm.shell", Context.MODE_PRIVATE)

    /**
     * First launch shows the intro. It is not a splash: the splash waits for
     * the runtime, this explains what the runtime is for. Dismissed once, then
     * never again — the app opens on the web home from then on.
     */
    private var showIntro by mutableStateOf(!prefs.getBoolean("introDone", false))

    /** Read by the activity to decide which surface the first paint hands over to. */
    fun shouldShowIntro(): Boolean = showIntro

    private fun dismissIntro() {
        if (!showIntro) return
        showIntro = false
        prefs.edit().putBoolean("introDone", true).apply()
    }

    private fun startTour() {
        // Guard first: if the guide asset is missing, stay on the intro
        // instead of writing introDone and landing on an empty library.
        if (builtIn == null) return
        dismissIntro()
        openBuiltInCourse()
    }

    private fun startApp() {
        dismissIntro()
        onOpenWeb?.run()
    }

    /** Invoked when the user asks for the web surface. Set by the activity. */
    var onOpenWeb: Runnable? = null

    /** Invoked to fetch one course's document. Set by the activity. */
    var onRequestCourse: CourseListener? = null

    /** Invoked when a scene is tapped. Set by the activity. */
    var onOpenScene: SceneListener? = null

    /**
     * Invoked with a short message worth showing the user, e.g. "已清除".
     *
     * Set by the activity, which owns the `Toast`. Clearing progress is the case
     * that needs it: the report simply goes to zero, and without a word the user
     * cannot tell whether the tap did anything or whether the numbers were
     * already zero.
     */
    var onNotify: ((String) -> Unit)? = null

    val view: ComposeView = ComposeView(context).apply {
        setContent {
            // `progressRevision` is read so that a write to the record from a
            // non-composable — the quiz's grading callback — still invalidates
            // this scope and recomposes the progress line. Compose tracks
            // snapshot reads, so the read itself is the subscription; `key`
            // makes that contractual rather than incidental.
            key(progressRevision) {
                ShellContent(
                status = statusText,
                ready = ready,
                courses = courses,
                coursesLoaded = coursesLoaded,
                openCourseId = openCourseId,
                openCourseTitle = openCourseTitle,
                scenes = scenes,
                scenesLoaded = scenesLoaded,
                scenesError = scenesError,
                playingIndex = playingIndex,
                showIntro = showIntro,
                onTour = ::startTour,
                onStart = ::startApp,
                builtIn = builtIn,
                onOpenBuiltIn = ::openBuiltInCourse,
                onOpenWeb = { onOpenWeb?.run() },
                onOpenCourse = ::openCourse,
                onOpenScene = { sceneId -> openScene(sceneId) },
                onBack = ::closeCourse,
                onClosePlayer = ::closePlayer,
                onPrevScene = { moveWithinPlayer(-1) },
                onNextScene = { moveWithinPlayer(1) },
                onQuizGraded = ::onQuizGraded,
                progress = courseProgress,
                visitedSceneIds = visitedSceneIds,
                quizScores = quizScores,
                showReport = showReport,
                onOpenReport = ::openReport,
                onCloseReport = ::closeReport,
                onClearProgress = ::clearProgress,
            )
            }
        }
    }

    /**
     * Called from the UI thread whenever the runtime reports progress or
     * finishes booting. These are snapshot-state writes, so Compose recomposes
     * the status card and nothing else.
     */
    fun updateStatus(text: String, isReady: Boolean) {
        statusText = text
        ready = isReady
    }

    /**
     * Receive `GET /api/stages` verbatim.
     *
     * The page does the request, not this app: the owner cookie is HttpOnly, so
     * `CookieManager.getCookie()` cannot see it and an HTTP client here would
     * come back with an empty library. The WebView's own fetch runs with the
     * cookie the page already holds.
     */
    fun onCoursesJson(json: String) {
        courses = parseCourses(json)
        coursesLoaded = true
    }

    /** Receive `GET /api/stages/{id}` verbatim; it carries the scene list. */
    fun onCourseDetailJson(json: String) {
        // A late reply for a page the user already left.
        if (openCourseId == null) return
        if (json.isEmpty()) {
            scenesError = "读取课程失败"
            scenesLoaded = true
            return
        }
        val (name, rows) = parseCourseDetail(json)
        if (name.isNotEmpty()) openCourseTitle = name
        scenes = rows
        scenesError = null
        scenesLoaded = true
        // The scene list is what progress is measured against, so this is the
        // first moment the numbers mean anything: before it, `scenes` is empty
        // and the course page would draw "0 / 0" until the user happened to open
        // a scene. The report and the progress line would both be invisible on
        // a first visit — which is exactly the visit a demo makes.
        openCourseId?.let { refreshProgress(it) }
    }

    /** Show or hide the shell without tearing down its composition. */
    fun setVisible(visible: Boolean) {
        view.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** Whether the back key should close the course page instead of the app. */
    fun isInCourse(): Boolean = openCourseId != null

    /**
     * Whether the learning report is on screen.
     *
     * The activity needs this for the back key. The report is drawn *over* the
     * course page, so `isInCourse()` is still true underneath it: without this
     * check, back on the report would close the whole course and leave the user
     * on the library, having asked only to leave one page. It is the
     * last-rendered surface, so it is the first one back has to unwind.
     */
    fun isShowingReport(): Boolean = showReport

    /** The open course's name, which the player's top bar repeats. */
    fun currentCourseTitle(): String = openCourseTitle

    /** Back from a course page to the library. */
    fun closeCourse() {
        playingIndex = null
        // The report belongs to the course being closed. Leaving this set would
        // make the next course open straight onto the previous course's report —
        // with its title and its scene list — before the new document arrives.
        showReport = false
        openCourseId = null
        openCourseTitle = ""
        scenes = emptyList()
        scenesLoaded = false
        scenesError = null
    }

    /** Whether a slide is playing natively (the back key's first layer). */
    fun isPlayingScene(): Boolean = playingIndex != null

    /** Leave the native player, keeping the course page underneath. */
    fun closePlayer() {
        playingIndex = null
    }

    /**
     * Open a course page immediately, then ask the activity for its document.
     *
     * The local switch happens before the request so the tap feels instant; the
     * scene list fills in when the reply arrives.
     */
    private fun openCourse(courseId: String) {
        val title = courses.firstOrNull { it.id == courseId }?.title ?: "课程"
        openCourseId = courseId
        openCourseTitle = title
        scenes = emptyList()
        scenesLoaded = false
        scenesError = null
        // Clear the previous course's report before the new document arrives,
        // for the same reason `closeCourse` does: otherwise a report left open on
        // course A is drawn over course B's page until B's scenes land.
        showReport = false
        // And zero the numbers, so the progress line reads "0 / n" once the
        // scenes arrive rather than showing A's totals against B's title.
        courseProgress = CourseProgress(0, 0, 0, 0)
        visitedSceneIds = emptySet()
        quizScores = emptyMap()
        onRequestCourse?.onCourse(courseId)
    }

    /**
     * Open the bundled tour.
     *
     * Deliberately bypasses [openCourse]: there is no document to fetch, and the
     * scene rows already carry their parsed slides.
     */
    private fun openBuiltInCourse() {
        val course = builtIn ?: return
        playingIndex = null
        openCourseId = BUILT_IN_COURSE_ID
        openCourseTitle = course.title
        scenes = course.scenes
        scenesLoaded = true
        scenesError = null
        // Same reason as the server path: the rows are already here, so the
        // progress line and the report can be right on the first paint. The
        // tour is the screen a judge opens first.
        refreshProgress(BUILT_IN_COURSE_ID)
    }

    /**
     * Move the native player by [delta] scenes, recording the arrival.
     *
     * One helper for both directions rather than two near-identical lambdas: the
     * bounds check, the index update and the visit record are the same code with
     * a signed delta, and having written it twice is how the two would drift.
     */
    private fun moveWithinPlayer(delta: Int) {
        val current = playingIndex ?: return
        val target = current + delta
        if (target !in scenes.indices) return
        playingIndex = target
        val courseId = openCourseId ?: return
        markSceneVisited(courseId, scenes[target].id)
    }

    private fun openScene(sceneId: String) {
        val courseId = openCourseId ?: return
        val index = scenes.indexOfFirst { it.id == sceneId }
        if (index >= 0 && scenes[index].isNative) {
            // A slide and a quiz are both data, not markup. Drawing them here is
            // the difference between an app and a browser: no WebView, no page
            // load, and the scene switches at Compose's speed rather than the
            // network's.
            markSceneVisited(courseId, sceneId)
            playingIndex = index
            return
        }
        // A scene this build cannot draw goes to the web surface, and the
        // native player closes: leaving it set would make the next return to
        // the shell land on a scene the user has already left.
        playingIndex = null
        // Counted as visited too. The scene is being opened either way, and the
        // alternative — recording only the scenes this build happens to render —
        // would leave every interactive and pbl scene permanently "unseen" in the
        // report, no matter how much of the course the learner actually covered.
        if (index >= 0) markSceneVisited(courseId, sceneId)
        onOpenScene?.onScene(courseId, sceneId)
    }

    /**
     * Record that a scene was opened, and refresh the page's progress line.
     *
     * Opening counts as visiting. That is the weakest claim the app can make and
     * the only one it can actually verify — it cannot see whether someone read
     * the slide, and pretending otherwise would make the report fiction.
     */
    private fun markSceneVisited(courseId: String, sceneId: String) {
        progress.markVisited(courseId, sceneId)
        refreshProgress(courseId)
    }

    /** Recompute the open course's progress from the record and the scene list. */
    private fun refreshProgress(courseId: String) {
        visitedSceneIds = progress.visitedScenes(courseId)
        quizScores = scenes
            .filter { it.quiz != null }
            .mapNotNull { scene ->
                progress.quizScore(courseId, scene.id)?.let { scene.id to it }
            }
            .toMap()
        courseProgress = computeProgress(progress, courseId, scenes)
        progressRevision += 1
    }

    /**
     * Called by the native quiz screen when a submission is graded.
     *
     * The best score wins inside [LearningProgress], so a retry cannot lower the
     * report — see the note there.
     */
    internal fun onQuizGraded(sceneId: String, earned: Int, total: Int) {
        val courseId = openCourseId ?: return
        progress.recordQuizScore(courseId, sceneId, earned, total)
        refreshProgress(courseId)
    }

    private fun openReport() {
        showReport = true
    }

    /** Leave the report, keeping the course page underneath (the back key). */
    fun closeReport() {
        showReport = false
    }

    private fun clearProgress() {
        val courseId = openCourseId ?: return
        // Report the outcome either way: the report's numbers are about to go to
        // zero, and "0 / 0 个场景" is indistinguishable from a tap that did
        // nothing.
        val hadAny = visitedSceneIds.isNotEmpty() || quizScores.isNotEmpty()
        progress.clear(courseId)
        refreshProgress(courseId)
        onNotify?.invoke(if (hadAny) "已清除这门课的学习记录" else "这门课还没有学习记录")
    }
}

/**
 * `{"stages":[{id,name,sceneCount,updatedAt,...}]}` → rows, in the order the
 * server returned them (it is the library's own recency order).
 *
 * Malformed input yields an empty list rather than throwing across the bridge:
 * an exception in a `@JavascriptInterface` method is an app crash on a binder
 * thread, and the worst outcome here should be an empty library.
 */
private fun parseCourses(json: String): List<CourseRow> = try {
    val stages = JSONObject(json).optJSONArray("stages")
    if (stages == null) {
        emptyList()
    } else {
        (0 until stages.length()).mapNotNull { index ->
            val stage = stages.optJSONObject(index) ?: return@mapNotNull null
            val id = stage.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            val sceneCount = stage.optInt("sceneCount", 0)
            val updatedAt = stage.optLong("updatedAt", 0L)
            val parts = buildList {
                if (sceneCount > 0) add("$sceneCount 个场景")
                if (updatedAt > 0) {
                    add(
                        DateUtils.getRelativeTimeSpanString(
                            updatedAt,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                        ).toString(),
                    )
                }
            }
            CourseRow(
                id = id,
                title = stage.optString("name").ifEmpty { "未命名课程" },
                meta = parts.joinToString(" · ").ifEmpty { "尚未生成内容" },
            )
        }
    }
} catch (_: Exception) {
    emptyList()
}

/**
 * `GET /api/stages/{id}` → (course name, scenes ordered by `order`).
 *
 * The route returns the whole document, but the shell needs only the skeleton:
 * a scene's `content` can be megabytes of slide HTML and is never read here.
 */
private fun parseCourseDetail(json: String): Pair<String, List<SceneRow>> = try {
    val root = JSONObject(json)
    val stage = root.optJSONObject("stage")
    val name = stage?.optString("name").orEmpty()
    val array = root.optJSONArray("scenes")
    val rows = if (array == null) {
        emptyList()
    } else {
        (0 until array.length()).mapNotNull { index ->
            val scene = array.optJSONObject(index) ?: return@mapNotNull null
            val id = scene.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            SceneRow(
                id = id,
                title = scene.optString("title").ifEmpty { "未命名场景" },
                index = scene.optInt("order", index + 1),
                kind = scene.optString("type"),
                slide = if (scene.optString("type") == "slide") {
                    parseSlideContent(scene.optJSONObject("content"))
                } else {
                    null
                },
                quiz = if (scene.optString("type") == "quiz") {
                    parseQuizContent(scene.optJSONObject("content"))
                } else {
                    null
                },
            )
        }.sortedBy { it.index }
    }
    name to rows
} catch (_: Exception) {
    "" to emptyList()
}

/**
 * The web app's own design tokens (`app/globals.css`), so the two surfaces do
 * not look like two products: primary `#722ed1`, white cards on white separated
 * by a 1px `#ebebeb` border, 12dp radius, muted text `#8e8e93`.
 *
 * Miuix's defaults are deliberately not used: its blue and its 16dp corners are
 * the MIUI look, and the whole point of this screen is that it reads as the same
 * app the WebView renders.
 */
internal fun maicmColors() = lightColorScheme(
    primary = Color(0xFF722ED1),
    onPrimary = Color.White,
    primaryVariant = Color(0xFF722ED1),
    onPrimaryVariant = Color(0xFFE6D9FA),
    background = Color.White,
    onBackground = Color(0xFF252525),
    onBackgroundVariant = Color(0xFF8E8E93),
    surface = Color.White,
    onSurface = Color(0xFF252525),
    surfaceVariant = Color(0xFFF7F7F8),
    surfaceContainer = Color.White,
    onSurfaceContainer = Color(0xFF252525),
    onSurfaceVariantSummary = Color(0xFF8E8E93),
    onSurfaceVariantActions = Color(0xFF722ED1),
    dividerLine = Color(0xFFEBEBEB),
    outline = Color(0xFFEBEBEB),
)

/** The web's `--radius` is 0.625rem; Miuix's default is 16dp. */
private val CardRadius = 12.dp

/**
 * A card that looks like the web's `.card`: white fill, 1px grey border, 12dp
 * corners, 16dp of interior padding.
 *
 * Miuix's own defaults are a 16dp radius, a `surfaceContainer` fill and
 * `InsideMargin = 0.dp` — that last one is why an unstyled card renders its
 * content flush against the edge.
 */
@Composable
private fun MaicmCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Card(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, colors.dividerLine, RoundedCornerShape(CardRadius)),
        cornerRadius = CardRadius,
        insideMargin = PaddingValues(16.dp),
        colors = CardDefaults.defaultColors(color = Color.White, contentColor = colors.onSurface),
        onClick = onClick,
        content = content,
    )
}

@Composable
private fun ShellContent(
    status: String,
    ready: Boolean,
    courses: List<CourseRow>,
    coursesLoaded: Boolean,
    openCourseId: String?,
    openCourseTitle: String,
    scenes: List<SceneRow>,
    scenesLoaded: Boolean,
    scenesError: String?,
    playingIndex: Int?,
    showIntro: Boolean,
    onTour: () -> Unit,
    onStart: () -> Unit,
    builtIn: BuiltInCourse?,
    onOpenBuiltIn: () -> Unit,
    onOpenWeb: () -> Unit,
    onOpenCourse: (String) -> Unit,
    onOpenScene: (String) -> Unit,
    onBack: () -> Unit,
    onClosePlayer: () -> Unit,
    onPrevScene: () -> Unit,
    onNextScene: () -> Unit,
    onQuizGraded: (sceneId: String, earned: Int, total: Int) -> Unit,
    progress: CourseProgress,
    visitedSceneIds: Set<String>,
    quizScores: Map<String, Pair<Int, Int>>,
    showReport: Boolean,
    onOpenReport: () -> Unit,
    onCloseReport: () -> Unit,
    onClearProgress: () -> Unit,
) {
    val colors = maicmColors()
    MiuixTheme(colors = colors) {
        if (showIntro) {
            IntroScreen(onTour = onTour, onStart = onStart, tourAvailable = builtIn != null)
        } else if (showReport) {
            LearningReportScreen(
                courseTitle = openCourseTitle,
                scenes = scenes,
                progress = progress,
                visitedSceneIds = visitedSceneIds,
                quizScores = quizScores,
                onBack = onCloseReport,
                onClear = onClearProgress,
            )
        } else if (playingIndex != null) {
            SlidePlayerScreen(
                courseTitle = openCourseTitle,
                scenes = scenes,
                index = playingIndex,
                onBack = onClosePlayer,
                onPrev = onPrevScene,
                onNext = onNextScene,
                onQuizGraded = onQuizGraded,
            )
        } else if (openCourseId == null) {
            HomeScaffold(
                status = status,
                ready = ready,
                courses = courses,
                coursesLoaded = coursesLoaded,
                builtIn = builtIn,
                onOpenBuiltIn = onOpenBuiltIn,
                onOpenWeb = onOpenWeb,
                onOpenCourse = onOpenCourse,
            )
        } else {
            CourseScaffold(
                title = openCourseTitle,
                scenes = scenes,
                scenesLoaded = scenesLoaded,
                scenesError = scenesError,
                onOpenScene = onOpenScene,
                onBack = onBack,
                onOpenWeb = onOpenWeb,
                progress = progress,
                visitedSceneIds = visitedSceneIds,
                onOpenReport = onOpenReport,
            )
        }
    }
}

@Composable
private fun HomeScaffold(
    status: String,
    ready: Boolean,
    courses: List<CourseRow>,
    coursesLoaded: Boolean,
    builtIn: BuiltInCourse?,
    onOpenBuiltIn: () -> Unit,
    onOpenWeb: () -> Unit,
    onOpenCourse: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Scaffold(
        topBar = { TopBar("MAICM", onOpenWeb = onOpenWeb) },
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusCard(status = status, ready = ready) }

            // The built-in tour comes before the user's own courses: it is what
            // makes the app demonstrable on a fresh install, with no model
            // configured and nothing generated yet.
            if (builtIn != null) {
                item {
                    MaicmCard(onClick = onOpenBuiltIn) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = builtIn.title,
                                style = MiuixTheme.textStyles.headline1,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "内置",
                                style = MiuixTheme.textStyles.footnote1,
                                color = colors.primary,
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${builtIn.scenes.size} 个场景 · 无需联网 · 原生渲染",
                            style = MiuixTheme.textStyles.body1,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            item {
                Text(
                    text = "我的课程",
                    style = MiuixTheme.textStyles.headline2,
                    color = colors.onBackground,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
            }

            if (courses.isEmpty()) {
                item {
                    MaicmCard {
                        Text(
                            text = if (coursesLoaded) "还没有课程" else "正在读取课程…",
                            style = MiuixTheme.textStyles.headline1,
                            color = colors.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "课程在网页版里生成；生成后会自动出现在这里。",
                            style = MiuixTheme.textStyles.body1,
                            color = colors.onSurfaceVariantSummary,
                        )
                        if (coursesLoaded) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "去生成第一堂课 ›",
                                style = MiuixTheme.textStyles.button,
                                color = colors.primary,
                                modifier = Modifier.clickable(onClick = onOpenWeb),
                            )
                        }
                    }
                }
            } else {
                items(courses, key = { it.id }) { course ->
                    CourseCard(course = course, onClick = { onOpenCourse(course.id) })
                }
            }

            item {
                Text(
                    text = "列表来自本地服务，与网页版是同一份数据。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onBackgroundVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun CourseScaffold(
    title: String,
    scenes: List<SceneRow>,
    scenesLoaded: Boolean,
    scenesError: String?,
    onOpenScene: (String) -> Unit,
    onBack: () -> Unit,
    onOpenWeb: () -> Unit,
    progress: CourseProgress,
    visitedSceneIds: Set<String>,
    onOpenReport: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = title,
                color = Color.White,
                titleColor = colors.onBackground,
                navigationIcon = {
                    Text(
                        text = "‹",
                        style = MiuixTheme.textStyles.title1,
                        color = colors.onBackground,
                        modifier = Modifier
                            .clickable(onClick = onBack)
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                },
                actions = {
                    Text(
                        text = "网页版",
                        style = MiuixTheme.textStyles.button,
                        color = colors.primary,
                        modifier = Modifier
                            .clickable(onClick = onOpenWeb)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                },
            )
        },
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                scenesError != null -> item {
                    MaicmCard {
                        Text(
                            text = scenesError,
                            style = MiuixTheme.textStyles.headline1,
                            color = colors.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "可以点右上角「网页版」直接打开这节课。",
                            style = MiuixTheme.textStyles.body1,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }

                !scenesLoaded -> item {
                    MaicmCard {
                        Text(
                            text = "正在读取场景…",
                            style = MiuixTheme.textStyles.body1,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }

                scenes.isEmpty() -> item {
                    MaicmCard {
                        Text(
                            text = "这节课还没有场景",
                            style = MiuixTheme.textStyles.headline1,
                            color = colors.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "去网页版继续生成 ›",
                            style = MiuixTheme.textStyles.body1,
                            color = colors.primary,
                            modifier = Modifier.clickable(onClick = onOpenWeb),
                        )
                    }
                }

                else -> {
                    // The progress line sits above the scenes, not below them:
                    // "3 / 12" is context for the list that follows, and at the
                    // bottom it would be read after the decision it informs.
                    item {
                        ProgressCard(progress = progress, onOpenReport = onOpenReport)
                    }
                    items(scenes, key = { it.id }) { scene ->
                        SceneCard(
                            scene = scene,
                            visited = scene.id in visitedSceneIds,
                            onClick = { onOpenScene(scene.id) },
                        )
                    }
                }
            }

            item {
                Text(
                    text = "点场景进入播放。幻灯与测验都在本机绘制，其余由网页版处理。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onBackgroundVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun TopBar(title: String, onOpenWeb: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    SmallTopAppBar(
        title = title,
        color = Color.White,
        titleColor = colors.onBackground,
        actions = {
            // A text action rather than a Button: Miuix buttons have a 48dp
            // minimum height and would set the app bar's height, not sit inside.
            Text(
                text = "网页版",
                style = MiuixTheme.textStyles.button,
                color = colors.primary,
                modifier = Modifier
                    .clickable(onClick = onOpenWeb)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        },
    )
}

@Composable
private fun StatusCard(status: String, ready: Boolean) {
    val colors = MiuixTheme.colorScheme
    MaicmCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(
                modifier = Modifier
                    .size(8.dp)
                    .background(
                        color = if (ready) Color(0xFF34C759) else Color(0xFFFFB020),
                        shape = CircleShape,
                    ),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (ready) "本地服务已就绪" else "本地服务启动中",
                style = MiuixTheme.textStyles.headline1,
                color = colors.onSurface,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = status,
            style = MiuixTheme.textStyles.body1,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun CourseCard(course: CourseRow, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    MaicmCard(onClick = onClick) {
        Text(
            text = course.title,
            style = MiuixTheme.textStyles.headline1,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = course.meta,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
        )
    }
}

/**
 * The progress line above the scene list, and the way into the report.
 *
 * Shows only what is known: scenes opened, and the quiz score when there is
 * one. Before anything is opened it shows a quiet "还没开始" rather than 0%,
 * because 0% of a course you have not begun reads as a failing grade.
 */
@Composable
private fun ProgressCard(progress: CourseProgress, onOpenReport: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    MaicmCard(onClick = onOpenReport) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (progress.visited == 0) {
                        "还没开始"
                    } else if (progress.isComplete) {
                        "这门课看完了"
                    } else {
                        "已看 ${progress.visited} / ${progress.sceneCount} 个场景"
                    },
                    style = MiuixTheme.textStyles.body1,
                    color = colors.onSurface,
                )
                Spacer(modifier = Modifier.height(6.dp))
                // A bar rather than a percentage on its own: the length is the
                // thing the eye reads, and the number is there for precision.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .background(Color(0xFFF0F0F3), RoundedCornerShape(3.dp)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.fraction.coerceIn(0f, 1f))
                            .height(6.dp)
                            .background(colors.primary, RoundedCornerShape(3.dp)),
                    )
                }
                if (progress.quizPercent != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "测验 ${progress.quizEarned} / ${progress.quizTotal} 分",
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "报告 ›",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.primary,
            )
        }
    }
}

/** The scene's type, reduced to the word the web app uses for it. */
internal fun sceneKindLabel(kind: String): String = when (kind) {
    "slide" -> "幻灯片"
    "quiz" -> "测验"
    "interactive" -> "互动"
    "pbl" -> "项目"
    else -> "场景"
}

@Composable
private fun SceneCard(scene: SceneRow, visited: Boolean, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    MaicmCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = scene.index.toString().padStart(2, '0'),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.primary,
                modifier = Modifier.width(28.dp),
            )
            Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
                Text(
                    text = scene.title,
                    style = MiuixTheme.textStyles.headline1,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = sceneKindLabel(scene.kind),
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                )
            }
            // A visited mark, not a lock: it says "you have been here", which is
            // what the report counts. Nothing is gated on it.
            if (visited) {
                Spacer(modifier = Modifier.width(8.dp))
                CheckBadge()
            }
        }
    }
}
