@file:OptIn(ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package cn.enaium.cef

import kotlinx.cinterop.*
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

import cn.enaium.cef.capi.*
import kotlin.concurrent.Volatile
import kotlin.native.ref.createCleaner

private class NativeFrameRef(val ptr: CPointer<cef_frame_t>) {
    private val released = atomic(false)

    fun release() {
        if (released.compareAndSet(expect = false, update = true)) {
            ptr.pointed.base.release?.invoke(ptr.reinterpret())
        }
    }
}

internal class NativeCefFrame(
    framePtr: CPointer<cef_frame_t>,
    owned: Boolean,
) : CefFrame {
    private val ownsReference = owned
    private val ref = NativeFrameRef(framePtr)
    private val cleaner = if (ownsReference) createCleaner(ref) { it.release() } else null
    private val ptr: CPointer<cef_frame_t> get() = ref.ptr

    override val identifier: String
        get() = readCefUserfreeString(ptr.pointed.get_identifier?.invoke(ptr))

    override val url: String
        get() = readCefUserfreeString(ptr.pointed.get_url?.invoke(ptr))

    override val name: String
        get() = readCefUserfreeString(ptr.pointed.get_name?.invoke(ptr))

    override val isMain: Boolean
        get() = (ptr.pointed.is_main?.invoke(ptr) ?: 0) != 0

    override fun executeJavaScript(code: String, scriptUrl: String, startLine: Int) {
        memScoped {
            val codeString = alloc<cef_string_t>()
            val urlString = alloc<cef_string_t>()
            writeCefString(codeString.ptr, code)
            writeCefString(urlString.ptr, scriptUrl)
            ptr.pointed.execute_java_script?.invoke(ptr, codeString.ptr, urlString.ptr, startLine)
        }
    }

    override fun loadUrl(url: String) {
        memScoped {
            val urlString = alloc<cef_string_t>()
            writeCefString(urlString.ptr, url)
            ptr.pointed.load_url?.invoke(ptr, urlString.ptr)
        }
    }

    internal fun release() {
        if (ownsReference) ref.release()
    }

    override fun close() = release()
}

internal class NativeCefBrowser(
    private val ptr: CPointer<cef_browser_t>,
    private val state: NativeClientState?,
    owned: Boolean,
    createHost: Boolean = true,
) : CefBrowser {
    @Volatile
    private var closed = false

    private val ownsReference = owned

    @Volatile
    private var host: NativeCefBrowserHost? = if (createHost) {
        val hostPtr = ptr.pointed.get_host?.invoke(ptr)
        if (hostPtr != null) NativeCefBrowserHost(this, hostPtr) else null
    } else {
        null
    }

    init {
        if (owned) ptr.pointed.base.add_ref?.invoke(ptr.reinterpret())
    }

    internal fun stateOrNull(): NativeClientState? = state

    override val identifier: Int
        get() = if (closed) 0 else (ptr.pointed.get_identifier?.invoke(ptr) ?: 0)

    override val isValid: Boolean
        get() = !closed && (ptr.pointed.is_valid?.invoke(ptr) ?: 0) != 0

    override fun getHost(): CefBrowserHost {
        host?.let { return it }
        val hostPtr = if (closed) null else ptr.pointed.get_host?.invoke(ptr)
        val created = NativeCefBrowserHost(this, hostPtr)
        host = created
        return created
    }

    override fun canGoBack(): Boolean = !closed && (ptr.pointed.can_go_back?.invoke(ptr) ?: 0) != 0

    override fun goBack() {
        if (!closed) ptr.pointed.go_back?.invoke(ptr)
    }

    override fun canGoForward(): Boolean = !closed && (ptr.pointed.can_go_forward?.invoke(ptr) ?: 0) != 0

    override fun goForward() {
        if (!closed) ptr.pointed.go_forward?.invoke(ptr)
    }

    override fun isLoading(): Boolean = !closed && (ptr.pointed.is_loading?.invoke(ptr) ?: 0) != 0

    override fun reload() {
        if (!closed) ptr.pointed.reload?.invoke(ptr)
    }

    override fun reloadIgnoreCache() {
        if (!closed) ptr.pointed.reload_ignore_cache?.invoke(ptr)
    }

    override fun stopLoad() {
        if (!closed) ptr.pointed.stop_load?.invoke(ptr)
    }

    override fun getMainFrame(): CefFrame? {
        if (closed) return null
        val frame = ptr.pointed.get_main_frame?.invoke(ptr) ?: return null
        return NativeCefFrame(frame, owned = true)
    }

    override fun getFocusedFrame(): CefFrame? {
        if (closed) return null
        val frame = ptr.pointed.get_focused_frame?.invoke(ptr) ?: return null
        return NativeCefFrame(frame, owned = true)
    }

    override fun executeJavaScript(code: String, scriptUrl: String, startLine: Int): Boolean {
        if (closed) return false
        val frame = ptr.pointed.get_main_frame?.invoke(ptr) ?: return false
        try {
            NativeCefFrame(frame, owned = false).executeJavaScript(code, scriptUrl, startLine)
        } finally {
            frame.pointed.base.release?.invoke(frame.reinterpret())
        }
        return true
    }

    internal fun markClosed() {
        if (closed) return
        closed = true
        val currentHost = host
        host = null
        currentHost?.release()
        if (ownsReference) ptr.pointed.base.release?.invoke(ptr.reinterpret())
    }
}

internal class NativeCefBrowserHost(
    private val owner: NativeCefBrowser?,
    initialPtr: CPointer<cef_browser_host_t>?,
) : CefBrowserHost {
    private val lock = reentrantLock()
    private var ptr: CPointer<cef_browser_host_t>? = initialPtr
    private var activeCalls = 0
    private var pendingRelease = false
    private var released = false

    override val browser: CefBrowser?
        get() = lock.withLock { if (ptr != null && !pendingRelease) owner else null }

    internal fun release() {
        var toRelease: CPointer<cef_browser_host_t>? = null
        lock.withLock {
            if (released) return
            pendingRelease = true
            if (activeCalls == 0) {
                released = true
                toRelease = ptr
                ptr = null
            }
        }
        val current = toRelease
        if (current != null) {
            runCatching { current.pointed.base.release?.invoke(current.reinterpret()) }
        }
    }

    private inline fun <T> withHost(default: T, block: (CPointer<cef_browser_host_t>) -> T): T {
        var current: CPointer<cef_browser_host_t>? = null
        lock.withLock {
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
        } catch (error: Throwable) {
            nativeCallbackFailure("CefBrowserHost", error)
            default
        } finally {
            var toRelease: CPointer<cef_browser_host_t>? = null
            lock.withLock {
                activeCalls--
                if (activeCalls == 0 && pendingRelease && !released) {
                    released = true
                    toRelease = ptr
                    ptr = null
                }
            }
            val releasePtr = toRelease
            if (releasePtr != null) {
                runCatching { releasePtr.pointed.base.release?.invoke(releasePtr.reinterpret()) }
            }
        }
    }

    override fun close(forceClose: Boolean) {
        withHost(Unit) { host ->
            host.pointed.close_browser?.invoke(host, if (forceClose) 1 else 0)
        }
    }

    override fun tryClose(): Boolean =
        withHost(false) { host -> (host.pointed.try_close_browser?.invoke(host) ?: 0) != 0 }

    override fun setFocus(focus: Boolean) {
        withHost(Unit) { host ->
            host.pointed.set_focus?.invoke(host, if (focus) 1 else 0)
        }
    }

    override fun resize(width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        owner?.stateOrNull()?.let { state ->
            state.viewWidth = w
            state.viewHeight = h
        }
        withHost(Unit) { host -> host.pointed.was_resized?.invoke(host) }
    }

    override fun wasResized() {
        withHost(Unit) { host -> host.pointed.was_resized?.invoke(host) }
    }

    override fun wasHidden(hidden: Boolean) {
        withHost(Unit) { host ->
            host.pointed.was_hidden?.invoke(host, if (hidden) 1 else 0)
        }
    }

    override fun notifyScreenInfoChanged() {
        withHost(Unit) { host -> host.pointed.notify_screen_info_changed?.invoke(host) }
    }

    override fun invalidate(type: CefPaintElementType) {
        withHost(Unit) { host ->
            host.pointed.invalidate?.invoke(host, type.value.toUInt())
        }
    }

    override fun sendKeyEvent(event: CefKeyEvent) {
        withHost(Unit) { host ->
            memScoped {
                val keyEvent = alloc<cef_key_event_t>()
                keyEvent.size = sizeOf<cef_key_event_t>().toULong()
                keyEvent.type = event.type.value.toUInt()
                keyEvent.modifiers = event.modifiers.toUInt()
                keyEvent.windows_key_code = event.windowsKeyCode
                keyEvent.native_key_code = event.nativeKeyCode
                keyEvent.is_system_key = if (event.isSystemKey) 1 else 0
                keyEvent.character = event.character.code.toUShort()
                keyEvent.unmodified_character = event.unmodifiedCharacter.code.toUShort()
                keyEvent.focus_on_editable_field = if (event.focusOnEditableField) 1 else 0
                host.pointed.send_key_event?.invoke(host, keyEvent.ptr)
            }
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
            memScoped {
                val mouse = allocMouseEvent(x, y, modifiers)
                host.pointed.send_mouse_click_event?.invoke(
                    host,
                    mouse.ptr,
                    button.value,
                    if (mouseUp) 1 else 0,
                    clickCount,
                )
            }
        }
    }

    override fun sendMouseMoveEvent(x: Int, y: Int, mouseLeave: Boolean, modifiers: Int) {
        withHost(Unit) { host ->
            memScoped {
                val mouse = allocMouseEvent(x, y, modifiers)
                host.pointed.send_mouse_move_event?.invoke(host, mouse.ptr, if (mouseLeave) 1 else 0)
            }
        }
    }

    override fun sendMouseWheelEvent(x: Int, y: Int, deltaX: Int, deltaY: Int, modifiers: Int) {
        withHost(Unit) { host ->
            memScoped {
                val mouse = allocMouseEvent(x, y, modifiers)
                host.pointed.send_mouse_wheel_event?.invoke(host, mouse.ptr, deltaX, deltaY)
            }
        }
    }

    private fun kotlinx.cinterop.MemScope.allocMouseEvent(x: Int, y: Int, modifiers: Int): cef_mouse_event_t {
        val mouse = alloc<cef_mouse_event_t>()
        mouse.x = x
        mouse.y = y
        mouse.modifiers = modifiers.toUInt()
        return mouse
    }

    override fun getWindowlessFrameRate(): Int =
        withHost(0) { host -> host.pointed.get_windowless_frame_rate?.invoke(host) ?: 0 }

    override fun setWindowlessFrameRate(frameRate: Int) {
        withHost(Unit) { host ->
            host.pointed.set_windowless_frame_rate?.invoke(host, frameRate)
        }
    }

    override fun getZoomLevel(): Double =
        withHost(0.0) { host -> host.pointed.get_zoom_level?.invoke(host) ?: 0.0 }

    override fun setZoomLevel(zoomLevel: Double) {
        withHost(Unit) { host ->
            host.pointed.set_zoom_level?.invoke(host, zoomLevel)
        }
    }

    override fun setAudioMuted(muted: Boolean) {
        withHost(Unit) { host ->
            host.pointed.set_audio_muted?.invoke(host, if (muted) 1 else 0)
        }
    }

    override fun isAudioMuted(): Boolean =
        withHost(false) { host -> (host.pointed.is_audio_muted?.invoke(host) ?: 0) != 0 }

    override fun isFullscreen(): Boolean =
        withHost(false) { host -> (host.pointed.is_fullscreen?.invoke(host) ?: 0) != 0 }
}

internal class NativeCefCommandLine(private val ptr: CPointer<cef_command_line_t>) : CefCommandLine {
    override fun hasSwitch(name: String): Boolean = memScoped {
        val nameString = alloc<cef_string_t>()
        writeCefString(nameString.ptr, name)
        (ptr.pointed.has_switch?.invoke(ptr, nameString.ptr) ?: 0) != 0
    }

    override fun getSwitchValue(name: String): String = memScoped {
        val nameString = alloc<cef_string_t>()
        writeCefString(nameString.ptr, name)
        readCefUserfreeString(ptr.pointed.get_switch_value?.invoke(ptr, nameString.ptr))
    }

    override fun appendSwitch(name: String) {
        memScoped {
            val nameString = alloc<cef_string_t>()
            writeCefString(nameString.ptr, name)
            ptr.pointed.append_switch?.invoke(ptr, nameString.ptr)
        }
    }

    override fun appendSwitchWithValue(name: String, value: String) {
        memScoped {
            val nameString = alloc<cef_string_t>()
            val valueString = alloc<cef_string_t>()
            writeCefString(nameString.ptr, name)
            writeCefString(valueString.ptr, value)
            ptr.pointed.append_switch_with_value?.invoke(ptr, nameString.ptr, valueString.ptr)
        }
    }

    override fun appendArgument(argument: String) {
        memScoped {
            val argumentString = alloc<cef_string_t>()
            writeCefString(argumentString.ptr, argument)
            ptr.pointed.append_argument?.invoke(ptr, argumentString.ptr)
        }
    }
}
