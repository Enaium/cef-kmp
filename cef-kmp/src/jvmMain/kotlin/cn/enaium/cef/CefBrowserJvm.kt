package cn.enaium.cef

import com.sun.jna.Memory
import com.sun.jna.Pointer
import java.lang.ref.Cleaner

private val frameCleaner: Cleaner = Cleaner.create()

/** Wraps `cef_frame_t`. Borrowed frames are only valid during their callback. */
internal class JvmCefFrame(
    private val ptr: Pointer,
    owned: Boolean,
) : CefFrame {
    private val cleanable: Cleaner.Cleanable? = if (owned) {
        frameCleaner.register(this, ReleaseAction(ptr))
    } else {
        null
    }

    private class ReleaseAction(private val ptr: Pointer) : Runnable {
        override fun run() {
            runCatching { baseRelease(ptr) }
        }
    }

    override val identifier: String
        get() = readCefUserfreeString(callMethodPointer(ptr, CefLayout.FRAME_GET_IDENTIFIER))

    override val url: String
        get() = readCefUserfreeString(callMethodPointer(ptr, CefLayout.FRAME_GET_URL))

    override val name: String
        get() = readCefUserfreeString(callMethodPointer(ptr, CefLayout.FRAME_GET_NAME))

    override val isMain: Boolean
        get() = callMethodInt(ptr, CefLayout.FRAME_IS_MAIN) != 0

    override fun executeJavaScript(code: String, scriptUrl: String, startLine: Int) {
        val keep = ArrayList<Memory>()
        val codeMem = buildCefString(code, keep)
        val urlMem = buildCefString(scriptUrl, keep)
        callMethodVoid(ptr, CefLayout.FRAME_EXECUTE_JAVA_SCRIPT, codeMem, urlMem, startLine)
    }

    override fun loadUrl(url: String) {
        val keep = ArrayList<Memory>()
        val urlMem = buildCefString(url, keep)
        callMethodVoid(ptr, CefLayout.FRAME_LOAD_URL, urlMem)
    }

    /** Releases the underlying reference immediately instead of waiting for GC. */
    fun release() {
        cleanable?.clean()
    }

    override fun close() = release()
}

internal fun buildCefString(value: String, keep: MutableList<Memory>): Memory {
    val memory = Memory(CefLayout.STRING_SIZE)
    memory.clear()
    memory.putCefString(0, value, keep)
    keep.add(memory)
    return memory
}

internal class JvmCefBrowser(
    private val ptr: Pointer,
    private val state: JvmClientState?,
    owned: Boolean,
    createHost: Boolean = true,
) : CefBrowser {
    @Volatile
    private var closed = false

    private val ownsReference = owned

    internal fun stateOrNull(): JvmClientState? = state

    @Volatile
    private var host: JvmCefBrowserHost? = if (createHost) {
        val hostPtr = callMethodPointer(ptr, CefLayout.BROWSER_GET_HOST)
        if (hostPtr != null) JvmCefBrowserHost(this, hostPtr) else null
    } else {
        null
    }

    init {
        if (owned) baseAddRef(ptr)
    }

    override val identifier: Int
        get() = if (closed) 0 else callMethodInt(ptr, CefLayout.BROWSER_GET_IDENTIFIER)

    override val isValid: Boolean
        get() = !closed && callMethodInt(ptr, CefLayout.BROWSER_IS_VALID) != 0

    override fun getHost(): CefBrowserHost {
        host?.let { return it }
        synchronized(this) {
            host?.let { return it }
            val hostPtr = if (closed) null else callMethodPointer(ptr, CefLayout.BROWSER_GET_HOST)
            val created = if (hostPtr != null) JvmCefBrowserHost(this, hostPtr) else JvmCefBrowserHost(this, null)
            host = created
            return created
        }
    }

    override fun canGoBack(): Boolean =
        !closed && callMethodInt(ptr, CefLayout.BROWSER_CAN_GO_BACK) != 0

    override fun goBack() {
        if (!closed) callMethodVoid(ptr, CefLayout.BROWSER_GO_BACK)
    }

    override fun canGoForward(): Boolean =
        !closed && callMethodInt(ptr, CefLayout.BROWSER_CAN_GO_FORWARD) != 0

    override fun goForward() {
        if (!closed) callMethodVoid(ptr, CefLayout.BROWSER_GO_FORWARD)
    }

    override fun isLoading(): Boolean =
        !closed && callMethodInt(ptr, CefLayout.BROWSER_IS_LOADING) != 0

    override fun reload() {
        if (!closed) callMethodVoid(ptr, CefLayout.BROWSER_RELOAD)
    }

    override fun reloadIgnoreCache() {
        if (!closed) callMethodVoid(ptr, CefLayout.BROWSER_RELOAD_IGNORE_CACHE)
    }

    override fun stopLoad() {
        if (!closed) callMethodVoid(ptr, CefLayout.BROWSER_STOP_LOAD)
    }

    override fun getMainFrame(): CefFrame? {
        if (closed) return null
        val frame = callMethodPointer(ptr, CefLayout.BROWSER_GET_MAIN_FRAME) ?: return null
        return JvmCefFrame(frame, owned = true)
    }

    override fun getFocusedFrame(): CefFrame? {
        if (closed) return null
        val frame = callMethodPointer(ptr, CefLayout.BROWSER_GET_FOCUSED_FRAME) ?: return null
        return JvmCefFrame(frame, owned = true)
    }

    internal fun markClosed() {
        if (closed) return
        closed = true
        val h = host
        host = null
        h?.release()
        if (ownsReference) baseRelease(ptr)
    }
}

