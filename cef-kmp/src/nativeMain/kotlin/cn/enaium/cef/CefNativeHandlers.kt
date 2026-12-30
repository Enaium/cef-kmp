@file:OptIn(ExperimentalForeignApi::class)

package cn.enaium.cef

import cn.enaium.cef.capi.*
import kotlinx.cinterop.*
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlin.concurrent.Volatile
import platform.posix.memset

// ---------------------------------------------------------------------------
// Registry
// ---------------------------------------------------------------------------

private val nativeRegistryLock = reentrantLock()
private val nativeClientStates = HashMap<Long, NativeClientState>()
private val nativeAppStates = HashMap<Long, NativeAppState>()

// Handler structs are never freed: CEF may still touch them from internal
// threads while a browser is being torn down. Keeping the Kotlin states reachable
// also guarantees the callback trampolines remain valid.
private val nativeRetained = ArrayList<Any>()

internal fun nativeRetainedAdd(value: Any) {
    nativeRegistryLock.withLock { nativeRetained.add(value) }
}

private fun pointerKey(pointer: CPointer<*>?): Long = pointer?.rawValue?.toLong() ?: 0L

internal fun lookupNativeClient(self: CPointer<*>?): NativeClientState? {
    val key = pointerKey(self)
    if (key == 0L) return null
    return nativeRegistryLock.withLock { nativeClientStates[key] }
}

internal fun lookupNativeApp(self: CPointer<*>?): NativeAppState? {
    val key = pointerKey(self)
    if (key == 0L) return null
    return nativeRegistryLock.withLock { nativeAppStates[key] }
}

private fun registerNativeClient(state: NativeClientState, vararg pointers: CPointer<*>) {
    nativeRegistryLock.withLock {
        for (pointer in pointers) nativeClientStates[pointerKey(pointer)] = state
    }
}

internal fun unregisterNativeClient(state: NativeClientState) {
    nativeRegistryLock.withLock {
        val iterator = nativeClientStates.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value === state) iterator.remove()
        }
    }
}

private fun registerNativeApp(state: NativeAppState, vararg pointers: CPointer<*>) {
    nativeRegistryLock.withLock {
        for (pointer in pointers) nativeAppStates[pointerKey(pointer)] = state
    }
}

internal fun nativeCallbackFailure(name: String, error: Throwable) {
    println("[cef-kmp] Exception in CEF callback $name: $error")
    error.printStackTrace()
}

private inline fun nativeCallback(name: String, block: () -> Unit) {
    try {
        block()
    } catch (error: Throwable) {
        nativeCallbackFailure(name, error)
    }
}

private inline fun nativeCallbackInt(name: String, default: Int, block: () -> Int): Int {
    return try {
        block()
    } catch (error: Throwable) {
        nativeCallbackFailure(name, error)
        default
    }
}

private inline fun <reified T : CStructVar> allocZeroed(): T {
    val value = nativeHeap.alloc<T>()
    memset(value.ptr, 0, sizeOf<T>().toULong())
    return value
}

// ---------------------------------------------------------------------------
// Base reference counting callbacks
// ---------------------------------------------------------------------------

private fun baseAddRefCallback(self: CPointer<cef_base_ref_counted_t>?) = Unit

private fun baseReleaseCallback(self: CPointer<cef_base_ref_counted_t>?): Int = 0

private fun baseHasOneRefCallback(self: CPointer<cef_base_ref_counted_t>?): Int = 0

private fun baseHasAtLeastOneRefCallback(self: CPointer<cef_base_ref_counted_t>?): Int = 1

private fun initBase(basePtr: CPointer<cef_base_ref_counted_t>, size: Long) {
    val base = basePtr.pointed
    memset(basePtr, 0, size.toULong())
    base.size = size.toULong()
    base.add_ref = staticCFunction(::baseAddRefCallback)
    base.release = staticCFunction(::baseReleaseCallback)
    base.has_one_ref = staticCFunction(::baseHasOneRefCallback)
    base.has_at_least_one_ref = staticCFunction(::baseHasAtLeastOneRefCallback)
}

// ---------------------------------------------------------------------------
// App + browser process handler
// ---------------------------------------------------------------------------

internal class NativeAppState(val app: CefApp) {
    val appStruct: cef_app_t = allocZeroed()
    val bphStruct: cef_browser_process_handler_t = allocZeroed()

