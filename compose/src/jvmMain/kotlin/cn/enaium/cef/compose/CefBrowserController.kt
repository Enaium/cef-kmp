package cn.enaium.cef.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.ImageBitmap
import cn.enaium.cef.CefBrowser
import cn.enaium.cef.CefBrowserSettings
import cn.enaium.cef.CefBrowsers
import cn.enaium.cef.CefClient
import cn.enaium.cef.CefFrame
import cn.enaium.cef.CefPaintBuffer
import cn.enaium.cef.CefPaintElementType
import cn.enaium.cef.CefRect
import cn.enaium.cef.CefRuntime
import cn.enaium.cef.CefScreenInfo
import cn.enaium.cef.CefWindowInfo
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

/**
 * State holder for [CefBrowser].
 *
 * It owns the CEF browser instance and exposes observable Compose state for the
 * current page. Calls into the browser are safe before [CefBrowser] is composed:
 * navigation requests are queued until the browser has been created.
 */
class CefBrowserController {
    /** Current page title reported by CEF. */
    var title: String by mutableStateOf("")
        private set

    /** Current main-frame address reported by CEF. */
    var url: String by mutableStateOf("")
        private set

    var isLoading: Boolean by mutableStateOf(false)
        private set

    var canGoBack: Boolean by mutableStateOf(false)
        private set

    var canGoForward: Boolean by mutableStateOf(false)
        private set

    /** Whether the CEF browser has been created and is usable. */
    var isReady: Boolean by mutableStateOf(false)
        private set

    /** Optional hook for page console messages. */
    var onConsoleMessage: ((level: Int, message: String, source: String, line: Int) -> Unit)? = null

    /** Optional hook invoked after the browser has been created (on a CEF thread). */
    var onBrowserCreated: ((CefBrowser) -> Unit)? = null

    internal var frame: ImageBitmap? by mutableStateOf(null)

    /** Latest view frame painted by CEF, or `null` before the first paint / after closing. */
    val latestFrame: ImageBitmap?
        get() = frame

    /** Number of view frames painted so far; useful for diagnostics and smoke tests. */
    var frameCount: Int by mutableStateOf(0)
        private set

    @Volatile
    private var currentBrowser: CefBrowser? = null

    @Volatile
    private var requestedWidth: Int = 0

    @Volatile
    private var requestedHeight: Int = 0

    @Volatile
    private var deviceScaleFactor: Float = 1f

    @Volatile
    private var pendingUrl: String? = null

    @Volatile
    private var targetUrl: String? = null

    @Volatile
    private var createRequested: Boolean = false

    @Volatile
    private var closeAfterBlank: Boolean = false

    @Volatile
    private var closing: Boolean = false

    /** The running CEF browser, or `null` before creation / after closing. */
    val browser: CefBrowser?
        get() = currentBrowser

    private fun scheduleClose(browser: CefBrowser) {
        CloseScheduler.schedule({
            runCatching { browser.getHost().close() }
        }, 100, TimeUnit.MILLISECONDS)
    }

    internal val client: CefClient = object : CefClient {
        override fun getViewRect(browser: CefBrowser): CefRect =
            CefRect(0, 0, requestedWidth.coerceAtLeast(1), requestedHeight.coerceAtLeast(1))

        override fun getScreenInfo(browser: CefBrowser): CefScreenInfo {
            val width = requestedWidth.coerceAtLeast(1)
            val height = requestedHeight.coerceAtLeast(1)
            val rect = CefRect(0, 0, width, height)
            return CefScreenInfo(
                deviceScaleFactor = deviceScaleFactor,
                depth = 32,
                depthPerComponent = 8,
                isMonochrome = false,
                rect = rect,
                availableRect = rect,
            )
        }

        override fun onPaint(
            browser: CefBrowser,
            type: CefPaintElementType,
            dirtyRects: List<CefRect>,
            buffer: CefPaintBuffer,
        ) {
            if (type != CefPaintElementType.View || closing) return
            val pixels = IntArray(buffer.width * buffer.height)
            buffer.copyPixelsToArgb(pixels)
            val bitmap = argbImageBitmap(buffer.width, buffer.height, pixels)
            Snapshot.withMutableSnapshot {
                frame = bitmap
                frameCount++
            }
        }

        override fun onAfterCreated(browser: CefBrowser) {
            currentBrowser = browser
            val width = requestedWidth
            val height = requestedHeight
            if (width > 0 && height > 0) browser.getHost().resize(width, height)
            val queued = pendingUrl
            pendingUrl = null
            if (queued != null) {
                val frame = browser.getMainFrame()
                if (frame != null) {
                    try {
                        frame.loadUrl(queued)
                    } finally {
                        frame.close()
                    }
                }
                targetUrl = queued
            }
            Snapshot.withMutableSnapshot { isReady = true }
            onBrowserCreated?.invoke(browser)
        }

        override fun onLoadEnd(browser: CefBrowser, frame: CefFrame?, httpStatusCode: Int) {
            if (!closeAfterBlank) return
            if (frame != null && !frame.isMain) return
            closeAfterBlank = false
            scheduleClose(browser)
        }

        override fun onBeforeClose(browser: CefBrowser) {
            closeAfterBlank = false
            closing = false
            if (currentBrowser === browser) currentBrowser = null
            Snapshot.withMutableSnapshot {
                isReady = false
                frame = null
                isLoading = false
                canGoBack = false
                canGoForward = false
            }
        }

        override fun onTitleChange(browser: CefBrowser, title: String) {
            Snapshot.withMutableSnapshot { this@CefBrowserController.title = title }
        }

        override fun onAddressChange(browser: CefBrowser, frame: CefFrame?, url: String) {
            if (frame == null || frame.isMain) {
                Snapshot.withMutableSnapshot { this@CefBrowserController.url = url }
            }
        }

        override fun onLoadingStateChange(
            browser: CefBrowser,
            isLoading: Boolean,
            canGoBack: Boolean,
            canGoForward: Boolean,
        ) {
            Snapshot.withMutableSnapshot {
                this@CefBrowserController.isLoading = isLoading
                this@CefBrowserController.canGoBack = canGoBack
                this@CefBrowserController.canGoForward = canGoForward
            }
        }

        override fun onConsoleMessage(
            browser: CefBrowser,
            level: Int,
            message: String,
            source: String,
            line: Int,
        ) {
            onConsoleMessage?.invoke(level, message, source, line)
        }
    }

