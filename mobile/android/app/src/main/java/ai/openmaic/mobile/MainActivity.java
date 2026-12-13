package ai.openmaic.mobile;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.ComponentActivity;

import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The app's two surfaces: a native home drawn with Miuix, and a WebView pointed
 * at the classroom server running in this same process.
 *
 * There is no local HTML here. The WebView loads `http://127.0.0.1:PORT`, the
 * Next.js server {@link NodePayload} starts, exactly as a browser on a desktop
 * would load it — which is what makes the app behave like the web app instead
 * of a reimplementation of it.
 *
 * Both surfaces live in one activity on purpose. Switching is a visibility
 * change, not a navigation: a second activity would destroy the WebView on the
 * way out, and coming back would reload the page and drop the conversation.
 *
 * [ComponentActivity] rather than a plain Activity: a ComposeView needs a
 * lifecycle, saved-state and ViewModel owner, and this is what supplies them.
 * The theme is `android:Theme.Material.*`, so AppCompatActivity (which demands
 * an AppCompat theme) is not an option.
 */
public class MainActivity extends ComponentActivity {

    private static final String TAG = "MAICM";

    /** Sent by the ongoing notification's "数据备份" action. */
    static final String ACTION_DATA_MENU = "ai.openmaic.mobile.DATA_MENU";

    /** Where the in-process server listens. Loopback only: nothing is exposed. */
    static final int SERVER_PORT = 7010;

    /** Name the page calls back on: `openmaicNative.onCourses(json)`. */
    private static final String COURSE_BRIDGE = "openmaicNative";

    private static final String START_URL = "http://127.0.0.1:" + SERVER_PORT + "/";

    /** How long the first boot may take before the app stops waiting. */
    private static final long BOOT_TIMEOUT_MS = 180_000;

    private WebView webView;
    /** The native home, composed above the WebView. */
    private MiuixShellHost shell;
    /**
     * The player's top and bottom bars. Two narrow views rather than one
     * overlay, so the canvas between them still receives every touch.
     */
    private PlayerChromeHost playerChrome;
    /** Whether the current web page is a scene playing inside the player. */
    private boolean playerVisible;
    /** The draggable settings handle that floats above the page. */
    private View settingsHandle;

    /**
     * Lights the handle and restarts its idle timer.
     *
     * Set when the handle is built. Called on a surface change so the control is
     * visible at the moment it becomes usable, rather than already faded from
     * having been ignored on the previous screen.
     */
    private Runnable wakeHandle;
    private View splash;
    /** The native settings screen while it is up; null when it is not. */
    private View settingsView;
    /**
     * The course model's thinking settings, shared with the settings screen.
     *
     * Built once and kept, rather than per screen: the answer arrives from the
     * page asynchronously, and a host that lived only as long as one opening
     * would drop a save that was still in flight when the user closed the
     * screen. Its `send` hands the JSON to the page, which owns the owner
     * cookie the request needs (see {@link #putModelThinking}).
     */
    private ModelThinkingHost thinkingHost;
    /** The activity's root container; see [buildLayout]. */
    private FrameLayout root;
    private TextView splashStatus;
    private ProgressBar splashProgress;

    private ValueCallback<Uri[]> fileChooserCallback;
    private static final int FILE_CHOOSER_REQUEST = 4001;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4002;
    private static final int REQUEST_BACKUP = 4003;
    private static final int REQUEST_RESTORE = 4004;
    /** Where the page's own file (course zip, PPTX, HTML) is written. */
    private static final int REQUEST_SAVE_FILE = 4005;

    private final AtomicBoolean bootStarted = new AtomicBoolean(false);

    /** Set once the port answered; onResume uses it to detect a killed process. */
    private volatile boolean serverWasReady = false;