    init {
        initBase(appStruct.ptr.reinterpret(), sizeOf<cef_app_t>())
        appStruct.on_before_command_line_processing = staticCFunction(::appBeforeCommandLineCallback)
        appStruct.get_browser_process_handler = staticCFunction(::appGetBrowserProcessHandlerCallback)

        initBase(bphStruct.ptr.reinterpret(), sizeOf<cef_browser_process_handler_t>())
        bphStruct.on_context_initialized = staticCFunction(::bphContextInitializedCallback)
        bphStruct.on_before_child_process_launch = staticCFunction(::bphBeforeChildProcessLaunchCallback)
        bphStruct.on_schedule_message_pump_work = staticCFunction(::bphScheduleMessagePumpWorkCallback)

        nativeRetainedAdd(this)
        registerNativeApp(this, appStruct.ptr, bphStruct.ptr)
    }
}

private fun appBeforeCommandLineCallback(
    self: CPointer<cef_app_t>?,
    processType: CPointer<cef_string_t>?,
    commandLine: CPointer<cef_command_line_t>?,
) = nativeCallback("onBeforeCommandLineProcessing") {
    val state = lookupNativeApp(self) ?: return@nativeCallback
    val commandLinePtr = commandLine ?: return@nativeCallback
    val parsedCommandLine = NativeCefCommandLine(commandLinePtr)
    if (nativeOs == NativeOs.Mac) {
        // Avoid blocking on the macOS keychain during profile initialization.
        parsedCommandLine.appendSwitch("use-mock-keychain")
    }
    state.app.onBeforeCommandLineProcessing(
        processType?.let(::readCefString),
        parsedCommandLine,
    )
}

private fun appGetBrowserProcessHandlerCallback(
    self: CPointer<cef_app_t>?,
): CPointer<cef_browser_process_handler_t>? = lookupNativeApp(self)?.bphStruct?.ptr

private fun bphContextInitializedCallback(self: CPointer<cef_browser_process_handler_t>?) =
    nativeCallback("onContextInitialized") {
        lookupNativeApp(self)?.app?.onContextInitialized()
    }

private fun bphBeforeChildProcessLaunchCallback(
    self: CPointer<cef_browser_process_handler_t>?,
    commandLine: CPointer<cef_command_line_t>?,
) = nativeCallback("onBeforeChildProcessLaunch") {
    val state = lookupNativeApp(self) ?: return@nativeCallback
    val commandLinePtr = commandLine ?: return@nativeCallback
    state.app.onBeforeChildProcessLaunch(NativeCefCommandLine(commandLinePtr))
}

private fun bphScheduleMessagePumpWorkCallback(
    self: CPointer<cef_browser_process_handler_t>?,
    delayMs: Long,
) = nativeCallback("onScheduleMessagePumpWork") {
    lookupNativeApp(self)?.app?.onScheduleMessagePumpWork(delayMs)
}

// ---------------------------------------------------------------------------
// Client + render / life span / display / load handlers
// ---------------------------------------------------------------------------