    /** Creates the CEF browser once the hosting composable knows its size. */
    internal fun ensureCreated(initialUrl: String): Boolean {
        if (createRequested || currentBrowser != null) return true
        closing = false
        if (requestedWidth <= 0 || requestedHeight <= 0) return false
        if (!CefRuntime.isInitialized) return false
        createRequested = true
        targetUrl = initialUrl
        val created = CefBrowsers.createBrowser(
            CefWindowInfo(
                bounds = CefRect(0, 0, requestedWidth, requestedHeight),
                windowlessRenderingEnabled = true,
            ),
            client,
            initialUrl,
            CefBrowserSettings(windowlessFrameRate = 60),
        )
        if (!created) createRequested = false
        return created
    }

    /**
     * Updates the host size. [pixelWidth]/[pixelHeight] are layout pixels at
     * [density]; CEF works in DIPs and scales its paint buffer by
     * [CefScreenInfo.deviceScaleFactor].
     */
    internal fun onViewSizeChanged(pixelWidth: Int, pixelHeight: Int, density: Float) {
        if (pixelWidth <= 0 || pixelHeight <= 0) return
        val scale = if (density > 0f && density.isFinite()) density else 1f
        deviceScaleFactor = scale
        val widthDip = (pixelWidth / scale).roundToInt().coerceAtLeast(1)
        val heightDip = (pixelHeight / scale).roundToInt().coerceAtLeast(1)
        requestedWidth = widthDip
        requestedHeight = heightDip
        currentBrowser?.getHost()?.resize(widthDip, heightDip)
    }

    internal fun dispose() {
        val running = currentBrowser
        currentBrowser = null
        createRequested = false
        pendingUrl = null
        targetUrl = null
        if (running != null) {
            closing = true
            // CEF 158 can trap in the browser process when an Alloy browser is
            // closed directly on certain pages (observed with google.com).
            // Navigating to about:blank first and closing from onLoadEnd avoids
            // that teardown path.
            val frame = runCatching { running.getMainFrame() }.getOrNull()
            val pageUrl = runCatching { frame?.url }.getOrNull()
            if (frame != null && !pageUrl.isNullOrBlank() && pageUrl != "about:blank") {
                closeAfterBlank = true
                try {
                    frame.loadUrl("about:blank")
                } catch (_: Throwable) {
                    closeAfterBlank = false
                    runCatching { running.getHost().close() }
                } finally {
                    frame.close()
                }
            } else {
                frame?.close()
                runCatching { running.getHost().close() }
            }
        }
        Snapshot.withMutableSnapshot {
            isReady = false
            frame = null
        }
    }

    /** Applies an updated `url` prop once the browser exists. */
    internal fun syncUrl(url: String) {
        if (isReady && url != targetUrl) loadUrl(url)
    }

    /** Navigates the main frame. Queued until the browser has been created. */
    fun loadUrl(url: String) {
        targetUrl = url
        val running = currentBrowser
        if (running == null) {
            pendingUrl = url
            return
        }
        val frame = running.getMainFrame()
        if (frame != null) {
            try {
                frame.loadUrl(url)
            } finally {
                frame.close()
            }
        } else {
            pendingUrl = url
        }
    }

    fun goBack() {
        currentBrowser?.goBack()
    }

    fun goForward() {
        currentBrowser?.goForward()
    }

    fun reload() {
        currentBrowser?.reload()
    }

    fun reloadIgnoreCache() {
        currentBrowser?.reloadIgnoreCache()
    }

    fun stopLoading() {
        currentBrowser?.stopLoad()
    }

    fun executeJavaScript(code: String) {
        currentBrowser?.executeJavaScript(code)
    }

    /**
     * Closes the browser and clears its state. The browser is recreated if the
     * hosting composable later reports a new size.
     */
    fun close() {
        dispose()
    }
}
private object CloseScheduler {
    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "cef-kmp-close").apply { isDaemon = true }
    }

    fun schedule(task: () -> Unit, delayMs: Long, unit: TimeUnit) {
        executor.schedule(task, delayMs, unit)
    }
}
