package cn.enaium.cef

/**
 * Browser-process command line. Valid only for the duration of
 * [CefApp.onBeforeCommandLineProcessing] or [CefApp.onBeforeChildProcessLaunch].
 */
interface CefCommandLine {
    fun hasSwitch(name: String): Boolean
    fun getSwitchValue(name: String): String

    fun appendSwitch(name: String)

    fun appendSwitchWithValue(name: String, value: String)

    fun appendArgument(argument: String)
}

/**
 * Process-wide CEF application callbacks.
 *
 * The same instance is used across the browser process. With external message
 * pumping, [onScheduleMessagePumpWork] asks the host to run
 * `cef_do_message_loop_work` after the requested delay. The dedicated message
 * loop already pumps continuously, so the call is informational there; manual
 * pumpers should schedule [CefRuntime.doMessageLoopWork] on their pump thread.
 */
interface CefApp {
    /**
     * Called before CEF/Chromium processes the command line. [processType] is
     * `null` for the browser process and values such as "renderer", "gpu-process"
     * or "utility" for subprocesses.
     */
    fun onBeforeCommandLineProcessing(processType: String?, commandLine: CefCommandLine) {}

    /** Called on the browser process UI thread after the CEF context is initialized. */
    fun onContextInitialized() {}

    /** Called before CEF launches a child process; may append switches to [commandLine]. */
    fun onBeforeChildProcessLaunch(commandLine: CefCommandLine) {}

    /**
     * Requests that [CefRuntime.doMessageLoopWork] run on the main thread after
     * [delayMs] milliseconds (<= 0 means as soon as possible). Only delivered
     * when external message pumping is enabled (the default on macOS).
     */
    fun onScheduleMessagePumpWork(delayMs: Long) {}
}

/**
 * Receiver of an off-screen BGRA paint buffer. The buffer is backed by CEF
 * memory and is only valid during [CefClient.onPaint]; copy from it before
 * returning.
 */
interface CefPaintBuffer {
    val width: Int
    val height: Int
    val sizeBytes: Long

    /**
     * Copies the whole buffer into [destination] as packed ARGB integers
     * (`0xAARRGGBB`, one entry per pixel, row-major). CEF's little-endian BGRA
     * bytes map directly onto that layout on all supported desktop targets.
     */
    fun copyPixelsToArgb(destination: IntArray)

    /**
     * Copies [pixelCount] pixels starting at [pixelOffset] into [destination] at
     * [destinationOffset]. [destination] must hold at least
     * `destinationOffset + pixelCount` entries.
     */
    fun copyPixelsToArgb(
        destination: IntArray,
        pixelOffset: Int,
        pixelCount: Int,
        destinationOffset: Int = 0,
    )
}

/**
 * Per-browser callbacks and configuration.
 *
 * Callbacks are invoked on CEF browser-process threads. On Windows/Linux the
 * default multi-threaded message loop delivers them on CEF's UI/render threads;
 * on macOS they run on the main thread while external message pumping is driven.
 * UI toolkits must marshal state updates to their own UI thread.
 */
interface CefClient {
    /**
     * View rectangle in DIP coordinates. Returning `null` uses the size most
     * recently supplied to [CefBrowserHost.resize] (initialized from
     * [CefWindowInfo.bounds]).
     */
    fun getViewRect(browser: CefBrowser): CefRect? = null

    /**
     * Screen information for the view. Returning `null` uses a 32-bit, 1x scale
     * screen matching [getViewRect].
     */
    fun getScreenInfo(browser: CefBrowser): CefScreenInfo? = null

    /** Called for every off-screen frame. [type] is [CefPaintElementType.View] for page content. */
    fun onPaint(
        browser: CefBrowser,
        type: CefPaintElementType,
        dirtyRects: List<CefRect>,
        buffer: CefPaintBuffer,
    ) {}

    /** Called on the browser process UI thread after the browser is created. */
    fun onAfterCreated(browser: CefBrowser) {}

    /** Called immediately before a browser is destroyed. Release all references to [browser]. */
    fun onBeforeClose(browser: CefBrowser) {}

    /**
     * Called when the browser requests to close. Return `false` (default) to
     * let CEF destroy the browser; return `true` to defer/cancel closing (the
     * client must then close it via [CefBrowserHost.close]).
     */
    fun doClose(browser: CefBrowser): Boolean = false

    /**
     * Called before a popup browser would be created. Popup creation is always
     * canceled: this binding tracks a single browser per [CefClient] and
     * off-screen views cannot host native popup windows. Override to handle
     * [targetUrl] yourself (for example by navigating the current browser or
     * creating a separate browser with its own client).
     */
    fun onBeforePopup(
        browser: CefBrowser,
        frame: CefFrame?,
        targetUrl: String,
        targetFrameName: String,
        userGesture: Boolean,
    ) {}

    fun onTitleChange(browser: CefBrowser, title: String) {}

    fun onAddressChange(browser: CefBrowser, frame: CefFrame?, url: String) {}

    fun onConsoleMessage(
        browser: CefBrowser,
        level: Int,
        message: String,
        source: String,
        line: Int,
    ) {}

    fun onLoadingStateChange(
        browser: CefBrowser,
        isLoading: Boolean,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) {}

    fun onLoadStart(browser: CefBrowser, frame: CefFrame?, url: String) {}

    fun onLoadEnd(browser: CefBrowser, frame: CefFrame?, httpStatusCode: Int) {}

    fun onLoadError(
        browser: CefBrowser,
        frame: CefFrame?,
        errorCode: Int,
        errorText: String,
        failedUrl: String,
    ) {}

    fun onFullscreenModeChange(browser: CefBrowser, fullscreen: Boolean) {}
}