internal class JvmCefBrowserHost(
    private val owner: JvmCefBrowser?,
    initialPtr: Pointer?,
) : CefBrowserHost {
    private val lock = Any()
    private var ptr: Pointer? = initialPtr
    private var activeCalls = 0
    private var pendingRelease = false
    private var released = false

    override val browser: CefBrowser?
        get() = synchronized(lock) { if (ptr != null && !pendingRelease) owner else null }

    internal fun release() {
        var toRelease: Pointer? = null
        synchronized(lock) {
            if (released) return
            pendingRelease = true
            if (activeCalls == 0) {
                released = true
                toRelease = ptr
                ptr = null
            }
        }
        val current = toRelease
        if (current != null) runCatching { baseRelease(current) }
    }

    private inline fun <T> withHost(default: T, block: (Pointer) -> T): T {
        var current: Pointer? = null
        synchronized(lock) {
            if (!released && !pendingRelease) {
                val value = ptr
                if (value != null) {
                    activeCalls++
                    current = value
                }
            }
        }
        val host = current ?: return default
        return try {
            block(host)
        } catch (t: Throwable) {
            logCefCallbackError("CefBrowserHost", t)
            default
        } finally {
            var toRelease: Pointer? = null
            synchronized(lock) {
                activeCalls--
                if (activeCalls == 0 && pendingRelease && !released) {
                    released = true
                    toRelease = ptr
                    ptr = null
                }
            }
            val releasePtr = toRelease
            if (releasePtr != null) runCatching { baseRelease(releasePtr) }
        }
    }

    override fun close(forceClose: Boolean) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_CLOSE_BROWSER, if (forceClose) 1 else 0)
        }
    }

    override fun tryClose(): Boolean =
        withHost(false) { host -> callMethodInt(host, CefLayout.HOST_TRY_CLOSE_BROWSER) != 0 }

    override fun setFocus(focus: Boolean) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_SET_FOCUS, if (focus) 1 else 0)
        }
    }

    override fun resize(width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        owner?.stateOrNull()?.let { state ->
            state.viewWidth = w
            state.viewHeight = h
        }
        withHost(Unit) { host -> callMethodVoid(host, CefLayout.HOST_WAS_RESIZED) }
    }

    override fun wasResized() {
        withHost(Unit) { host -> callMethodVoid(host, CefLayout.HOST_WAS_RESIZED) }
    }

    override fun wasHidden(hidden: Boolean) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_WAS_HIDDEN, if (hidden) 1 else 0)
        }
    }

    override fun notifyScreenInfoChanged() {
        withHost(Unit) { host -> callMethodVoid(host, CefLayout.HOST_NOTIFY_SCREEN_INFO_CHANGED) }
    }

    override fun invalidate(type: CefPaintElementType) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_INVALIDATE, type.value)
        }
    }

    override fun sendKeyEvent(event: CefKeyEvent) {
        withHost(Unit) { host ->
            val memory = Memory(CefLayout.KEY_EVENT_SIZE.toLong())
            memory.clear()
            memory.setLong(0, CefLayout.KEY_EVENT_SIZE.toLong())
            memory.setInt(CefLayout.KEY_EVENT_TYPE, event.type.value)
            memory.setInt(CefLayout.KEY_EVENT_MODIFIERS, event.modifiers)
            memory.setInt(CefLayout.KEY_EVENT_WINDOWS_KEY_CODE, event.windowsKeyCode)
            memory.setInt(CefLayout.KEY_EVENT_NATIVE_KEY_CODE, event.nativeKeyCode)
            memory.setInt(CefLayout.KEY_EVENT_IS_SYSTEM_KEY, if (event.isSystemKey) 1 else 0)
            memory.setShort(CefLayout.KEY_EVENT_CHARACTER, event.character.code.toShort())
            memory.setShort(CefLayout.KEY_EVENT_UNMODIFIED_CHARACTER, event.unmodifiedCharacter.code.toShort())
            memory.setInt(CefLayout.KEY_EVENT_FOCUS_ON_EDITABLE_FIELD, if (event.focusOnEditableField) 1 else 0)
            callMethodVoid(host, CefLayout.HOST_SEND_KEY_EVENT, memory)
        }
    }

    override fun sendMouseClickEvent(
        x: Int,
        y: Int,
        button: CefMouseButton,
        mouseUp: Boolean,
        clickCount: Int,
        modifiers: Int,
    ) {
        withHost(Unit) { host ->
            val memory = mouseEvent(x, y, modifiers)
            callMethodVoid(
                host,
                CefLayout.HOST_SEND_MOUSE_CLICK_EVENT,
                memory,
                button.value,
                if (mouseUp) 1 else 0,
                clickCount,
            )
        }
    }

    override fun sendMouseMoveEvent(x: Int, y: Int, mouseLeave: Boolean, modifiers: Int) {
        withHost(Unit) { host ->
            val memory = mouseEvent(x, y, modifiers)
            callMethodVoid(host, CefLayout.HOST_SEND_MOUSE_MOVE_EVENT, memory, if (mouseLeave) 1 else 0)
        }
    }

    override fun sendMouseWheelEvent(x: Int, y: Int, deltaX: Int, deltaY: Int, modifiers: Int) {
        withHost(Unit) { host ->
            val memory = mouseEvent(x, y, modifiers)
            callMethodVoid(host, CefLayout.HOST_SEND_MOUSE_WHEEL_EVENT, memory, deltaX, deltaY)
        }
    }

    private fun mouseEvent(x: Int, y: Int, modifiers: Int): Memory {
        val memory = Memory(CefLayout.MOUSE_EVENT_SIZE.toLong())
        memory.clear()
        memory.setInt(CefLayout.MOUSE_EVENT_X, x)
        memory.setInt(CefLayout.MOUSE_EVENT_Y, y)
        memory.setInt(CefLayout.MOUSE_EVENT_MODIFIERS, modifiers)
        return memory
    }

    override fun getWindowlessFrameRate(): Int =
        withHost(0) { host -> callMethodInt(host, CefLayout.HOST_GET_WINDOWLESS_FRAME_RATE) }

    override fun setWindowlessFrameRate(frameRate: Int) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_SET_WINDOWLESS_FRAME_RATE, frameRate)
        }
    }

    override fun getZoomLevel(): Double =
        withHost(0.0) { host -> callMethodDouble(host, CefLayout.HOST_GET_ZOOM_LEVEL) }

    override fun setZoomLevel(zoomLevel: Double) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_SET_ZOOM_LEVEL, zoomLevel)
        }
    }

    override fun setAudioMuted(muted: Boolean) {
        withHost(Unit) { host ->
            callMethodVoid(host, CefLayout.HOST_SET_AUDIO_MUTED, if (muted) 1 else 0)
        }
    }

    override fun isAudioMuted(): Boolean =
        withHost(false) { host -> callMethodInt(host, CefLayout.HOST_IS_AUDIO_MUTED) != 0 }

    override fun isFullscreen(): Boolean =
        withHost(false) { host -> callMethodInt(host, CefLayout.HOST_IS_FULLSCREEN) != 0 }
}

