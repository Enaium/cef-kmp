package cn.enaium.cef.compencil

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
import cn.enaium.compencil.graphics.ExternalImageHandle
import cn.enaium.compencil.graphics.FramePoolConfig
import cn.enaium.compencil.graphics.OffscreenFramePool
import cn.enaium.compencil.graphics.OffscreenFrameSize
import cn.enaium.compencil.graphics.OffscreenPixelFormat
import cn.enaium.compencil.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

/**
 * State holder for the Compencil [CefBrowser] composable.
 *
 * The controller owns the CEF browser, the observable page state, and the
 * [OffscreenFramePool] that carries painted frames from CEF's render thread to
 * the Compencil UI thread. A new pool is created whenever the host size
 * changes.
 *
 * Calls into the browser are safe before the composable is attached:
 * navigation requests are queued until the browser exists.
 */
class CefBrowserController {
    /** Current page title reported by CEF. */
    var title by mutableStateOf("")
        private set

    /** Current main-frame address reported by CEF. */
    var url by mutableStateOf("")
        private set

    var isLoading by mutableStateOf(false)
        private set

    var canGoBack by mutableStateOf(false)
        private set

    var canGoForward by mutableStateOf(false)
        private set

    /** Whether the CEF browser has been created and is usable. */
    var isReady by mutableStateOf(false)
        private set

    /** Number of painted frames published to [framePool]. */
    var frameCount by mutableStateOf(0)
        private set

    /**
     * Latest-frame-wins frame source for `ExternalSurface`. Replaced (and the
     * previous pool closed) when the host size changes; `null` before the first
     * layout pass or after [dispose].
     */
    var framePool by mutableStateOf<OffscreenFramePool?>(null)
        private set

    /** Optional hook for page console messages. */
    var onConsoleMessage: ((level: Int, message: String, source: String, line: Int) -> Unit)? = null

    /** Optional hook invoked after the browser has been created (on a CEF thread). */
    var onBrowserCreated: ((CefBrowser) -> Unit)? = null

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
        closeScope.launch {
            delay(100)
            runCatching { browser.getHost().close() }
        }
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
            if (buffer.width <= 0 || buffer.height <= 0) return
            var pool = framePool
            if (pool == null || pool.size.width != buffer.width || pool.size.height != buffer.height) {
                // CEF scales the DIP view size by the screen scale factor; use
                // the exact paint dimensions so rounding differences between
                // the host's pixel size and CEF's buffer never drop frames.
                val replacement = newFramePool(buffer.width, buffer.height)
                val stale = pool
                framePool = replacement
                stale?.close()
                pool = replacement
            }
            val writer = pool.acquireWriteFrame() ?: return
            try {
                val handle = writer.handle as? ExternalImageHandle.Cpu
                if (handle == null ||
                    handle.image.width != buffer.width ||
                    handle.image.height != buffer.height
                ) {
                    writer.cancel()
                    return
                }
                // CEF paints BGRA bytes; little-endian Ints are 0xAARRGGBB,
                // which is exactly Compencil's packed ImageBitmap layout.
                buffer.copyPixelsToArgb(handle.image.pixels)
                writer.publish()
                if (framePool === pool) frameCount++
            } catch (_: Throwable) {
                writer.cancel()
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
            isReady = true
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
            isReady = false
            isLoading = false
            canGoBack = false
            canGoForward = false
        }

        override fun onTitleChange(browser: CefBrowser, title: String) {
            this@CefBrowserController.title = title
        }

        override fun onAddressChange(browser: CefBrowser, frame: CefFrame?, url: String) {
            if (frame == null || frame.isMain) {
                this@CefBrowserController.url = url
            }
        }

        override fun onLoadingStateChange(
            browser: CefBrowser,
            isLoading: Boolean,
            canGoBack: Boolean,
            canGoForward: Boolean,
        ) {
            this@CefBrowserController.isLoading = isLoading
            this@CefBrowserController.canGoBack = canGoBack
            this@CefBrowserController.canGoForward = canGoForward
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

    /**
     * Updates the host size. [pixelWidth]/[pixelHeight] are layout pixels at
     * [density]; CEF view coordinates are DIPs and its paint buffer is scaled
     * by the device scale factor reported through [CefClient.getScreenInfo].
     */
    internal fun onViewSizeChanged(pixelWidth: Int, pixelHeight: Int, density: Float) {
        if (pixelWidth <= 0 || pixelHeight <= 0) return
        val scale = if (density > 0f && density.isFinite()) density else 1f
        deviceScaleFactor = scale
        val widthDip = (pixelWidth / scale).roundToInt().coerceAtLeast(1)
        val heightDip = (pixelHeight / scale).roundToInt().coerceAtLeast(1)
        requestedWidth = widthDip
        requestedHeight = heightDip
        val previous = framePool
        if (previous == null || previous.size.width != pixelWidth || previous.size.height != pixelHeight) {
            framePool = newFramePool(pixelWidth, pixelHeight)
            previous?.close()
        }
        currentBrowser?.getHost()?.resize(widthDip, heightDip)
    }

    private fun newFramePool(pixelWidth: Int, pixelHeight: Int): OffscreenFramePool =
        OffscreenFramePool(
            size = OffscreenFrameSize(pixelWidth, pixelHeight),
            format = OffscreenPixelFormat.BGRA8,
            config = FramePoolConfig(
                initialBufferCount = 3,
                maxBufferCount = 5,
                dropOldFrames = true,
            ),
        )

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

    internal fun dispose() {
        val running = currentBrowser
        currentBrowser = null
        createRequested = false
        pendingUrl = null
        targetUrl = null
        if (running != null) {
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
        framePool?.close()
        framePool = null
        isReady = false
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

    fun stopLoad() {
        currentBrowser?.stopLoad()
    }

    /** Executes [code] in the main frame, returning `false` before the browser exists. */
    fun executeJavaScript(code: String): Boolean = currentBrowser?.executeJavaScript(code) ?: false

    /** Returns the main frame, or `null` if no browser exists. The caller must close it. */
    fun getMainFrame(): CefFrame? = currentBrowser?.getMainFrame()
}

private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