internal class NativeClientState(
    val client: CefClient,
    initialBounds: CefRect,
) {
    @Volatile
    var viewWidth: Int = if (initialBounds.width > 0) initialBounds.width else 800

    @Volatile
    var viewHeight: Int = if (initialBounds.height > 0) initialBounds.height else 600

    @Volatile
    var browser: NativeCefBrowser? = null

    val clientStruct: cef_client_t = allocZeroed()
    val renderStruct: cef_render_handler_t = allocZeroed()
    val lifeSpanStruct: cef_life_span_handler_t = allocZeroed()
    val displayStruct: cef_display_handler_t = allocZeroed()
    val loadStruct: cef_load_handler_t = allocZeroed()

    init {
        initBase(clientStruct.ptr.reinterpret(), sizeOf<cef_client_t>())
        clientStruct.get_display_handler = staticCFunction(::clientGetDisplayHandlerCallback)
        clientStruct.get_life_span_handler = staticCFunction(::clientGetLifeSpanHandlerCallback)
        clientStruct.get_load_handler = staticCFunction(::clientGetLoadHandlerCallback)
        clientStruct.get_render_handler = staticCFunction(::clientGetRenderHandlerCallback)

        initBase(renderStruct.ptr.reinterpret(), sizeOf<cef_render_handler_t>())
        renderStruct.get_view_rect = staticCFunction(::renderGetViewRectCallback)
        renderStruct.get_screen_point = staticCFunction(::renderGetScreenPointCallback)
        renderStruct.get_screen_info = staticCFunction(::renderGetScreenInfoCallback)
        renderStruct.on_paint = staticCFunction(::renderOnPaintCallback)

        initBase(lifeSpanStruct.ptr.reinterpret(), sizeOf<cef_life_span_handler_t>())
        lifeSpanStruct.on_before_popup = staticCFunction(::lifeBeforePopupCallback)
        lifeSpanStruct.on_after_created = staticCFunction(::lifeAfterCreatedCallback)
        lifeSpanStruct.do_close = staticCFunction(::lifeDoCloseCallback)
        lifeSpanStruct.on_before_close = staticCFunction(::lifeBeforeCloseCallback)

        initBase(displayStruct.ptr.reinterpret(), sizeOf<cef_display_handler_t>())
        displayStruct.on_address_change = staticCFunction(::displayAddressChangeCallback)
        displayStruct.on_title_change = staticCFunction(::displayTitleChangeCallback)
        displayStruct.on_fullscreen_mode_change = staticCFunction(::displayFullscreenModeChangeCallback)
        displayStruct.on_console_message = staticCFunction(::displayConsoleMessageCallback)

        initBase(loadStruct.ptr.reinterpret(), sizeOf<cef_load_handler_t>())
        loadStruct.on_loading_state_change = staticCFunction(::loadStateChangeCallback)
        loadStruct.on_load_start = staticCFunction(::loadStartCallback)
        loadStruct.on_load_end = staticCFunction(::loadEndCallback)
        loadStruct.on_load_error = staticCFunction(::loadErrorCallback)

        nativeRetainedAdd(this)
        registerNativeClient(
            this,
            clientStruct.ptr,
            renderStruct.ptr,
            lifeSpanStruct.ptr,
            displayStruct.ptr,
            loadStruct.ptr,
        )
    }

    fun browserOrBorrowed(browserPtr: CPointer<cef_browser_t>?): NativeCefBrowser? {
        browser?.let { return it }
        if (browserPtr == null) return null
        return NativeCefBrowser(browserPtr, state = this, owned = false, createHost = false)
    }

    fun onBrowserClosed(browser: NativeCefBrowser) {
        if (this.browser === browser) this.browser = null
        unregisterNativeClient(this)
    }
}

private fun clientGetDisplayHandlerCallback(self: CPointer<cef_client_t>?): CPointer<cef_display_handler_t>? =
    lookupNativeClient(self)?.displayStruct?.ptr

private fun clientGetLifeSpanHandlerCallback(self: CPointer<cef_client_t>?): CPointer<cef_life_span_handler_t>? =
    lookupNativeClient(self)?.lifeSpanStruct?.ptr

private fun clientGetLoadHandlerCallback(self: CPointer<cef_client_t>?): CPointer<cef_load_handler_t>? =
    lookupNativeClient(self)?.loadStruct?.ptr

private fun clientGetRenderHandlerCallback(self: CPointer<cef_client_t>?): CPointer<cef_render_handler_t>? =
    lookupNativeClient(self)?.renderStruct?.ptr

// --- Render handler --------------------------------------------------------

private fun renderGetViewRectCallback(
    self: CPointer<cef_render_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    rect: CPointer<cef_rect_t>?,
) = nativeCallback("getViewRect") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val target = rect ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser)
    val value = try {
        if (browserObject != null) state.client.getViewRect(browserObject) else null
    } catch (error: Throwable) {
        nativeCallbackFailure("getViewRect", error)
        null
    } ?: CefRect(0, 0, state.viewWidth, state.viewHeight)
    target.pointed.x = value.x
    target.pointed.y = value.y
    target.pointed.width = value.width
    target.pointed.height = value.height
}

private fun renderGetScreenPointCallback(
    self: CPointer<cef_render_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    viewX: Int,
    viewY: Int,
    screenX: CPointer<IntVar>?,
    screenY: CPointer<IntVar>?,
): Int = nativeCallbackInt("getScreenPoint", 0) {
    if (screenX == null || screenY == null) return@nativeCallbackInt 0
    screenX.pointed.value = viewX
    screenY.pointed.value = viewY
    1
}

