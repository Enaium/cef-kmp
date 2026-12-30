package cn.enaium.cef

/**
 * CEF distribution directory discovery.
 *
 * - JVM: system property `cef.dist.dir`, then environment variable `CEF_DIST`.
 * - Native: environment variable `CEF_DIST`.
 */
expect fun cefDefaultDistDir(): String?

/**
 * Platform CEF runtime. The native libcef library is loaded dynamically from a
 * CEF minimal distribution (see [load]) so applications can ship the runtime
 * next to their own binaries and select it at runtime.
 *
 * Lifecycle:
 * 1. [load] once with the distribution directory (idempotent).
 * 2. Call [executeProcess] as the very first CEF call in `main`; if it returns
 *    a value >= 0 the current process is a CEF subprocess and must exit with
 *    that code. (Our bundled `cef_helper` handles this for spawned processes;
 *    calling it in the main process is still recommended to match CEF's process
 *    model, and is required if `browserSubprocessPath` points at the main executable.)
 * 3. [initialize] on the main application thread (CEF's UI thread), or use
 *    [startDedicatedMessageLoop] for GUI-toolkit integration.
 * 4. Pump work with [doMessageLoopWork] (external message pump) or let the
 *    platform multi-threaded loop run (Windows/Linux default). Apps that run a
 *    main run loop can call [startMessagePump] so a timer drives
 *    [doMessageLoopWork].
 * 5. [shutdown] after all browsers are closed (on the main thread on Native).
 */
expect object CefRuntime {
    /** Whether [load] has successfully loaded libcef. */
    val isLoaded: Boolean

    /** Whether [initialize] has succeeded and [shutdown] has not been called yet. */
    val isInitialized: Boolean

    /** Distribution directory passed to [load], if loaded. */
    val loadedDistDir: String?

    /**
     * Loads libcef from a CEF minimal distribution directory. Safe to call
     * multiple times with the same directory; loading a different directory
     * after a successful load is ignored.
     */
    fun load(distDir: String)

    /** Configures the C API version and returns the platform API hash reported by libcef. */
    fun apiHash(): String

    /**
     * Must be called from the process entry point. Returns -1 in the browser
     * process; otherwise the subprocess has finished and the caller should exit
     * with the returned code.
     */
    fun executeProcess(args: Array<String>): Int

    /**
     * Initializes the CEF browser process on the main application thread (the
     * thread that owns the CEF UI loop). On macOS JVM, calls from other threads
     * are marshalled to the main CFRunLoop; Native requires the caller to be on
     * the main thread. Use [startDedicatedMessageLoop] for GUI toolkits that own
     * the main loop.
     * Returns `false` on failure or early exit (process singleton relaunch);
     * see [getExitCode]. Status text may be provided through [logFile].
     */
    fun initialize(
        settings: CefSettings = CefSettings(),
        app: CefApp = DefaultCefApp,
    ): Boolean

    /**
     * Initializes CEF with a message-loop integration suitable for GUI toolkits
     * such as Compose Desktop and Compencil/SDL. CEF requires its UI thread
     * (initialize, message-loop work and shutdown) to be the main application
     * thread:
     * - macOS: initializes on the main application thread and drives
     *   [doMessageLoopWork] from a main-run-loop `CFRunLoopTimer`. On the JVM the
     *   call is marshalled to the macOS main CFRunLoop (preparing AWT's AppKit
     *   main thread when available and non-headless); on Native it must be
     *   called from the main thread.
     * - Windows/Linux: initializes on the calling main thread with
     *   `multi_threaded_message_loop` enabled so CEF pumps on its own thread.
     *
     * [CefSettings.multiThreadedMessageLoop] and
     * [CefSettings.externalMessagePump] are overridden for the selected platform.
     * Despite the historical method name, no dedicated CEF UI thread is created
     * on macOS. Returns `false` when initialization fails (see [getExitCode]).
     */
    fun startDedicatedMessageLoop(
        settings: CefSettings = CefSettings(),
        app: CefApp = DefaultCefApp,
    ): Boolean

    /** Exit code from the last [initialize] call (0 when it succeeded). */
    fun getExitCode(): Int

    /** Shuts down CEF. No other CEF functions may be called afterwards. */
    fun shutdown()

    /**
     * Runs one iteration of CEF message loop work. Must run on the main
     * application thread; on macOS JVM calls from other threads are marshalled
     * to the main CFRunLoop. No-op when the external message pump is inactive.
     */
    fun doMessageLoopWork()

    /**
     * Starts a main-run-loop timer that periodically calls [doMessageLoopWork]
     * (macOS only). No-op on Windows/Linux where the multi-threaded message loop
     * is used. Call on the main thread after [initialize].
     */
    fun startMessagePump()

    /** Stops the timer installed by [startMessagePump]. */
    fun stopMessagePump()
}

/** Default application with no custom command-line switches. */
val DefaultCefApp: CefApp = object : CefApp {}

/** Convenience: loads the distribution reported by [cefDefaultDistDir] if not already loaded. */
fun ensureCefLoaded() {
    if (CefRuntime.isLoaded) return
    val dir = cefDefaultDistDir()
        ?: error(
            "CEF distribution not found. Set the CEF_DIST environment variable " +
                "(or -Dcef.dist.dir on the JVM), or call CefRuntime.load(distDir) first.",
        )
    CefRuntime.load(dir)
}
