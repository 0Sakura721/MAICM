package com.cognara.app;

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


import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * COGNARA on Android: a WebView pointed at the classroom server running in
 * this same process, and nothing else.
 *
 * There is no native home, course library or player chrome any more — the
 * web app is the app. The only native surfaces left are the splash shown
 * while the local server boots and the data menu (backup / restore / app
 * switches) reached from the ongoing notification or by long-pressing the
 * splash title.
 *
 * There is no local HTML here. The WebView loads `http://127.0.0.1:PORT`, the
 * Next.js server {@link NodePayload} starts, exactly as a browser on a desktop
 * would load it.
 */
public class MainActivity extends android.app.Activity {

    private static final String TAG = "COGNARA";

    /** Sent by the ongoing notification's "数据备份" action. */
    static final String ACTION_DATA_MENU = "com.cognara.app.DATA_MENU";

    /** Where the in-process server listens. Loopback only: nothing is exposed. */
    static final int SERVER_PORT = 7010;

    private static final String START_URL = "http://127.0.0.1:" + SERVER_PORT + "/";

    /** How long the first boot may take before the app stops waiting. */
    private static final long BOOT_TIMEOUT_MS = 180_000;

    private WebView webView;
    private View splash;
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
        // Held on the activity, not just as a local: dialogs are shown long
        // after layout is built.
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

        LinearLayout splashGroup = new LinearLayout(this);
        splashGroup.setOrientation(LinearLayout.VERTICAL);
        splashGroup.setGravity(android.view.Gravity.CENTER);
        splashGroup.setBackgroundColor(Color.WHITE);
        splashGroup.setPadding(dp(32), dp(32), dp(32), dp(32));

        TextView title = new TextView(this);
        title.setText("COGNARA");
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
                // The splash owns the screen only until the first page paints;
                // after that the WebView is the whole app.
                if (splash != null && splash.getVisibility() == View.VISIBLE) {
                    splash.setVisibility(View.GONE);
                }
                injectFileSaveBridge(view);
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
     * Replays what {@link #waitForServerThenLoad} does on success — load the
     * page (the splash hides on first paint) — because from the page's point
     * of view nothing changed. The runtime, its PGlite database and any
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
            if (webView != null) {
                webView.loadUrl(START_URL);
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
                        + "\n\n请查看 logcat（COGNARANode / COGNARA）中的详细日志。");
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
     * The app's own switches, as a plain dialog.
     *
     * Everything else (providers, model settings) is configured in the web
     * UI; these three belong to the shell around it: the LAN model-service
     * switch, launch-time update checks, and the update channel. Tapping a
     * row flips it and reopens the dialog so the new state is visible.
     */
    private void showSettingsDialog() {
        boolean allowLocal = DeviceSettings.readAllowLocalNetworks(this);
        boolean autoCheck = DeviceSettings.readAutoCheckUpdates(this);
        boolean preview = DeviceSettings.CHANNEL_PREVIEW.equals(
                DeviceSettings.readUpdateChannel(this));
        String[] items = {
                "允许访问局域网模型服务：" + (allowLocal ? "开" : "关"),
                "启动时检查更新：" + (autoCheck ? "开" : "关"),
                "更新通道：" + (preview ? "预览版" : "正式版"),
                "立即检查更新（当前 " + UpdateChecker.installedVersion(this) + "）",
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle("应用设置")
                .setItems(items, (dialog, which) -> {
                    try {
                        JSONObject changes = new JSONObject();
                        if (which == 0) {
                            changes.put(DeviceSettings.KEY_ALLOW_LOCAL_NETWORKS, !allowLocal);
                            DeviceSettings.write(this, changes);
                            toast("设置已保存，局域网开关下次启动生效");
                            showSettingsDialog();
                        } else if (which == 1) {
                            changes.put(DeviceSettings.KEY_AUTO_CHECK_UPDATES, !autoCheck);
                            DeviceSettings.write(this, changes);
                            showSettingsDialog();
                        } else if (which == 2) {
                            changes.put(DeviceSettings.KEY_UPDATE_CHANNEL,
                                    preview ? DeviceSettings.CHANNEL_RELEASE
                                            : DeviceSettings.CHANNEL_PREVIEW);
                            DeviceSettings.write(this, changes);
                            showSettingsDialog();
                        } else {
                            checkForUpdates(DeviceSettings.readUpdateChannel(this), true);
                        }
                    } catch (Exception error) {
                        Log.e(TAG, "save settings failed", error);
                        toast("保存失败：" + error.getMessage());
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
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
        // The WebView is the whole app: back unwinds the page's own history,
        // and only leaves when there is nowhere left to go.
        if (webView != null && splash != null
                && splash.getVisibility() != View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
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
                    return summary + "\n请重启 COGNARA 使恢复的数据生效。";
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
            splashStatus.setText("本地服务已停止（应用被系统回收）。\n请重新启动 COGNARA。");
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