private fun writeScreenInfo(
    state: NativeClientState,
    info: CPointer<cef_screen_info_t>,
    browser: NativeCefBrowser?,
) {
    val rect = (if (browser != null) state.client.getViewRect(browser) else null)
        ?: CefRect(0, 0, state.viewWidth, state.viewHeight)
    val screenInfo = (if (browser != null) state.client.getScreenInfo(browser) else null)
        ?: CefScreenInfo(
            deviceScaleFactor = 1f,
            depth = 32,
            depthPerComponent = 8,
            isMonochrome = false,
            rect = rect,
            availableRect = rect,
        )
    val target = info.pointed
    target.size = sizeOf<cef_screen_info_t>().toULong()
    target.device_scale_factor = screenInfo.deviceScaleFactor
    target.depth = screenInfo.depth
    target.depth_per_component = screenInfo.depthPerComponent
    target.is_monochrome = if (screenInfo.isMonochrome) 1 else 0
    target.rect.x = screenInfo.rect.x
    target.rect.y = screenInfo.rect.y
    target.rect.width = screenInfo.rect.width
    target.rect.height = screenInfo.rect.height
    target.available_rect.x = screenInfo.availableRect.x
    target.available_rect.y = screenInfo.availableRect.y
    target.available_rect.width = screenInfo.availableRect.width
    target.available_rect.height = screenInfo.availableRect.height
}

private fun renderGetScreenInfoCallback(
    self: CPointer<cef_render_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    info: CPointer<cef_screen_info_t>?,
): Int = nativeCallbackInt("getScreenInfo", 0) {
    val state = lookupNativeClient(self) ?: return@nativeCallbackInt 0
    val target = info ?: return@nativeCallbackInt 0
    writeScreenInfo(state, target, state.browserOrBorrowed(browser))
    1
}

private fun renderOnPaintCallback(
    self: CPointer<cef_render_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    type: UInt,
    dirtyRectsCount: ULong,
    dirtyRects: CPointer<cef_rect_t>?,
    buffer: COpaquePointer?,
    width: Int,
    height: Int,
) = nativeCallback("onPaint") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val bufferPtr = buffer ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    val count = dirtyRectsCount.toLong().coerceIn(0L, 4096L).toInt()
    val rects = ArrayList<CefRect>(count)
    if (dirtyRects != null) {
        for (index in 0 until count) {
            val rect = dirtyRects[index]
            rects.add(CefRect(rect.x, rect.y, rect.width, rect.height))
        }
    }
    val paintType = if (type == 1u) CefPaintElementType.Popup else CefPaintElementType.View
    state.client.onPaint(browserObject, paintType, rects, NativePaintBuffer(bufferPtr, width, height))
}

// --- Life span handler -----------------------------------------------------

private fun lifeBeforePopupCallback(
    self: CPointer<cef_life_span_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    frame: CPointer<cef_frame_t>?,
    popupId: Int,
    targetUrl: CPointer<cef_string_t>?,
    targetFrameName: CPointer<cef_string_t>?,
    targetDisposition: cef_window_open_disposition_t,
    userGesture: Int,
    popupFeatures: CPointer<cef_popup_features_t>?,
    windowInfo: CPointer<cef_window_info_t>?,
    client: CPointer<CPointerVar<cef_client_t>>?,
    settings: CPointer<cef_browser_settings_t>?,
    extraInfo: CPointer<CPointerVar<cef_dictionary_value_t>>?,
    noJavascriptAccess: CPointer<IntVar>?,
): Int = nativeCallbackInt("onBeforePopup", 1) {
    val state = lookupNativeClient(self) ?: return@nativeCallbackInt 1
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallbackInt 1
    state.client.onBeforePopup(
        browserObject,
        frame?.let { NativeCefFrame(it, owned = false) },
        readCefString(targetUrl),
        readCefString(targetFrameName),
        userGesture != 0,
    )
    // Popup browsers share this single-browser client state and cannot be
    // hosted by off-screen views; always cancel.
    1
}

