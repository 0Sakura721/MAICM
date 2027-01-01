package com.cognara.app;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Starts the embedded Node.js runtime on a background thread, and receives the
 * progress it reports.
 *
 * {@link #startNode} returns as soon as the thread is created; {@code node::Start}
 * never returns, because it runs the server's event loop. The Java side
 * therefore never joins it — the process lives as long as Android keeps the app
 * alive, and the runtime dies with the process.
 *
 * Progress arrives through {@link #setStatusListener}: the Node side prints
 * lines prefixed with {@code OPENMAIC_STATUS}, the JNI log pipe recognises them
 * and calls back into the listener's {@code onNodeStatus(String)}. That is how
 * the splash screen shows what the server is doing during a first launch that
 * takes tens of seconds.
 */
final class NodeRuntime {

    private static final String TAG = "COGNARANode";

    static {
        // libnode.so must be loaded before the JNI library that links against
        // it, so that the dynamic linker finds node::Start already resolved.
        System.loadLibrary("node");
        System.loadLibrary("openmaic-node");
    }

    /** Process-level guard: node::Start may run once per process, ever. */
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private NodeRuntime() {}

    static boolean hasStarted() {
        return STARTED.get();
    }

    /**
     * Register (or clear, with {@code null}) the receiver for status lines.
     *
     * The object must be an instance of {@code MainActivity}, because the native
     * side resolves {@code MainActivity.onNodeStatus(String)} once at load time
     * and calls it on whatever thread the runtime is on.
     */
    static native void setStatusListener(Object listener);

    /**
     * @param args       argv for the runtime; argv[0] ("node") is prepended in C.
     * @param workingDir the unpacked Node project directory.
     * @return 0 when the thread started, -1 when it did not.
     */
    /**
     * Start the runtime, refusing a second start in the same process.
     *
     * @return 0 when started (or already running), -1 when it did not start.
     */
    static int startNode(String[] args, String workingDir) {
        if (!STARTED.compareAndSet(false, true)) {
            return 0; // Already running: attaching is the caller's job.
        }
        int result = nativeStartNode(args, workingDir);
        if (result != 0) STARTED.set(false);
        return result;
    }

    private static native int nativeStartNode(String[] args, String workingDir);
}