    /** The latest phase text from the server, shown with an elapsed counter. */
    private volatile String splashPhase = "正在准备…";
    /** When this boot attempt started; -1 before the timer arms it. */
    private volatile long splashStartedAt = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildLayout());
        configureWebView();
        requestNotificationPermission();        // The Node runtime reports each phase on stdout; the JNI log pipe calls
        // back here, and this activity renders the line. Registered before the
        // runtime starts so no early phase is missed.
        NodeRuntime.setStatusListener(this);

        // Two ways to arrive here with the runtime already up, and both used to
        // fall through to a second `node::Start` (which fails by design —
        // `NodeRuntime` starts one runtime per process):
        //
        //   - **Activity recreated, process alive.** Rotation, a theme change, or
        //     the system reclaiming the activity while the foreground service
        //     kept the process. `bootStarted` is per-instance, so the fresh
        //     instance does not know the runtime is running.
        //   - **Process restarted by `START_STICKY`.** The service comes back but
        //     the runtime does not: its initialisation runs once per process. A
        //     port probe is the only reliable answer.
        //
        // Reattaching instead of restarting is what keeps an in-flight course
        // generation alive: the run lives in the local server, and killing and
        // restarting that server would interrupt a step in progress.
        // The probe opens a socket, so it runs off the main thread: `onCreate`
        // has 500 ms of connection timeout and a blocking call there would show
        // up as a slow first frame.
        new Thread(() -> {
            boolean runtimeAlreadyUp = portAcceptsConnections();
            runOnUiThread(() -> {
                if (runtimeAlreadyUp) {
                    bootStarted.set(true);
                    adoptRunningServer();
                } else if (bootStarted.compareAndSet(false, true)) {
                    startServerAndLoad();
                }
            });
        }, "openmaic-probe").start();
        // A cold start from the notification's action.
        if (ACTION_DATA_MENU.equals(getIntent() == null ? null : getIntent().getAction())) {
            showDataMenu();
        }
    }

    /**
     * Called from the Node runtime's thread for every {@code OPENMAIC_STATUS}
     * line the server prints (see mobile/runtime/start.mjs).
     *
     * Two rules, both forced by the threading:
     *
     *   - the text must hop to the UI thread before touching the views;
     *   - a phase that has already been superseded is skipped, so a slow line
     *     arriving after success cannot drag the splash back over a working
     *     page.
     */
    public void onNodeStatus(String text) {
        if (text == null || text.isEmpty()) return;
        runOnUiThread(() -> {
            if (serverWasReady) return;
            setStatus(text);
            if (shell != null) shell.updateStatus(text, false);
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // `singleTask`: the notification action re-enters the running activity
        // here rather than creating a second one.
        if (intent != null && ACTION_DATA_MENU.equals(intent.getAction())) {
            showDataMenu();
        }
    }

    /**
     * Android 13+ needs the user's consent for the foreground service's ongoing
     * notification. Declining does not stop the service from running — the
     * notification is simply not shown — so this is requested quietly and the
     * refusal is not treated as an error.
     */
    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST);
    }

    // ---------------------------------------------------------------- views

    private View buildLayout() {
        // Held on the activity, not just as a local: the settings screen is
        // mounted and unmounted long after layout is built, and it needs the
        // same root the shell and the player are added to.
        root = new FrameLayout(this);

        webView = new WebView(this);
        // The page paints its own background, but there is a gap between this
        // WebView being created and the first frame it draws, and any
        // navigation repaints it. White there produced a visible flash on every
        // page change and a bright box over the splash while the server was
        // still starting. Matched to the page's own surface instead.
        webView.setBackgroundColor(Color.rgb(248, 249, 252));
        // Android 15 (targetSdk 35+) draws edge-to-edge by default: the window
        // extends under the status bar, and the WebView paints behind it. The
        // page is a desktop-oriented web app that knows nothing about notches,
        // so its headers and dialogs render underneath the clock and the camera
        // cutout. Padding the WebView container by the real inset is the fix
        // that needs no upstream change: everything the page draws starts below
        // the system bars, on every page, including dialogs.
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyDisplayCutoutPadding(root);

        // The native home sits directly above the WebView and stays composed for
        // the whole session. Switching is only a visibility change, so returning
        // from the web finds the page exactly as it was left — the JavaScript
        // context, the scroll position and any in-flight conversation included.
        shell = new MiuixShellHost(this);
        shell.setOnOpenWeb(this::showWeb);
        // The shell owns navigation; the activity owns the network and the
        // WebView, so it only gets asked "fetch this course" / "play this scene".
        shell.setOnRequestCourse(this::requestCourseDetail);
        shell.setOnOpenScene(this::openScene);
        // The shell has no `Toast`; it asks the activity, which does. Used for
        // outcomes the screen itself cannot show — clearing progress turns the
        // report's numbers to zero, and zero looks the same as "nothing
        // happened".
        //
        // An explicit lambda rather than `this::toast`: `toast` returns void and
        // Kotlin's `(String) -> Unit` is `Function1<String, Unit>` on the Java
        // side, so the method reference does not type-check.
        shell.setOnNotify(
                message -> {
                    toast(message);
                    return kotlin.Unit.INSTANCE;
                });
        // The composer on the home screen: the shell hands us the sentence, and
        // the page makes the request because only it holds the owner cookie.
        shell.setGenerateHandler(this::generateCourse);
        // The gear on the home screen opens the same native settings panel the
        // activity already owns; it was reachable only from the library before.
        shell.setSettingsHandler(this::showSettingsDialog);
        // The settings screen's thinking row writes through the page, for the
        // reason requestCourses reads through it: the owner cookie is
        // HttpOnly, and a change sent from this process would be applied to
        // nobody's workspace.
        //
        // An explicit lambda rather than `this::putModelThinking`: Kotlin's
        // `(String) -> Unit` is `Function1<String, Unit>`, and Java cannot
        // adapt a `void` method reference to it ("void cannot be converted to
        // Unit"). A body that returns `Unit.INSTANCE` can.
        thinkingHost = new ModelThinkingHost(body -> {
            putModelThinking(body);
            return kotlin.Unit.INSTANCE;
        });
        // Hidden until the first paint: the splash owns the screen while the
        // runtime unpacks, and two loading screens would just compete.
        shell.setVisible(false);
        root.addView(shell.getView(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // The player: two narrow bars pinned to the top and bottom edges, with
        // nothing in between. A single full-screen ComposeView would swallow
        // every touch meant for the canvas; the WebView is inset to the gap
        // instead (see setPlayerVisible), so a tap in the middle reaches the
        // scene. See PlayerChromeHost for why the page reports the counter.
        playerChrome = new PlayerChromeHost(this);
        playerChrome.setOnBack(this::exitPlayer);
        playerChrome.setOnPrev(() -> dispatchPlayerCommand("prev"));
        playerChrome.setOnNext(() -> dispatchPlayerCommand("next"));
        playerChrome.setOnTogglePlay(() -> dispatchPlayerCommand("togglePlay"));
        playerChrome.setVisible(false);
        root.addView(playerChrome.getTopBar(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));
        root.addView(playerChrome.getBottomBar(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        LinearLayout splashGroup = new LinearLayout(this);
        splashGroup.setOrientation(LinearLayout.VERTICAL);
        splashGroup.setGravity(android.view.Gravity.CENTER);
        splashGroup.setBackgroundColor(Color.WHITE);
        splashGroup.setPadding(dp(32), dp(32), dp(32), dp(32));

        TextView title = new TextView(this);
        title.setText("MAICM");
        title.setTextSize(28);
        title.setTextColor(Color.rgb(17, 24, 39));
        title.setGravity(android.view.Gravity.CENTER);
        // A discoverable second route to the data menu, on the screen shown
        // while the runtime unpacks. The notification action is the one that
        // stays available afterwards.
        title.setOnLongClickListener(view -> {
            showDataMenu();
            return true;
        });
        splashGroup.addView(title);

        splashProgress = new ProgressBar(this);
        LinearLayout.LayoutParams progressParams =
                new LinearLayout.LayoutParams(dp(48), dp(48));
        progressParams.topMargin = dp(24);
        splashProgress.setIndeterminate(true);
        splashGroup.addView(splashProgress, progressParams);

        splashStatus = new TextView(this);
        splashPhase = "首次启动：正在解压运行时…";
        splashStatus.setText(splashPhase);
        splashStatus.setTextSize(14);
        splashStatus.setTextColor(Color.rgb(107, 114, 128));
        splashStatus.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams statusParams =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(20);
        splashGroup.addView(splashStatus, statusParams);

        // A labelled button on the splash, where a first-time user is already
        // looking. The long-press and notification routes still exist; this is
        // the one that does not have to be discovered.
        android.widget.Button splashSettings = new android.widget.Button(this);
        splashSettings.setText("应用设置");
        splashSettings.setAllCaps(false);
        splashSettings.setOnClickListener(v -> showSettingsDialog());
        LinearLayout.LayoutParams settingsParams =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        settingsParams.topMargin = dp(32);
        splashGroup.addView(splashSettings, settingsParams);

        splash = splashGroup;
        root.addView(splash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // A small draggable handle that stays reachable once the page loads.
        //
        // The page owns every touch after that, so an in-shell control has to
        // float above it. It is deliberately small, dimmed most of the time,
        // and draggable: the user can park it wherever it is least in the way,
        // and the position is remembered. Without it the only route in was the
        // notification action (absent until the user grants notifications) or
        // a long press on the splash title (gone once the page loads) — which
        // is exactly how it got to be unfindable.
        settingsHandle = buildSettingsHandle();
        // Hidden while the splash is up: the splash has its own labelled
        // "应用设置" button, and a floating circle over the logo would be noise.
        settingsHandle.setVisibility(View.GONE);
        // An explicit square, not WRAP_CONTENT: the handle is a FrameLayout
        // holding a fixed-size gear, and wrapping would measure against that
        // child with no padding of its own — a gear-sized tap target rather than
        // the 44dp the drag and clamp arithmetic assume.
        int handleSize = dp(HANDLE_SIZE_DP);
        FrameLayout.LayoutParams handleParams = new FrameLayout.LayoutParams(handleSize, handleSize);
        // Bottom-start, not top-end: the page has its own toolbar in the top
        // corners (a menu button on the left, language and display controls on
        // the right), and a floating control parked there reads as part of that
        // toolbar — which is exactly why this one went unnoticed.
        //
        // Lifted well clear of the bottom edge: every page that matters puts its
        // composer there (the home screen's "输入学习主题" field, the chat input,
        // a player's controls), and at 96dp the handle sat on top of that text.
        // 220dp clears a one-line composer plus the navigation bar with room to
        // spare, and the corner above it is empty on the pages checked.
        handleParams.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.START;
        handleParams.bottomMargin = dp(220);
        handleParams.leftMargin = dp(8);
        root.addView(settingsHandle, handleParams);
        restoreHandlePosition(handleParams);

        // A thin strip along the bottom edge that opens the data menu on a long
        // press: the fallback for anyone who drags the handle off screen.
        View menuStrip = new View(this);
        menuStrip.setBackgroundColor(Color.TRANSPARENT);
        menuStrip.setOnLongClickListener(view -> {
            showDataMenu();
            return true;
        });
        FrameLayout.LayoutParams stripParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24));
        stripParams.gravity = android.view.Gravity.BOTTOM;
        root.addView(menuStrip, stripParams);

        return root;
    }

    /**
     * Pad a full-screen container by the system bar insets.
     *
     * Applied to the root layout so both the WebView and the splash clear the
     * status bar (and, for devices that route bars through cutout insets, the
     * display cutout). The listener re-applies on rotation and on foldables,
     * where the inset height changes.
     *
     * Edge-to-edge is only enforced from Android 15 / targetSdk 35; on older
     * releases the status bar was already opaque and the window did not extend
     * under it, so the insets read as zero and this is a no-op there.
     */
    private void applyDisplayCutoutPadding(FrameLayout container) {
        // WindowInsets.Type and the ime() mask are API 30+. Below that the
        // platform still draws an opaque status bar and resizes for the
        // keyboard (adjustResize), so there is nothing to compensate for.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;

        final int basePaddingLeft = container.getPaddingLeft();
        final int basePaddingTop = container.getPaddingTop();
        final int basePaddingRight = container.getPaddingRight();
        final int basePaddingBottom = container.getPaddingBottom();

        android.view.View.OnApplyWindowInsetsListener listener = (view, insets) -> {
            android.graphics.Insets bars =
                    insets.getInsets(android.view.WindowInsets.Type.systemBars()
                            | android.view.WindowInsets.Type.displayCutout()
                            // adjustResize is ignored under edge-to-edge; the
                            // keyboard arrives here instead. Padding the bottom
                            // by it keeps the page's own input fields above the
                            // keyboard.
                            | android.view.WindowInsets.Type.ime());
            container.setPadding(
                    basePaddingLeft + bars.left,
                    basePaddingTop + bars.top,
                    basePaddingRight + bars.right,
                    basePaddingBottom + bars.bottom);
            // Consumed: the WebView content is the only thing here, and letting
            // the inset propagate would double-apply it inside the page.
            return insets.inset(bars.left, bars.top, bars.right, bars.bottom);
        };
        container.setOnApplyWindowInsetsListener(listener);

        // Request the insets once now; the listener keeps them fresh afterwards.
        container.requestApplyInsets();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @SuppressLint({"SetJavaScriptEnabled", "deprecation"})
    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        // The course list crosses this bridge (see CourseBridge): the page runs
        // the fetch because the owner cookie is HttpOnly, and hands the JSON
        // back here. The interface is only reachable from this WebView, which
        // loads loopback only.
        webView.addJavascriptInterface(new CourseBridge(), COURSE_BRIDGE);
        settings.setDomStorageEnabled(true);
        // The app is a single origin on loopback, and the server sets cookies
        // for its anonymous owner; without this every launch is a new owner.
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        // Neither overview mode nor a wide viewport: both make WebView lay the
        // The page out at a nominal desktop width and then scale it down, so CSS
        // media queries see a viewport far wider than the phone. The settings
        // dialog is the visible casualty — it picks its `sm:` (≥640px) layout
        // and renders as a half-width panel whose right side is off-screen,
        // which is why the 模型服务 tab could not be reached. The page already
        // declares `width=device-width, initial-scale=1`, so plain device-width
        // layout is what it expects.
        settings.setLoadWithOverviewMode(false);
        // TRUE, and the distinction matters: `setUseWideViewPort(false)` tells
        // the WebView to lay the page out at its own default width and ignore
        // the page's `<meta name="viewport">` entirely. That default is wide
        // (980px or the physical width in CSS px), so every `sm:`/`md:`
        // breakpoint matches and the whole app renders as a desktop layout
        // squeezed onto a phone — a settings panel 3/4 the width of the screen
        // with the page visible beside it, which is exactly the report that
        // prompted this.
        //
        // `true` makes the WebView honour the meta tag, so `width=device-width`
        // gives the page the phone's real CSS width and each breakpoint lands
        // where it was written for. `setLoadWithOverviewMode(false)` stays: with
        // a wide viewport honoured, overview mode would zoom the page out to fit
        // a desktop width it no longer uses.
        settings.setUseWideViewPort(true);
        // Font/webfont and XHR traffic is same-origin over http://127.0.0.1;
        // mixed-content blocking would otherwise drop requests the page makes
        // to absolute http URLs, and the CSP already permits only 'self'.
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        // The page is laid out in CSS pixels and its breakpoints assume the
        // device's own scale. Android's system font-size setting is inherited
        // by WebView as text zoom, so a user on 130% sees every label larger
        // than it was designed to be: headings wrap, buttons overflow, and
        // cards overlap. Pinned to 100% because the page's own type scale is
        // the only one that keeps the layout intact; the alternative is a
        // layout that changes shape with a setting the page cannot see.
        settings.setTextZoom(100);

        // Android 12+ can force dark mode onto pages that do not ask for it.
        // The app has its own theme switch (light / dark / follow system) and
        // paints both palettes itself, so an algorithmic inversion on top
        // produces double-inverted text and unreadable colour pairs.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.setAlgorithmicDarkeningAllowed(false);
        } else {
            settings.setForceDark(WebSettings.FORCE_DARK_OFF);
        }

        // Media and course assets are served from the loopback origin, and a
        // large response should not be re-fetched on every navigation.
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        // The bridge the page saves files through. `file-saver` builds a Blob
        // URL and clicks an anchor, which a WebView silently drops: it has no
        // download manager, and `blob:` never reaches a DownloadListener either.
        // Every export in the app — course zip, PPTX, standalone HTML, script —
        // produced nothing on a phone for exactly that reason.
        webView.addJavascriptInterface(new FileBridge(this), "OpenMAICFiles");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost();
                // Anything off loopback is a real external link: hand it to the
                // system browser rather than navigating the app away.
                if (host != null && !host.equals("127.0.0.1") && !host.equals("localhost")) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception error) {
                        Log.w(TAG, "no handler for " + uri, error);
                    }
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (splash != null && splash.getVisibility() == View.VISIBLE) {
                    splash.setVisibility(View.GONE);
                    // The native home is the app's home now.
                    //
                    // This used to reveal the page: the shell was a library, and
                    // a library with nothing in it was a door with no room behind
                    // it, so landing on the web home at least offered something to
                    // do. The native home has the composer, so that argument no
                    // longer holds — and revealing the page here would cover the
                    // home with a website on every launch, no matter what the
                    // shell drew.
                    //
                    // The page still loads underneath: it holds the owner cookie,
                    // it answers `requestCourses`, and the player and the workbench
                    // are it. It is simply not what the user sees first.
                    showShell();
                }
                // Ask for the library on every load: the page navigates after a
                // course is created or deleted, and the shell's list has to
                // follow. The in-page flag makes this a no-op on the same
                // document.
                requestCourses(view);
                injectFileSaveBridge(view);
                // A settings screen opened from the splash asked for the model
                // settings before this page existed and was told so. Now the
                // bridge is there: ask again rather than leaving the row on the
                // error the user was shown a second ago.
                if (isSettingsOpen() && thinkingHost != null && thinkingHost.getState() == null) {
                    thinkingHost.load();
                    requestModelThinking();
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                // Page errors are otherwise invisible on a device without a
                // remote debugger attached.
                Log.i(TAG, "[web] " + message.message() + " @" + message.lineNumber());
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                // The classroom's media tools ask for the microphone and
                // camera; WebView requires an explicit grant.
                request.grant(request.getResources());
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileChooserCallback != null) {
                    fileChooserCallback.onReceiveValue(null);
                }
                fileChooserCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                    return true;
                } catch (Exception error) {
                    Log.w(TAG, "could not open the file chooser", error);
                    fileChooserCallback = null;
                    return false;
                }
            }
        });
    }

    // ------------------------------------------------------------- lifecycle

    private void startServerAndLoad() {
        // Raise the foreground service first, so the runtime is never running
        // inside a process Android is free to freeze.
        ServerKeepAliveService.start(this);
        startElapsedTimer();
        new Thread(() -> {
            try {
                File payload = NodePayload.ensureUnpacked(this);
                Log.i(TAG, "payload at " + payload);
                NodePayload.start(this, payload);
                waitForServerThenLoad();
            } catch (Exception error) {
                Log.e(TAG, "startup failed", error);
                showFailure(error);
            }
        }, "openmaic-boot").start();
    }

    /**
     * Show how long startup has taken, next to the phase text.
     *
     * The phase lines arrive every few seconds at best, and one of them ("打开
     * 本地数据库") can legitimately sit for half a minute on a cold start. A
     * counter is what tells an impatient user the app is alive and roughly how
     * long is left, without anyone having to interpret the phases.
     */
    private void startElapsedTimer() {
        splashStartedAt = System.currentTimeMillis();
        final android.os.Handler handler = new android.os.Handler(getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (serverWasReady || splash == null || splash.getVisibility() != View.VISIBLE) {
                    return; // Done: stop ticking, leave the last text alone.
                }
                renderSplashStatus();
                handler.postDelayed(this, 1000);
            }
        };
        handler.postDelayed(tick, 1000);
    }

    /**
     * Poll the server until it answers.
     *
     * The runtime is ready when the port accepts connections, and there is no
     * callback from Node to Java here (the JNI call never returns), so polling
     * is the whole handshake. It also tolerates the runtime being slow to warm
     * up — the first request compiles the route graph, which on a phone is
     * seconds, not milliseconds.
     */
    private void waitForServerThenLoad() throws InterruptedException {
        long deadline = System.currentTimeMillis() + BOOT_TIMEOUT_MS;
        // The progress text comes from the server itself (OPENMAIC_STATUS lines
        // via onNodeStatus); this loop only watches for the port and hands over.
        while (System.currentTimeMillis() < deadline) {
            if (portAcceptsConnections()) {
                serverWasReady = true;
                runOnUiThread(() -> {
                    if (shell != null) shell.updateStatus("本地服务已就绪", true);
                    webView.loadUrl(START_URL);
                });
                maybeCheckForUpdatesOnLaunch();
                return;
            }
            Thread.sleep(400);
        }
        showFailure(new IllegalStateException("服务在 " + (BOOT_TIMEOUT_MS / 1000) + " 秒内没有启动"));
    }

    /**
     * Launch-time update check, when the user asked for one.
     *
     * Silent on failure and on "nothing newer": a check nobody asked to see
     * should not interrupt a course. Only an actual newer build opens a
     * dialog, and it opens once per launch.
     */
    private void maybeCheckForUpdatesOnLaunch() {
        if (!DeviceSettings.readAutoCheckUpdates(this)) return;
        String channel = DeviceSettings.readUpdateChannel(this);
        checkForUpdates(channel, false);
    }

    /**
     * Teach the page to hand its downloads to the shell.
     *
     * `file-saver` ends in an anchor with a `download` attribute and a `blob:`
     * href, then clicks it. A WebView drops that on the floor: it has no
     * download manager, and `blob:` never reaches a DownloadListener — so every
     * export (course zip, PPTX, standalone HTML, script) looked like it worked
     * and produced no file.
     *
     * The script below listens in the capture phase, before the anchor's own
     * handler navigates, reads the Blob as base64 and hands it to
     * {@link FileBridge}. It is injected per page because it has to survive a
     * reload, and it is idempotent so a second injection is harmless.
     *
     * A `data:` href is handled the same way: `file-saver` falls back to one
     * when `URL.createObjectURL` is unavailable, and it has the same outcome.
     */
    private void injectFileSaveBridge(WebView view) {
        view.evaluateJavascript(FILE_SAVE_BRIDGE_JS, null);
    }

    /**
     * The injected script.
     *
     * Deliberately plain ES5-era JavaScript with no optional chaining or arrow
     * functions: it runs in whatever WebView the device ships, and a syntax
     * error would take the whole save path down silently.
     */
    private static final String FILE_SAVE_BRIDGE_JS =
            "(function () {\n"
                    + "  if (window.__openmaicFileBridge) return;\n"
                    + "  if (!window.OpenMAICFiles) return;\n"
                    + "  window.__openmaicFileBridge = true;\n"
                    + "\n"
                    + "  function reportError(message) {\n"
                    + "    if (window.console && console.warn) console.warn('[openmaic] save:', message);\n"
                    + "  }\n"
                    + "\n"
                    + "  function base64FromBlob(blob, done) {\n"
                    + "    var reader = new FileReader();\n"
                    + "    reader.onloadend = function () {\n"
                    + "      var result = reader.result || '';\n"
                    + "      var comma = result.indexOf(',');\n"
                    + "      done(comma >= 0 ? result.slice(comma + 1) : '');\n"
                    + "    };\n"
                    + "    reader.onerror = function () { done(''); };\n"
                    + "    reader.readAsDataURL(blob);\n"
                    + "  }\n"
                    + "\n"
                    + "  function handOff(blob, name, mime) {\n"
                    + "    if (!blob) return false;\n"
                    + "    base64FromBlob(blob, function (encoded) {\n"
                    + "      if (!encoded) { reportError('read failed'); return; }\n"
                    + "      var ok = false;\n"
                    + "      try {\n"
                    + "        ok = window.OpenMAICFiles.save(encoded, name || 'download', mime || blob.type || 'application/octet-stream');\n"
                    + "      } catch (error) {\n"
                    + "        reportError(String(error));\n"
                    + "        return;\n"
                    + "      }\n"
                    + "      if (!ok) {\n"
                    + "        try { reportError(window.OpenMAICFiles.lastError()); } catch (ignored) {}\n"
                    + "      }\n"
                    + "    });\n"
                    + "    return true;\n"
                    + "  }\n"
                    + "\n"
                    + "  // file-saver resolves the Blob through a temporary object URL. Cache\n"
                    + "  // it here so the click handler can recover the bytes from the href.\n"
                    + "  var nativeCreate = URL.createObjectURL;\n"
                    + "  if (nativeCreate) {\n"
                    + "    URL.createObjectURL = function (blob) {\n"
                    + "      var url = nativeCreate.call(URL, blob);\n"
                    + "      try { window.__openmaicBlobs = window.__openmaicBlobs || {}; window.__openmaicBlobs[url] = blob; } catch (ignored) {}\n"
                    + "      return url;\n"
                    + "    };\n"
                    + "  }\n"
                    + "\n"
                    + "  document.addEventListener('click', function (event) {\n"
                    + "    var node = event.target;\n"
                    + "    while (node && node !== document && !(node.tagName && node.tagName.toLowerCase() === 'a')) {\n"
                    + "      node = node.parentNode;\n"
                    + "    }\n"
                    + "    if (!node || node === document || !node.getAttribute) return;\n"
                    + "    if (!node.hasAttribute('download')) return;\n"
                    + "    var href = node.getAttribute('href') || '';\n"
                    + "    var name = node.getAttribute('download') || 'download';\n"
                    + "    var blob = null;\n"
                    + "    if (window.__openmaicBlobs && window.__openmaicBlobs[href]) {\n"
                    + "      blob = window.__openmaicBlobs[href];\n"
                    + "    }\n"
                    + "    if (!blob) return; // Not one of ours: let WebView do what it does.\n"
                    + "    event.preventDefault();\n"
                    + "    event.stopPropagation();\n"
                    + "    handOff(blob, name, blob.type);\n"
                    + "  }, true);\n"
                    + "})();";

    private boolean portAcceptsConnections() {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", SERVER_PORT), 500);
            return true;
        } catch (Exception notYet) {
            return false;
        }
    }

    // ------------------------------------------------------- surface switching

    /**
     * Show the native home, keeping the WebView alive underneath.
     *
     * INVISIBLE rather than GONE on the WebView: GONE re-measures it to zero,
     * and some WebView builds suspend timers and media while the view has no
     * size — which would break the "the conversation is still running" promise
     * this whole arrangement exists for. INVISIBLE keeps the layout intact.
     */
    private void showShell() {
        // The player belongs to the web surface: its bars and the WebView inset
        // that made room for them go away with it.
        if (playerVisible) setPlayerVisible(false);
        if (shell != null) shell.setVisible(true);
        if (webView != null) webView.setVisibility(View.INVISIBLE);
        // The handle floats above everything; over the home it would look like
        // part of the shell and compete with the "网页版" action.
        if (settingsHandle != null) settingsHandle.setVisibility(View.GONE);
    }

    /** Reveal the page. The shell stays composed, so coming back is instant. */
    private void showWeb() {
        if (shell != null) shell.setVisible(false);
        if (webView != null) webView.setVisibility(View.VISIBLE);
        if (settingsHandle != null) settingsHandle.setVisibility(View.VISIBLE);
        // The handle only exists on the page, and arriving here is the first
        // moment it matters: light it so it is not already a smudge.
        if (wakeHandle != null) wakeHandle.run();
    }

    // ---------------------------------------------------------- course generation

    /**
     * Start a generation from the sentence typed on the native home screen.
     *
     * Runs in the page, not here. `POST /api/agent/sessions` is scoped to the
     * caller's owner, and that owner is an **HttpOnly** cookie
     * (`lib/server/identity/anonymous-cookie.ts`). `CookieManager.getCookie()`
     * cannot see it and an HTTP client in this process would come back owning
     * nothing — the course would be created for nobody and the library, which
     * the page lists with its own cookie, would never show it.
     *
     * So the request is made by the page and the result is pushed back through
     * `openmaicNative`, the same arrangement `requestCourses` uses.
     *
     * Two steps, because creating the conversation and naming the course are
     * different acts:
     *
     *  1. `POST /api/agent/sessions` with the sentence as `prompt`. The server
     *     mints the durable session and delivers the message as its first turn,
     *     so the run is admitted on the ordinary path rather than through a
     *     second, session-creating one.
     *  2. The session id becomes the URL the classroom opens on. Opening it
     *     makes the workbench that conversation, which is where the generated
     *     scenes appear as they are produced.
     */
    private void generateCourse(String prompt) {
        if (webView == null || prompt == null || prompt.trim().isEmpty()) return;
        if (shell != null) shell.updateStatus("正在创建课程…", shell.isReady());

        // JSON-escaped rather than interpolated raw: the user's sentence is
        // arbitrary text, and a quote or a newline in it would otherwise end the
        // string literal and fail as a syntax error inside the page — a silent
        // no-op with nothing on screen to explain it.
        String encoded = JSONObject.quote(prompt.trim());
        webView.evaluateJavascript(
                "(function(){"
                        + "var prompt = " + encoded + ";"
                        + "fetch('/api/agent/sessions',{"
                        + "  method:'POST',"
                        + "  credentials:'same-origin',"
                        + "  headers:{'Content-Type':'application/json'},"
                        + "  body:JSON.stringify({prompt:prompt,language:'zh'})"
                        + "})"
                        + ".then(function(r){return r.ok?r.json():Promise.reject(new Error('HTTP '+r.status))})"
                        + ".then(function(s){"
                        + "  openmaicNative.onGenerationStarted(JSON.stringify({id:s.id,prompt:prompt}));"
                        + "})"
                        + ".catch(function(e){"
                        + "  openmaicNative.onGenerationFailed(String(e && e.message || e));"
                        + "});"
                        + "return 'asked';"
                        + "})()",
                null);
    }

    // ------------------------------------------------------------ course library

    /**
     * Receives the course library from the page.
     *
     * `@JavascriptInterface` callbacks arrive on a binder thread, so the state
     * write hops to the UI thread — Compose snapshot state is not safe to touch
     * from anywhere else.
     */
    /**
     * Open the workbench on one conversation.
     *
     * `?session=` is the page's own deep link — the same one it writes when a
     * course is opened from the library — so this needs no endpoint of its own.
     * The workbench is where a run's progress and its generated scenes appear;
     * there is no native equivalent, and inventing one would mean duplicating
     * the conversation stream in Kotlin.
     */
    private void openSession(String sessionId) {
        showWeb();
        if (webView == null) return;
        webView.loadUrl(START_URL + "workspace?session=" + Uri.encode(sessionId));
    }

    private final class CourseBridge {
        @JavascriptInterface
        public void onCourses(String json) {
            if (json == null) return;
            runOnUiThread(() -> {
                if (shell != null) shell.onCoursesJson(json);
            });
        }

        /**
         * `GET /api/model-config` answered, verbatim.
         *
         * The same view the web settings dialog reads, so the native row and the
         * web card cannot disagree about a model's levels: both come from one
         * server response rather than from a table kept in two places.
         */
        @JavascriptInterface
        public void onModelConfig(String json) {
            if (json == null) return;
            runOnUiThread(() -> {
                if (thinkingHost != null) thinkingHost.accept(json);
            });
        }

        /** The read failed. Reported on the row instead of leaving it loading. */
        @JavascriptInterface
        public void onModelConfigFailed(String reason) {
            final String why = reason == null || reason.isEmpty() ? "读取模型设置失败。" : reason;
            runOnUiThread(() -> {
                if (thinkingHost != null) thinkingHost.fail(why);
            });
        }

        /** `PUT /api/model-config` answered with the new view. */
        @JavascriptInterface
        public void onModelThinkingSaved(String json) {
            if (json == null) return;
            runOnUiThread(() -> {
                if (thinkingHost != null) thinkingHost.saved(json);
            });
        }

        /**
         * The write was refused. A conflict is the interesting one: the
         * revision moved (the web page, or a second tap), so the row is stale
         * and has to be read again rather than shown as if it had been saved.
         */
        @JavascriptInterface
        public void onModelThinkingFailed(String reason) {
            final String why = reason == null || reason.isEmpty() ? "保存失败。" : reason;
            runOnUiThread(() -> {
                if (thinkingHost != null) thinkingHost.saveFailed(why);
                requestModelThinking();
            });
        }

        /**
         * `{ id, prompt }` once `POST /api/agent/sessions` has minted a session.
         *
         * The session is the classroom's address: opening it puts the workbench
         * on that conversation, which is where generated scenes appear. Landing
         * there rather than on the library is what makes the tap feel like the
         * start of the course instead of a detour.
         */
        @JavascriptInterface
        public void onGenerationStarted(String json) {
            if (json == null) return;
            String sessionId = "";
            try {
                sessionId = new JSONObject(json).optString("id");
            } catch (Exception ignored) {
                // A malformed reply still means a session exists; fall through to
                // the library, which is a worse landing spot but not a dead end.
            }
            final String id = sessionId;
            runOnUiThread(() -> {
                if (shell != null) shell.updateStatus("课程生成中…", true);
                if (!id.isEmpty()) {
                    openSession(id);
                } else {
                    showWeb();
                }
            });
        }

        /**
         * The generation never started. Reported rather than swallowed: the
         * alternative is a button that appears to do nothing.
         */
        @JavascriptInterface
        public void onGenerationFailed(String reason) {
            final String why = reason == null ? "" : reason;
            runOnUiThread(() -> {
                if (shell != null) {
                    shell.updateStatus("无法创建课程：" + why, true);
                }
                toast("无法创建课程：" + why);
            });
        }

        @JavascriptInterface
        public void onCourseDetail(String json) {
            if (json == null) return;
            runOnUiThread(() -> {
                if (shell != null) shell.onCourseDetailJson(json);
            });
        }

        /**
         * `{ index, total, title, canPrev, canNext, playing, canPlay }` from the
         * embedded classroom (components/classroom/embed-bridge.tsx).
         *
         * The player chrome never reads the course document itself: the page
         * already knows which scene is up, whether another one exists and
         * whether the engine is running, and re-deriving that here would mean
         * two sources of truth for one counter — and, for `playing`, a button
         * whose glyph disagreed with the canvas.
         */
        @JavascriptInterface
        public void onScene(String json) {
            if (json == null) return;
            runOnUiThread(() -> {
                if (playerChrome != null && playerVisible) playerChrome.onSceneJson(json);
            });
        }
    }

    /**
     * Ask the page for the library, once per document load.
     *
     * The page performs the request rather than this app: the owner cookie is
     * HttpOnly, so `CookieManager.getCookie()` cannot see it and a native HTTP
     * client would come back with an empty library. The flag lives on `window`,
     * so it resets on navigation — after the user creates or deletes a course in
     * the web app, the next load refreshes the list.
     */
    private void requestCourses(WebView view) {
        view.evaluateJavascript(
                "(function(){"
                        + "if(window.__openmaicCoursesAsked)return 'skip';"
                        + "window.__openmaicCoursesAsked=true;"
                        + "fetch('/api/stages',{credentials:'same-origin'})"
                        + ".then(function(r){return r.ok?r.json():{stages:[]}})"
                        + ".then(function(d){openmaicNative.onCourses(JSON.stringify(d))})"
                        + ".catch(function(){openmaicNative.onCourses('{\"stages\":[]}')});"
                        + "return 'asked';"
                        + "})()",
                null);
    }

    /**
     * Read the course model's thinking settings from the page.
     *
     * `GET /api/model-config`, not a native HTTP request: the owner identity is
     * an HttpOnly cookie this process cannot read, so a request made here would
     * be answered for a fresh anonymous owner with no model configured. The page
     * is already on that origin with that cookie, which is why every other
     * server read in this class goes the same way.
     *
     * Not guarded by a `window` flag (unlike the course list): opening the
     * settings screen is a deliberate act, and each opening should see the
     * current value — including one the web page changed while it was closed.
     */
    private void requestModelThinking() {
        if (webView == null) {
            if (thinkingHost != null) thinkingHost.fail("本地服务还没有准备好。");
            return;
        }
        webView.evaluateJavascript(
                "(function(){"
                        + "if(!window.openmaicNative){return 'no-bridge';}"
                        + "fetch('/api/model-config',{credentials:'same-origin',"
                        + "cache:'no-store'})"
                        + ".then(function(r){"
                        + "  if(r.status===404){"
                        + "    openmaicNative.onModelConfigFailed('这个版本没有把模型设置存在服务端。');"
                        + "    return null;"
                        + "  }"
                        + "  if(!r.ok){"
                        + "    openmaicNative.onModelConfigFailed('HTTP '+r.status);"
                        + "    return null;"
                        + "  }"
                        + "  return r.text();"
                        + "})"
                        + ".then(function(t){if(t){openmaicNative.onModelConfig(t);}})"
                        + ".catch(function(e){"
                        + "  openmaicNative.onModelConfigFailed(String(e && e.message || e));"
                        + "});"
                        + "return 'asked';"
                        + "})()",
                // The script answers `no-bridge` (and nothing else) when the
                // page has not loaded yet; the settings screen can be opened
                // from the splash before it has. Without this the row would sit
                // on "正在读取…" forever. `onPageFinished` asks again once the
                // bridge exists.
                value -> {
                    if ("\"no-bridge\"".equals(value) && thinkingHost != null) {
                        thinkingHost.fail("本地服务还没有准备好，稍后再试。");
                    }
                });
    }

    /**
     * Write one thinking change from the page.
     *
     * The body is built in Kotlin (`modelThinkingChangeBody`), where it can be
     * tested without a device; this only hands it over and reports the answer.
     * `Content-Type` is required: the route parses the body as JSON and answers
     * 400 without it.
     */
    private void putModelThinking(String body) {
        if (webView == null) {
            if (thinkingHost != null) thinkingHost.saveFailed("本地服务还没有准备好。");
            return;
        }
        String encoded = JSONObject.quote(body);
        webView.evaluateJavascript(
                "(function(){"
                        + "var body = " + encoded + ";"
                        + "fetch('/api/model-config',{"
                        + "  method:'PUT',"
                        + "  credentials:'same-origin',"
                        + "  headers:{'Content-Type':'application/json'},"
                        + "  body:body"
                        + "})"
                        + ".then(function(r){"
                        + "  return r.text().then(function(t){return {ok:r.ok,status:r.status,text:t};});"
                        + "})"
                        + ".then(function(a){"
                        + "  if(a.ok){openmaicNative.onModelThinkingSaved(a.text);return;}"
                        + "  var why = 'HTTP '+a.status;"
                        + "  try{"
                        + "    var e = JSON.parse(a.text);"
                        + "    if(e && e.error && e.error.code==='CONFLICT'){"
                        + "      why='设置已在别处更改，已经重新读取。';"
                        + "    } else if(e && e.error && e.error.code==='SLOT_LOCKED'){"
                        + "      why='管理员已固定这项，未更改。';"
                        + "    } else if(e && e.error && e.error.message){"
                        + "      why=e.error.message;"
                        + "    }"
                        + "  }catch(ignored){}"
                        + "  openmaicNative.onModelThinkingFailed(why);"
                        + "})"
                        + ".catch(function(e){"
                        + "  openmaicNative.onModelThinkingFailed(String(e && e.message || e));"
                        + "});"
                        + "return 'asked';"
                        + "})()",
                null);
    }

    /**
     * Fetch one course's document for the shell's scene list.
     *
     * Same reason as [requestCourses]: the page makes the request because the
     * owner cookie is HttpOnly. The document includes every scene's content, but
     * the Kotlin side reads only id / title / order / type.
     */
    private void requestCourseDetail(String courseId) {
        if (webView == null || courseId == null || courseId.isEmpty()) return;
        // JSONObject.quote, not string concatenation: the id comes from the page,
        // and this string is evaluated as JavaScript.
        webView.evaluateJavascript(
                "(function(){"
                        + "fetch('/api/stages/'+" + JSONObject.quote(courseId) + ",{credentials:'same-origin'})"
                        + ".then(function(r){return r.ok?r.json():null})"
                        + ".then(function(d){openmaicNative.onCourseDetail(d?JSON.stringify(d):'')})"
                        + ".catch(function(){openmaicNative.onCourseDetail('')});"
                        + "return 'asked';"
                        + "})()",
                null);
    }

    /**
     * Play one scene in the web surface.
     *
     * `?scene=<id>` is the web app's own deep link (lib/classroom/scene-deep-link.ts),
     * the same mechanism exported decks use — so opening a scene needs no new
     * endpoint on the server.
     */
    private void openScene(String courseId, String sceneId) {
        if (webView == null || courseId == null || courseId.isEmpty()) return;
        showWeb();
        if (playerChrome != null) {
            playerChrome.reset(shell != null ? shell.currentCourseTitle() : "");
            setPlayerVisible(true);
        }
        // `embed=1` is the page's own instruction to keep only the canvas: the
        // header and the control strip it would otherwise draw are hidden by
        // CSS, and the scene state is reported to this app instead (see
        // lib/classroom/embed-mode.ts and components/classroom/embed-bridge.tsx).
        String url = START_URL + "classroom/" + Uri.encode(courseId) + "?embed=1";
        if (sceneId != null && !sceneId.isEmpty()) {
            url += "&scene=" + Uri.encode(sceneId);
        }
        webView.loadUrl(url);
    }

    /**
     * Show or hide the player's bars and inset the page to the gap between them.
     *
     * A layout margin, not padding: the page's own `100vh` has to equal the
     * visible canvas height, otherwise the canvas is laid out for a screen it
     * cannot see and ends up cropped under the bottom bar.
     */
    private void setPlayerVisible(boolean visible) {
        playerVisible = visible;
        if (playerChrome != null) playerChrome.setVisible(visible);
        if (webView == null) return;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) webView.getLayoutParams();
        params.topMargin = visible && playerChrome != null ? dp(playerChrome.getTopHeightDp()) : 0;
        params.bottomMargin =
                visible && playerChrome != null ? dp(playerChrome.getBottomHeightDp()) : 0;
        webView.setLayoutParams(params);
        if (settingsHandle != null) {
            settingsHandle.setVisibility(visible ? View.GONE : View.VISIBLE);
        }
    }

    /** Leave the player, keeping the course page underneath. */
    private void exitPlayer() {
        if (!playerVisible) {
            showShell();
            return;
        }
        setPlayerVisible(false);
        showShell();
    }

    /**
     * Drive the page's own navigation. The commands are constants, so no string
     * from the page is ever concatenated into the evaluated source.
     */
    private void dispatchPlayerCommand(String command) {
        if (webView == null) return;
        webView.evaluateJavascript(
                "(function(){var b=window.__maicm;if(b&&typeof b." + command + "==='function')b."
                        + command + "();})()",
                null);
    }

    private void setStatus(String text) {
        runOnUiThread(() -> {
            splashPhase = text == null ? "" : text;
            renderSplashStatus();
        });
    }

    /**
     * Phase text plus elapsed seconds.
     *
     * The phase line comes from the server and changes a few times per boot; the
     * seconds come from a timer and change every second. Showing both together
     * answers both questions an impatient user has — what is it doing, and is it
     * stuck.
     */
    private void renderSplashStatus() {
        if (splashStatus == null) return;
        if (splashStartedAt < 0) {
            splashStatus.setText(splashPhase);
            return;
        }
        long seconds = (System.currentTimeMillis() - splashStartedAt) / 1000;
        splashStatus.setText(splashPhase + "（已等待 " + seconds + " 秒）");
    }

    /**
     * Attach to a server that is already listening, without starting one.
     *
     * Replays what {@link #waitForServerThenLoad} does on success — hide the
     * splash, load the page, refresh the course library — because from the page's
     * point of view nothing changed. The runtime, its PGlite database and any
     * generation run in progress are all still there; only the activity was
     * rebuilt.
     *
     * The foreground service is raised first: it may have been what the system
     * killed, and the runtime must not sit in a process Android is free to
     * freeze while the user watches a course generate.
     */
    private void adoptRunningServer() {
        Log.i(TAG, "attaching to the server already listening on " + SERVER_PORT);
        ServerKeepAliveService.start(this);
        serverWasReady = true;
        runOnUiThread(() -> {
            if (splash != null) splash.setVisibility(View.GONE);
            if (shell != null) shell.updateStatus("本地服务已就绪", true);
            if (webView != null) {
                webView.loadUrl(START_URL);
                requestCourses(webView);
            }
        });
    }

    private void showFailure(Throwable error) {
        runOnUiThread(() -> {
            // Freezes both the phase callback and the elapsed timer: whatever
            // failed has to stay on screen until the user acts on it.
            serverWasReady = true;
            if (splash == null) return;
            splash.setVisibility(View.VISIBLE);
            if (splashProgress != null) splashProgress.setVisibility(View.GONE);
            if (splashStatus != null) {
                splashStatus.setText("启动失败：\n" + error
                        + "\n\n请查看 logcat（MAICMNode / MAICM）中的详细日志。");
            }
        });
    }

    // ------------------------------------------------------------ back/exit

    /**
     * The backup/restore entry.
     *
     * Reached from the ongoing notification's action — the one surface that
     * stays available while the app runs, since the WebView owns every touch
     * once the page loads. The splash title is a second, discoverable route for
     * the first launch.
     */
    private void showDataMenu() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("数据")
                .setItems(new String[] {"导出数据…", "恢复数据…", "应用设置…"}, (dialog, which) -> {
                    if (which == 0) startBackup();
                    else if (which == 1) startRestore();
                    else showSettingsDialog();
                })
                .show();
    }

    /**
     * The app's own switches.
     *
     * Deliberately minimal: everything the web UI configures (providers, model
     * settings) already has a screen; this is only for switches that belong to
     * the shell around it.
     */
    /**
     * The always-available settings handle: a small dimmed circle that opens the
     * settings dialog on tap and can be dragged.
     *
     * Dimmed at rest so it does not compete with the page, opaque while
     * touched. Dragging uses raw deltas and writes the final position into the
     * layout params, so the page underneath never sees the gesture.
     *
     * The gear is drawn rather than set as the `⚙` character. That codepoint
     * comes from whichever emoji or symbol font the device maps it to, and on a
     * phone it rendered as anything from a tiny outline to a colour emoji to a
     * missing-glyph box. A vector drawable looks the same everywhere.
     */
    private View buildSettingsHandle() {
        FrameLayout handle = new FrameLayout(this);
        int size = HANDLE_SIZE_DP;

        android.graphics.drawable.GradientDrawable background =
                new android.graphics.drawable.GradientDrawable();
        background.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        // A near-white fill with a light hairline. The previous version used a
        // 2dp stroke at 35% black, which reads as a dirty rim on a white page
        // and made the circle look heavier than the 20dp gear inside it. A
        // 1dp stroke at 12% is enough to separate it from white without
        // drawing attention to the edge.
        background.setColor(Color.argb(245, 252, 252, 254));
        background.setStroke(dp(1), Color.argb(30, 0, 0, 0));
        handle.setBackground(background);
        // A softer, wider shadow: elevation's default is tight and dark, which
        // at 44dp looks like a sticker rather than something floating.
        handle.setElevation(dp(6));
        handle.setAlpha(RESTING_ALPHA);
        handle.setContentDescription("应用设置");

        // A larger gear inside the same circle. At 20dp in a 44dp circle the mark
        // was small enough to read as a dot at a glance; 22dp fills more of the
        // disc and, with the trapezoid teeth, is legible as a gear at 1x.
        android.widget.ImageView gear = new android.widget.ImageView(this);
        gear.setImageDrawable(new GearDrawable(dp(22), Color.rgb(31, 41, 55)));
        gear.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams gearParams = new FrameLayout.LayoutParams(dp(22), dp(22));
        gearParams.gravity = android.view.Gravity.CENTER;
        handle.addView(gear, gearParams);

        handle.setOnClickListener(v -> showSettingsDialog());

        // Fade scheduling: every interaction pushes the idle deadline out, and
        // the handle returns to RESTING_ALPHA on its own. `wake` is held on the
        // view so the touch listener and the settings toggle can reach it.
        Runnable fadeOut = () -> {
            if (handle.getAlpha() <= RESTING_ALPHA) return;
            handle.animate()
                    .alpha(RESTING_ALPHA)
                    .setDuration(420)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
        };
        Runnable wake = () -> {
            handle.removeCallbacks(fadeOut);
            handle.animate().cancel();
            handle.setAlpha(ACTIVE_ALPHA);
            handle.postDelayed(fadeOut, IDLE_FADE_DELAY_MS);
        };
        // Release wants "stay bright for the idle delay, then fade" — the same
        // tail as `wake` without re-setting the alpha, which would restart the
        // animation the finger just finished with.
        Runnable scheduleFade = () -> {
            handle.removeCallbacks(fadeOut);
            handle.postDelayed(fadeOut, IDLE_FADE_DELAY_MS);
        };
        handle.setTag(scheduleFade);
        // Held separately so a surface change can light it up: arriving on the
        // page is when the handle first becomes relevant, and a control that is
        // already faded at that moment is one the user has to hunt for.
        this.wakeHandle = wake;
        // Start bright for a moment so a first-run user notices it exists, then
        // settle. A handle that has never been bright is invisible the first
        // time and looks like a smudge.
        handle.setAlpha(ACTIVE_ALPHA);
        handle.postDelayed(fadeOut, IDLE_FADE_DELAY_MS + 1200L);

        handle.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int downLeft, downTop;
            private boolean dragging;

            @Override
            public boolean onTouch(View view, android.view.MotionEvent event) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        // Measure where the handle actually is rather than
                        // trusting the margins: while gravity-anchored the
                        // margins are zero and the view sits at its anchor.
                        int[] location = new int[2];
                        view.getLocationInWindow(location);
                        downLeft = location[0];
                        downTop = location[1];
                        dragging = false;
                        // Bright for the duration of the gesture, and the idle
                        // timer restarts on release rather than here — a drag
                        // that lasts ten seconds should not fade mid-drag.
                        view.animate().cancel();
                        view.setAlpha(ACTIVE_ALPHA);
                        // Consume the down. Returning false here ended the
                        // gesture before it started: the parent keeps the
                        // stream, no ACTION_MOVE ever arrives, and dragging did
                        // nothing at all. A tap is distinguished on release
                        // instead — see below.
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && Math.hypot(dx, dy) < dp(8)) return true;
                        dragging = true;
                        params.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                        int[] clamped = clampToScreen(downLeft + Math.round(dx), downTop + Math.round(dy));
                        params.leftMargin = clamped[0];
                        params.topMargin = clamped[1];
                        view.setLayoutParams(params);
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        // Restart the idle countdown rather than fading at once:
                        // a tap that opens the settings panel and returns should
                        // find the handle still lit.
                        Object waker = view.getTag();
                        if (waker instanceof Runnable) {
                            view.removeCallbacks((Runnable) waker);
                            view.postDelayed((Runnable) waker, 1L);
                        }
                        // Hand the stream back, or the parent keeps skipping
                        // interception for the rest of the session.
                        view.getParent().requestDisallowInterceptTouchEvent(false);
                        if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP
                                && Math.hypot(event.getRawX() - downRawX, event.getRawY() - downRawY) < dp(8)) {
                            // A press that never travelled: treat it as the tap
                            // it was meant to be.
                            view.performClick();
                            return true;
                        }
                        if (dragging) {
                            // Settle against the nearer side, so the handle
                            // stops being something the user has to place and
                            // becomes something parked out of the way.
                            int[] snapped = snapToEdge(params.leftMargin, params.topMargin);
                            params.leftMargin = snapped[0];
                            params.topMargin = snapped[1];
                            view.setLayoutParams(params);
                            rememberHandlePosition(params.leftMargin, params.topMargin);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
        return handle;
    }

    /** Size of the handle in dp. Also its tap target. */
    private static final int HANDLE_SIZE_DP = 44;

    /**
     * Opacity when the handle is being touched or was just moved.
     *
     * Higher than the idle value on purpose: while the finger is on it, the
     * handle should look like the thing being manipulated.
     */
    private static final float ACTIVE_ALPHA = 1.0f;

    /**
     * Opacity after a few seconds without interaction, and the value the handle
     * rests at on a fresh install.
     *
     * The page underneath is content the user is reading. A control pinned over
     * it that stays at 82% is a control that competes with every paragraph, and
     * the reason this one went unnoticed for a while is that it looked like part
     * of the page's own chrome. Dimming to a third makes it findable when looked
     * for and ignorable when not — which is what a floating control is for.
     */
    private static final float RESTING_ALPHA = 0.34f;

    /** Opacity while the handle is bobbing, so the wake-up is visible. */
    private static final float WAKING_ALPHA = 0.9f;

    /** How long after the last touch the handle fades back down. */
    private static final long IDLE_FADE_DELAY_MS = 2600L;

    /**
     * Keep the handle fully on screen.
     *
     * The old drag only clamped at zero, so a gesture toward the edge could park
     * the handle past the right or bottom boundary — still present in the
     * hierarchy, invisible, and impossible to grab again. The limits are the
     * parent's measured size, and they are recomputed on every move so a
     * rotation mid-drag cannot leave it outside.
     */
    private int[] clampToScreen(int left, int top) {
        View parent = settingsHandle != null ? (View) settingsHandle.getParent() : null;
        int width = parent != null ? parent.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int height = parent != null ? parent.getHeight() : getResources().getDisplayMetrics().heightPixels;
        int size = dp(HANDLE_SIZE_DP);
        int margin = dp(4);
        int maxLeft = Math.max(margin, width - size - margin);
        int maxTop = Math.max(margin, height - size - margin);
        return new int[] {
            Math.min(Math.max(left, margin), maxLeft),
            Math.min(Math.max(top, margin), maxTop),
        };
    }

    /**
     * Move the handle to whichever side edge is nearer, keeping its height.
     *
     * Leaves the page's middle column — the part being read — uncovered, and
     * makes the handle's position predictable instead of wherever a finger
     * happened to lift.
     */
    private int[] snapToEdge(int left, int top) {
        View parent = settingsHandle != null ? (View) settingsHandle.getParent() : null;
        int width = parent != null ? parent.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int size = dp(HANDLE_SIZE_DP);
        int margin = dp(8);
        int centre = left + size / 2;
        int snappedLeft = centre < width / 2 ? margin : Math.max(margin, width - size - margin);
        int[] clamped = clampToScreen(snappedLeft, top);
        return clamped;
    }

    /**
     * A gear, drawn.
     *
     * Eight teeth around a ring with a hollow centre. Drawn rather than loaded
     * from a resource so it inherits the handle's size and colour and needs no
     * density-specific asset, and drawn rather than set as `⚙` because that
     * codepoint resolves to an emoji font on many phones — different shape,
     * different colour, sometimes a missing-glyph box.
     */
    /**
     * A gear, drawn as a gear.
     *
     * The previous version alternated two radii around a circle, which produces
     * a star: eight sharp points meeting eight inner points with straight lines.
     * At 20dp that reads as a sun or a flower, not as the settings icon every
     * other app draws — and this control is already easy to miss.
     *
     * A real gear tooth is a trapezoid: it rises from the body at the root
     * radius, runs flat along the tip, and comes back down. So each of the eight
     * teeth contributes four points (root, tip, tip, root) with the tip spanning
     * a narrower angle than the root. The gap between teeth is the arc that
     * falls back to the root radius.
     */
    private static final class GearDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();

        GearDrawable(int size, int colour) {
            paint.setColor(colour);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            setBounds(0, 0, size, size);
            build(size);
        }

        private void build(int size) {
            float centre = size / 2f;
            // The tip radius, and the radius of the body the teeth sit on.
            float tip = size * 0.48f;
            float root = size * 0.34f;
            int teeth = 8;

            // Angular widths, as fractions of one tooth's pitch. The tip is
            // narrower than the root, which is what makes the sides slanted
            // rather than radial; the remainder is the gap between teeth.
            float pitch = (float) (2 * Math.PI / teeth);
            float tipHalf = pitch * 0.14f;
            float rootHalf = pitch * 0.26f;

            path.reset();
            boolean started = false;
            for (int i = 0; i < teeth; i += 1) {
                float centreAngle = i * pitch;
                // Four points per tooth, in order: root-leading, tip-leading,
                // tip-trailing, root-trailing.
                float[] angles = {
                    centreAngle - rootHalf,
                    centreAngle - tipHalf,
                    centreAngle + tipHalf,
                    centreAngle + rootHalf,
                };
                float[] radii = { root, tip, tip, root };
                for (int p = 0; p < 4; p += 1) {
                    float x = centre + radii[p] * (float) Math.cos(angles[p]);
                    float y = centre + radii[p] * (float) Math.sin(angles[p]);
                    if (!started) {
                        path.moveTo(x, y);
                        started = true;
                    } else {
                        // A line to each corner, then an arc across the gap to
                        // the next tooth's leading root — the arc is what keeps
                        // the body round between teeth instead of cutting a
                        // chord across it.
                        path.lineTo(x, y);
                    }
                }
                // Arc from this tooth's trailing root to the next tooth's
                // leading root, along the root radius.
                float next = centreAngle + pitch - rootHalf;
                path.arcTo(
                    new android.graphics.RectF(
                        centre - root, centre - root, centre + root, centre + root),
                    (float) Math.toDegrees(angles[3]),
                    (float) Math.toDegrees(next - angles[3]),
                    false);
            }
            path.close();

            // Hollow centre, so it reads as a gear rather than a blob.
            float hole = size * 0.13f;
            path.addCircle(centre, centre, hole, android.graphics.Path.Direction.CCW);
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            canvas.drawPath(path, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }

    /**
     * Restore where the user last parked the handle, if they moved it.
     *
     * A remembered position wins over the default, with two exceptions:
     *
     *   - a spot that lands on the bottom composer is ignored. The default moved
     *     up from 96dp to 220dp precisely because that area is occupied on every
     *     page that matters, so a position saved against the old default — or
     *     one dragged there by accident — would reintroduce the problem.
     *   - a spot outside the current screen is clamped back in. A saved value
     *     comes from whatever orientation it was saved in, so rotating to
     *     landscape and back, or a differently sized window, can leave the
     *     coordinates past the edge — where the handle is invisible and
     *     unreachable.
     */
    private void restoreHandlePosition(FrameLayout.LayoutParams params) {
        android.content.SharedPreferences prefs = getSharedPreferences("openmaic", MODE_PRIVATE);
        int left = prefs.getInt("handleLeft", -1);
        int top = prefs.getInt("handleTop", -1);
        if (left < 0 || top < 0) return;

        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int handleHeight = dp(HANDLE_SIZE_DP);
        if (top + handleHeight > screenHeight - dp(200)) {
            // Landed in the composer strip: forget it and keep the new default.
            prefs.edit().remove("handleLeft").remove("handleTop").apply();
            return;
        }

        int[] clamped = clampToScreen(left, top);
        params.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        params.leftMargin = clamped[0];
        params.topMargin = clamped[1];
        if (clamped[0] != left || clamped[1] != top) {
            // The view hierarchy has no width yet during layout, so the clamp
            // above used the display metrics; persist the corrected value so the
            // next launch starts from somewhere reachable.
            rememberHandlePosition(clamped[0], clamped[1]);
        }
    }

    private void rememberHandlePosition(int left, int top) {
        getSharedPreferences("openmaic", MODE_PRIVATE)
                .edit()
                .putInt("handleLeft", left)
                .putInt("handleTop", top)
                .apply();
    }

    /**
     * The app's own switches, drawn natively.
     *
     * Replaces a Java `AlertDialog` of `CheckBox`/`RadioButton` rows. The
     * behaviour is the same — same DeviceSettings keys, same "local network
     * takes effect next launch" caveat — because the complaint was never about
     * behaviour. It was that the one screen built from system-styled widgets
     * looked like a different app from the course library and the player around
     * it.
     *
     * A full-screen ComposeView over the root rather than a dialog: the same
     * shape as the shell and the player, so back closes it and nothing floats a
     * differently-cornered panel over the page.
     */
    private void showSettingsDialog() {
        if (settingsView != null) return;
        if (thinkingHost == null) {
            // buildLayout always runs first, so this is unreachable in practice;
            // it is here so a future caller cannot open the screen with a null
            // host and get a MissingParameterException from the composable.
            thinkingHost = new ModelThinkingHost(body -> {
                putModelThinking(body);
                return kotlin.Unit.INSTANCE;
            });
        }
        SettingsState initial = SettingsScreenKt.readSettingsState(
                this, UpdateChecker.installedVersion(this));
        // Reading the model settings is a request the page has to make: the
        // owner cookie is HttpOnly, so a fetch from this process would come
        // back owning nothing (see requestCourses for the same arrangement).
        // Kicked off here rather than by the composable so the answer can land
        // before the screen is even drawn on a warm start.
        thinkingHost.load();
        requestModelThinking();
        View view = SettingsScreenKt.buildSettingsView(
                this,
                initial,
                thinkingHost,
                // Explicit lambdas, not method references: Kotlin's `() -> Unit`
                // is `Function0<Unit>` on the Java side, and a `void` method
                // reference cannot satisfy it ("void cannot be converted to
                // Unit"). A body with an implicit `Unit.INSTANCE` can.
                () -> {
                    hideSettingsView();
                    return kotlin.Unit.INSTANCE;
                },
                (updated) -> {
                    saveSettings(updated);
                    return kotlin.Unit.INSTANCE;
                },
                (channel) -> {
                    checkForUpdates(channel, true);
                    return kotlin.Unit.INSTANCE;
                });
        view.setBackgroundColor(Color.WHITE);
        settingsView = view;
        root.addView(
                view,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (settingsHandle != null) settingsHandle.setVisibility(View.GONE);
    }

    /** Close the settings screen and restore the handle that opens it. */
    private void hideSettingsView() {
        if (settingsView == null) return;
        View view = settingsView;
        settingsView = null;
        if (view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
        if (settingsHandle != null) settingsHandle.setVisibility(View.VISIBLE);
    }

    /** Whether the native settings screen is up (the back key's first layer). */
    private boolean isSettingsOpen() {
        return settingsView != null;
    }

    /**
     * Persist the switches the screen reported.
     *
     * Written only when something actually changed: an unchanged save would still
     * rewrite the file and toast, and a user who opened the screen to look should
     * not be told "已保存" for having done so.
     */
    private void saveSettings(SettingsState updated) {
        boolean localChanged =
                updated.getAllowLocalNetworks() != DeviceSettings.readAllowLocalNetworks(this);
        boolean autoChanged =
                updated.getAutoCheckUpdates() != DeviceSettings.readAutoCheckUpdates(this);
        boolean channelChanged =
                !updated.getChannel().equals(DeviceSettings.readUpdateChannel(this));
        hideSettingsView();
        if (!localChanged && !autoChanged && !channelChanged) return;
        try {
            JSONObject changes = new JSONObject();
            changes.put(DeviceSettings.KEY_ALLOW_LOCAL_NETWORKS, updated.getAllowLocalNetworks());
            changes.put(DeviceSettings.KEY_AUTO_CHECK_UPDATES, updated.getAutoCheckUpdates());
            changes.put(DeviceSettings.KEY_UPDATE_CHANNEL, updated.getChannel());
            DeviceSettings.write(this, changes);
            toast(localChanged ? "设置已保存，局域网开关下次启动生效" : "设置已保存");
        } catch (Exception error) {
            Log.e(TAG, "save settings failed", error);
            toast("保存失败：" + error.getMessage());
        }
    }

    /**
     * Ask GitHub for the newest build this channel accepts.
     *
     * @param manual true when the user pressed the button, which is when an
     *               error or a "nothing newer" has to be reported; a launch-time
     *               check stays silent unless it finds something.
     */
    private void checkForUpdates(String channel, boolean manual) {
        if (manual) toast("正在检查更新…");
        new Thread(
                        () -> {
                            UpdateChecker.Result result = UpdateChecker.check(this, channel);
                            runOnUiThread(
                                    () -> {
                                        if (result.error != null) {
                                            if (manual) {
                                                new android.app.AlertDialog.Builder(this)
                                                        .setTitle("检查更新失败")
                                                        .setMessage(result.error)
                                                        .setPositiveButton("知道了", null)
                                                        .show();
                                            }
                                            return;
                                        }
                                        if (!result.available) {
                                            if (manual) {
                                                new android.app.AlertDialog.Builder(this)
                                                        .setTitle("已是最新")
                                                        .setMessage(
                                                                "当前版本 "
                                                                        + UpdateChecker.installedVersion(this)
                                                                        + " 没有更新。\n\n"
                                                                        + (DeviceSettings.CHANNEL_RELEASE.equals(channel)
                                                                                ? "你选的是「正式版」通道；预发布构建不会在这里提示。"
                                                                                : "预览通道也还没有更新的构建。"))
                                                        .setPositiveButton("知道了", null)
                                                        .show();
                                            }
                                            return;
                                        }
                                        showUpdateAvailable(result);
                                    });
                        },
                        "openmaic-update")
                .start();
    }

    private void showUpdateAvailable(UpdateChecker.Result result) {
        String notes = plainText(result.notes);
        if (notes.length() > 1200) notes = notes.substring(0, 1200) + "…";
        new android.app.AlertDialog.Builder(this)
                .setTitle("有新版本 " + result.version)
                .setMessage(notes.isEmpty() ? "打开下载页获取新版本。" : notes)
                .setNegativeButton("以后", null)
                .setPositiveButton(
                        "去下载",
                        (dialog, which) -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(result.apkUrl)));
                            } catch (Exception noBrowser) {
                                Log.w(TAG, "cannot open download url", noBrowser);
                                toast("没有可用的浏览器");
                            }
                        })
                .show();
    }

    /**
     * Strip the Markdown the release notes are written in.
     *
     * An AlertDialog renders plain text, so headings arrived as literal `###`
     * and bold text as `**`, which reads like a transmission error rather than
     * a changelog. Only the constructs that actually appear in these notes are
     * handled; this is not a general Markdown renderer and should not pretend to
     * be one.
     */
    private static String plainText(String markdown) {
        if (markdown == null) return "";
        String text = markdown;
        // Links: keep the label, drop the URL, unless the label is the URL.
        text = text.replaceAll("\\[([^\\]]+)\\]\\((https?://[^)]+)\\)", "$1");
        // Headings and emphasis markers.
        text = text.replaceAll("(?m)^#{1,6}\\s*", "");
        text = text.replaceAll("\\*\\*([^*]+)\\*\\*", "$1");
        text = text.replaceAll("(?m)^\\s*[-*]\\s+", "· ");
        // Table separator rows carry no meaning once the pipes are gone.
        text = text.replaceAll("(?m)^\\s*\\|?[\\s:|-]+\\|\\s*$", "");
        text = text.replace('|', ' ');
        return text.trim();
    }

    /**
     * Ask where to put a file the page produced.
     *
     * `ACTION_CREATE_DOCUMENT` rather than a fixed directory: the user picks the
     * location (Downloads, Drive, an SD card) and Android grants this app write
     * access to exactly that file, so nothing needs a storage permission.
     *
     * Called on the UI thread from the bridge.
     */
    void startSavePicker() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(FileBridge.mimeType())
                .putExtra(Intent.EXTRA_TITLE, FileBridge.suggestedName());
        try {
            startActivityForResult(intent, REQUEST_SAVE_FILE);
        } catch (Exception error) {
            Log.w(TAG, "no document provider to save into", error);
            toast("没有可用的文件保存位置");
            FileBridge.clearPending();
        }
    }

    private void startBackup() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, DataBackup.suggestedFileName());
        try {
            startActivityForResult(intent, REQUEST_BACKUP);
        } catch (Exception error) {
            Log.w(TAG, "no document provider for backup", error);
            toast("没有可用的文件选择器");
        }
    }

    private void startRestore() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("恢复数据")
                .setMessage("这会用备份文件替换当前的课程与设置。\n当前数据会在替换前保留一份，成功后才删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择文件", (dialog, which) -> {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/zip");
                    try {
                        startActivityForResult(intent, REQUEST_RESTORE);
                    } catch (Exception error) {
                        Log.w(TAG, "no document provider for restore", error);
                        toast("没有可用的文件选择器");
                    }
                })
                .show();
    }

    /** Run a backup operation off the UI thread and report the outcome. */
    private void runDataTask(String working, java.util.concurrent.Callable<String> task) {
        toast(working);
        new Thread(() -> {
            try {
                String summary = task.call();
                runOnUiThread(() -> toast("完成：" + summary));
            } catch (Exception error) {
                Log.e(TAG, "data task failed", error);
                runOnUiThread(() -> toast("失败：" + error.getMessage()));
            }
        }, "openmaic-data").start();
    }

    private void toast(String message) {
        runOnUiThread(() -> android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show());
    }

    @Override
    public void onBackPressed() {
        // The settings screen is a full-screen overlay, so it is the outermost
        // layer: back closes it and returns to whatever was underneath, rather
        // than dismissing the app or reaching a page the user cannot see.
        if (isSettingsOpen()) {
            hideSettingsView();
            return;
        }
        // The player owns the first layer: back leaves the scene and returns to
        // the course page. Letting it fall through to the WebView's history
        // would land on the same classroom without `?embed=1` — the full web
        // page, with the shell's bars gone and no way back to the course list.
        if (playerVisible) {
            exitPlayer();
            return;
        }
        // The report is drawn over the course page and `isInCourse()` stays true
        // underneath it, so it has to be checked before the course: otherwise
        // back on a report closes the entire course and lands on the library,
        // when the user asked to leave one page.
        if (shell != null && shell.isShowingReport()
                && shell.getView().getVisibility() == View.VISIBLE) {
            shell.closeReport();
            return;
        }
        // A natively drawn slide owns the layer below that: back leaves the
        // player and returns to the course page, exactly as it does in the web
        // player, so the two surfaces behave the same under the same gesture.
        if (shell != null && shell.isPlayingScene()
                && shell.getView().getVisibility() == View.VISIBLE) {
            shell.closePlayer();
            return;
        }
        // Inside the shell, back unwinds the shell's own stack first: a course
        // page returns to the library. Without this, back on a course page
        // would leave the app.
        if (shell != null && shell.isInCourse()
                && shell.getView().getVisibility() == View.VISIBLE) {
            shell.closeCourse();
            return;
        }
        // In the web surface, back first unwinds the page's own history. Once
        // there is nowhere left to go it lands on the native shell rather than
        // leaving the app — before this, a user who entered the web had no way
        // back to the shell at all.
        if (webView != null && webView.getVisibility() == View.VISIBLE) {
            if (webView.canGoBack()) {
                webView.goBack();
                return;
            }
            showShell();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER_REQUEST && fileChooserCallback != null) {
            fileChooserCallback.onReceiveValue(
                    WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileChooserCallback = null;
            return;
        }
        if (requestCode == REQUEST_BACKUP) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri target = data.getData();
                runDataTask("正在导出…", () -> DataBackup.exportTo(this, target));
            }
            return;
        }
        if (requestCode == REQUEST_RESTORE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri source = data.getData();
                runDataTask("正在恢复…", () -> {
                    String summary = DataBackup.importFrom(this, source);
                    // The running server holds the old database open; the new
                    // files only take effect on a fresh launch.
                    return summary + "\n请重启 MAICM 使恢复的数据生效。";
                });
            }
            return;
        }
        if (requestCode == REQUEST_SAVE_FILE) {
            Uri target = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            if (target == null) {
                // The user backed out of the picker. Nothing to write, and no
                // error worth a toast: cancelling is not a failure.
                FileBridge.clearPending();
                return;
            }
            runDataTask("正在保存…", () -> {
                FileBridge.put(this, target);
                return "文件已保存";
            });
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The runtime lives in this process, so a process kill takes the server
        // with it and the WebView is left holding a page whose backend is gone.
        // Rather than let the user click into dead buttons, re-check the port
        // and say so. A restart is not attempted: node::Start can only run once
        // per process, so reviving it would need a fresh process.
        if (serverWasReady && webView != null) {
            new Thread(() -> {
                if (portAcceptsConnections()) return;
                runOnUiThread(this::showServerGone);
            }, "openmaic-health").start();
        }
    }

    private void showServerGone() {
        if (splash == null) return;
        splash.setVisibility(View.VISIBLE);
        if (splashProgress != null) splashProgress.setVisibility(View.GONE);
        if (splashStatus != null) {
            splashStatus.setText("本地服务已停止（应用被系统回收）。\n请重新启动 MAICM。");
        }
    }

    @Override
    protected void onDestroy() {
        // The native side holds a global reference to this activity; dropping it
        // here is what lets a destroyed activity be collected, and stops
        // callbacks into an object whose views are gone.
        NodeRuntime.setStatusListener(null);
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        // Only stop the service when the activity is finishing: a rotation or a
        // configuration change also destroys it, and tearing the service down
        // then would leave the runtime unprotected for the recreated activity.
        if (isFinishing()) {
            ServerKeepAliveService.stop(this);
        }
        super.onDestroy();
    }
}