private fun lifeAfterCreatedCallback(
    self: CPointer<cef_life_span_handler_t>?,
    browser: CPointer<cef_browser_t>?,
) = nativeCallback("onAfterCreated") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserPtr = browser ?: return@nativeCallback
    val created = NativeCefBrowser(browserPtr, state = state, owned = true, createHost = true)
    state.browser = created
    state.client.onAfterCreated(created)
}

private fun lifeDoCloseCallback(
    self: CPointer<cef_life_span_handler_t>?,
    browser: CPointer<cef_browser_t>?,
): Int = nativeCallbackInt("doClose", 0) {
    val state = lookupNativeClient(self) ?: return@nativeCallbackInt 0
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallbackInt 0
    if (state.client.doClose(browserObject)) 1 else 0
}

private fun lifeBeforeCloseCallback(
    self: CPointer<cef_life_span_handler_t>?,
    browser: CPointer<cef_browser_t>?,
) = nativeCallback("onBeforeClose") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browser ?: state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onBeforeClose(browserObject)
    state.onBrowserClosed(browserObject)
    browserObject.markClosed()
}

// --- Display handler -------------------------------------------------------

private fun displayAddressChangeCallback(
    self: CPointer<cef_display_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    frame: CPointer<cef_frame_t>?,
    url: CPointer<cef_string_t>?,
) = nativeCallback("onAddressChange") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onAddressChange(
        browserObject,
        frame?.let { NativeCefFrame(it, owned = false) },
        readCefString(url),
    )
}

private fun displayTitleChangeCallback(
    self: CPointer<cef_display_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    title: CPointer<cef_string_t>?,
) = nativeCallback("onTitleChange") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onTitleChange(browserObject, readCefString(title))
}

private fun displayFullscreenModeChangeCallback(
    self: CPointer<cef_display_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    fullscreen: Int,
) = nativeCallback("onFullscreenModeChange") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onFullscreenModeChange(browserObject, fullscreen != 0)
}

private fun displayConsoleMessageCallback(
    self: CPointer<cef_display_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    level: cef_log_severity_t,
    message: CPointer<cef_string_t>?,
    source: CPointer<cef_string_t>?,
    line: Int,
): Int = nativeCallbackInt("onConsoleMessage", 0) {
    val state = lookupNativeClient(self) ?: return@nativeCallbackInt 0
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallbackInt 0
    state.client.onConsoleMessage(
        browserObject,
        level.toInt(),
        readCefString(message),
        readCefString(source),
        line,
    )
    0
}

// --- Load handler ----------------------------------------------------------

private fun loadStateChangeCallback(
    self: CPointer<cef_load_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    isLoading: Int,
    canGoBack: Int,
    canGoForward: Int,
) = nativeCallback("onLoadingStateChange") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onLoadingStateChange(browserObject, isLoading != 0, canGoBack != 0, canGoForward != 0)
}

private fun loadStartCallback(
    self: CPointer<cef_load_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    frame: CPointer<cef_frame_t>?,
    transitionType: cef_transition_type_t,
) = nativeCallback("onLoadStart") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    val frameObject = frame?.let { NativeCefFrame(it, owned = false) }
    state.client.onLoadStart(browserObject, frameObject, frameObject?.url ?: "")
}

private fun loadEndCallback(
    self: CPointer<cef_load_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    frame: CPointer<cef_frame_t>?,
    httpStatusCode: Int,
) = nativeCallback("onLoadEnd") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onLoadEnd(
        browserObject,
        frame?.let { NativeCefFrame(it, owned = false) },
        httpStatusCode,
    )
}

private fun loadErrorCallback(
    self: CPointer<cef_load_handler_t>?,
    browser: CPointer<cef_browser_t>?,
    frame: CPointer<cef_frame_t>?,
    errorCode: cef_errorcode_t,
    errorText: CPointer<cef_string_t>?,
    failedUrl: CPointer<cef_string_t>?,
) = nativeCallback("onLoadError") {
    val state = lookupNativeClient(self) ?: return@nativeCallback
    val browserObject = state.browserOrBorrowed(browser) ?: return@nativeCallback
    state.client.onLoadError(
        browserObject,
        frame?.let { NativeCefFrame(it, owned = false) },
        errorCode.toInt(),
        readCefString(errorText),
        readCefString(failedUrl),
    )
}