internal class JvmCefCommandLine(private val ptr: Pointer) : CefCommandLine {
    override fun hasSwitch(name: String): Boolean {
        val keep = ArrayList<Memory>()
        val nameMem = buildCefString(name, keep)
        return callMethodInt(ptr, CefLayout.CMDLINE_HAS_SWITCH, nameMem) != 0
    }

    override fun getSwitchValue(name: String): String {
        val keep = ArrayList<Memory>()
        val nameMem = buildCefString(name, keep)
        return readCefUserfreeString(callMethodPointer(ptr, CefLayout.CMDLINE_GET_SWITCH_VALUE, nameMem))
    }

    override fun appendSwitch(name: String) {
        val keep = ArrayList<Memory>()
        val nameMem = buildCefString(name, keep)
        callMethodVoid(ptr, CefLayout.CMDLINE_APPEND_SWITCH, nameMem)
    }

    override fun appendSwitchWithValue(name: String, value: String) {
        val keep = ArrayList<Memory>()
        val nameMem = buildCefString(name, keep)
        val valueMem = buildCefString(value, keep)
        callMethodVoid(ptr, CefLayout.CMDLINE_APPEND_SWITCH_WITH_VALUE, nameMem, valueMem)
    }

    override fun appendArgument(argument: String) {
        val keep = ArrayList<Memory>()
        val argMem = buildCefString(argument, keep)
        callMethodVoid(ptr, CefLayout.CMDLINE_APPEND_ARGUMENT, argMem)
    }
}
