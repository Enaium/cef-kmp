package cn.enaium.cef

/** A frame inside a browser (maps to `cef_frame_t`). */
interface CefFrame {
    /** CEF's globally unique frame identifier, or an empty string if the frame does not exist yet. */
    val identifier: String
    val url: String
    val name: String
    val isMain: Boolean

    /** Executes JavaScript in this frame. Results are not returned; use the DOM or postMessage to observe them. */
    fun executeJavaScript(code: String, scriptUrl: String = "", startLine: Int = 0)

    fun loadUrl(url: String)

    /**
     * Releases the native frame reference held by this handle. Borrowed frames
     * passed to [CefClient] callbacks do not own a reference, so this is a no-op
     * for them; they are only valid for the duration of the callback that
     * received them. Frames returned by [CefBrowser.getMainFrame] or
     * [CefBrowser.getFocusedFrame] own a reference and should be closed when no
     * longer needed (or released automatically by GC).
     */
    fun close() {}
}

/** Browser instance handle (maps to `cef_browser_t`). */
interface CefBrowser {
    val identifier: Int
    val isValid: Boolean

    fun getHost(): CefBrowserHost

    fun canGoBack(): Boolean
    fun goBack()
    fun canGoForward(): Boolean
    fun goForward()
    fun isLoading(): Boolean
    fun reload()
    fun reloadIgnoreCache()
    fun stopLoad()

    fun getMainFrame(): CefFrame?
    fun getFocusedFrame(): CefFrame?

    /** Convenience wrapper around [getMainFrame] + [CefFrame.executeJavaScript]. */
    fun executeJavaScript(code: String, scriptUrl: String = "", startLine: Int = 0): Boolean {
        val frame = getMainFrame() ?: return false
        return try {
            frame.executeJavaScript(code, scriptUrl, startLine)
            true
        } finally {
            frame.close()
        }
    }
}

/** Per-browser host operations (maps to `cef_browser_host_t`). */
interface CefBrowserHost {
    /** Browser associated with this host, if it is still alive. */
    val browser: CefBrowser?

    /** Closes the browser. With off-screen rendering a non-forced close completes immediately. */
    fun close(forceClose: Boolean = false)

    fun tryClose(): Boolean

    fun setFocus(focus: Boolean)

    /**
     * Updates the logical view size in DIP pixels and notifies CEF
     * (`was_resized`). The default `get_view_rect` implementation reports this
     * size. Call this whenever the embedding component's size changes.
     */
    fun resize(width: Int, height: Int)

    /** Notifies CEF that the view rectangle changed; call after [CefClient.getViewRect] returns a new size. */
    fun wasResized()

    fun wasHidden(hidden: Boolean)

    fun notifyScreenInfoChanged()

    fun invalidate(type: CefPaintElementType = CefPaintElementType.View)

    fun sendKeyEvent(event: CefKeyEvent)

    fun sendMouseClickEvent(
        x: Int,
        y: Int,
        button: CefMouseButton,
        mouseUp: Boolean,
        clickCount: Int = 1,
        modifiers: Int = CefEventFlags.NONE,
    )

    fun sendMouseMoveEvent(
        x: Int,
        y: Int,
        mouseLeave: Boolean = false,
        modifiers: Int = CefEventFlags.NONE,
    )

    fun sendMouseWheelEvent(
        x: Int,
        y: Int,
        deltaX: Int,
        deltaY: Int,
        modifiers: Int = CefEventFlags.NONE,
    )

    fun getWindowlessFrameRate(): Int

    fun setWindowlessFrameRate(frameRate: Int)

    fun getZoomLevel(): Double

    fun setZoomLevel(zoomLevel: Double)

    fun setAudioMuted(muted: Boolean)

    fun isAudioMuted(): Boolean

    fun isFullscreen(): Boolean
}

/** Factory functions that create browsers (maps to the free `cef_browser_host_*` C API functions). */
expect object CefBrowsers {
    /**
     * Creates a browser asynchronously. The corresponding [CefBrowser] is
     * delivered through [CefClient.onAfterCreated]. Returns `false` if the
     * request could not be queued. All arguments are copied internally.
     */
    fun createBrowser(
        windowInfo: CefWindowInfo,
        client: CefClient,
        url: String,
        settings: CefBrowserSettings = CefBrowserSettings(),
    ): Boolean
}
