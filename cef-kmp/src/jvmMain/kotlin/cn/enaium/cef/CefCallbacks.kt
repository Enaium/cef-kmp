package cn.enaium.cef

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Memory
import com.sun.jna.Pointer
import java.util.concurrent.ConcurrentHashMap

// ---------------------------------------------------------------------------
// JNA callback interfaces. Parameter types follow the C ABI: C int -> Int,
// size_t/int64_t -> Long, pointers -> Pointer?, double -> Double.
// ---------------------------------------------------------------------------

internal fun interface CefBaseAddRefFn : Callback {
    fun invoke(self: Pointer?)
}

internal fun interface CefBaseReleaseFn : Callback {
    fun invoke(self: Pointer?): Int
}

internal fun interface CefBaseHasOneRefFn : Callback {
    fun invoke(self: Pointer?): Int
}

internal fun interface CefBaseHasAtLeastOneRefFn : Callback {
    fun invoke(self: Pointer?): Int
}

internal fun interface CefGetHandlerFn : Callback {
    fun invoke(self: Pointer?): Pointer?
}

internal fun interface CefAppBeforeCommandLineFn : Callback {
    fun invoke(self: Pointer?, processType: Pointer?, commandLine: Pointer?)
}

internal fun interface CefBphContextInitializedFn : Callback {
    fun invoke(self: Pointer?)
}

internal fun interface CefBphBeforeChildLaunchFn : Callback {
    fun invoke(self: Pointer?, commandLine: Pointer?)
}

internal fun interface CefBphScheduleFn : Callback {
    fun invoke(self: Pointer?, delayMs: Long)
}

internal fun interface CefRenderGetViewRectFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, rect: Pointer?)
}

internal fun interface CefRenderGetScreenPointFn : Callback {
    fun invoke(
        self: Pointer?,
        browser: Pointer?,
        viewX: Int,
        viewY: Int,
        screenX: Pointer?,
        screenY: Pointer?,
    ): Int
}

internal fun interface CefRenderGetScreenInfoFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, info: Pointer?): Int
}

internal fun interface CefRenderOnPaintFn : Callback {
    fun invoke(
        self: Pointer?,
        browser: Pointer?,
        type: Int,
        dirtyRectsCount: Long,
        dirtyRects: Pointer?,
        buffer: Pointer?,
        width: Int,
        height: Int,
    )
}

internal fun interface CefLifeBeforePopupFn : Callback {
    fun invoke(
        self: Pointer?,
        browser: Pointer?,
        frame: Pointer?,
        popupId: Int,
        targetUrl: Pointer?,
        targetFrameName: Pointer?,
        targetDisposition: Int,
        userGesture: Int,
        popupFeatures: Pointer?,
        windowInfo: Pointer?,
        client: Pointer?,
        settings: Pointer?,
        extraInfo: Pointer?,
        noJavascriptAccess: Pointer?,
    ): Int
}

internal fun interface CefLifeAfterCreatedFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?)
}

internal fun interface CefLifeDoCloseFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?): Int
}

internal fun interface CefLifeBeforeCloseFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?)
}

internal fun interface CefDisplayAddressChangeFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, frame: Pointer?, url: Pointer?)
}

internal fun interface CefDisplayTitleChangeFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, title: Pointer?)
}

internal fun interface CefDisplayFullscreenFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, fullscreen: Int)
}

internal fun interface CefDisplayConsoleMessageFn : Callback {
    fun invoke(
        self: Pointer?,
        browser: Pointer?,
        level: Int,
        message: Pointer?,
        source: Pointer?,
        line: Int,
    ): Int
}

internal fun interface CefLoadStateChangeFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, isLoading: Int, canGoBack: Int, canGoForward: Int)
}

internal fun interface CefLoadStartFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, frame: Pointer?, transitionType: Int)
}

internal fun interface CefLoadEndFn : Callback {
    fun invoke(self: Pointer?, browser: Pointer?, frame: Pointer?, httpStatusCode: Int)
}

internal fun interface CefLoadErrorFn : Callback {
    fun invoke(
        self: Pointer?,
        browser: Pointer?,
        frame: Pointer?,
        errorCode: Int,
        errorText: Pointer?,
        failedUrl: Pointer?,
    )
}

/** Global registry that maps CEF handler struct addresses to Kotlin state. */
internal object JvmCefRegistry {
    private val baseAddRef = CefBaseAddRefFn { }
    private val baseRelease = CefBaseReleaseFn { 0 }
    private val baseHasOneRef = CefBaseHasOneRefFn { 0 }
    private val baseHasAtLeastOneRef = CefBaseHasAtLeastOneRefFn { 1 }

    private val baseAddRefPtr: Pointer = CallbackReference.getFunctionPointer(baseAddRef)
    private val baseReleasePtr: Pointer = CallbackReference.getFunctionPointer(baseRelease)
    private val baseHasOneRefPtr: Pointer = CallbackReference.getFunctionPointer(baseHasOneRef)
    private val baseHasAtLeastOneRefPtr: Pointer = CallbackReference.getFunctionPointer(baseHasAtLeastOneRef)

    private val handlers = ConcurrentHashMap<Long, JvmClientState>()
    private val apps = ConcurrentHashMap<Long, JvmAppState>()

    // Handler structs and callback trampolines stay alive for the process
    // lifetime: CEF may touch them from internal threads while tearing down a
    // browser, after our own bookkeeping has dropped the active mapping.
    @Suppress("unused")
    private val retained = ArrayList<Any>()

    fun registerClientStruct(address: Long, state: JvmClientState) {
        handlers[address] = state
    }

    fun unregisterClientStruct(address: Long) {
        handlers.remove(address)
    }

    fun clientState(self: Pointer?): JvmClientState? {
        if (self == null) return null
        return handlers[Pointer.nativeValue(self)]
    }

    fun registerAppStruct(address: Long, state: JvmAppState) {
        apps[address] = state
    }

    fun appState(self: Pointer?): JvmAppState? {
        if (self == null) return null
        return apps[Pointer.nativeValue(self)]
    }

    fun retain(value: Any) {
        synchronized(retained) { retained.add(value) }
    }

    fun initHandlerStruct(size: Int, keep: MutableList<Any>, vararg callbackRefs: Any?): Memory {
        val memory = Memory(size.toLong())
        // JNA Memory is malloc-backed and not zeroed: all slots left unset
        // (including optional CEF callbacks) must be NULL.
        memory.clear()
        memory.setLong(0, size.toLong())
        memory.setPointer(CefLayout.BASE_ADD_REF, baseAddRefPtr)
        memory.setPointer(CefLayout.BASE_RELEASE, baseReleasePtr)
        memory.setPointer(CefLayout.BASE_HAS_ONE_REF, baseHasOneRefPtr)
        memory.setPointer(CefLayout.BASE_HAS_AT_LEAST_ONE_REF, baseHasAtLeastOneRefPtr)
        keep.add(memory)
        return memory
    }

    fun putCallback(struct: Memory, index: Int, callback: Callback, keep: MutableList<Any>) {
        keep.add(callback)
        val pointer = CallbackReference.getFunctionPointer(callback)
        struct.setPointer(CefLayout.methodOffset(index), pointer)
    }
}

internal class JvmAppState(val app: CefApp) {
    val appStruct: Memory
    val bphStruct: Memory

    init {
        val keep = ArrayList<Any>()
        appStruct = JvmCefRegistry.initHandlerStruct(CefLayout.APP_SIZE, keep)
        bphStruct = JvmCefRegistry.initHandlerStruct(CefLayout.BPH_SIZE, keep)

        JvmCefRegistry.putCallback(
            appStruct,
            CefLayout.APP_ON_BEFORE_COMMAND_LINE_PROCESSING,
            CefAppBeforeCommandLineFn { self, processType, commandLine ->
                try {
                    val state = JvmCefRegistry.appState(self) ?: return@CefAppBeforeCommandLineFn
                    val commandLinePtr = commandLine ?: return@CefAppBeforeCommandLineFn
                    val parsedCommandLine = JvmCefCommandLine(commandLinePtr)
                    if (hostOs == HostOs.Mac) {
                        // Avoid blocking on the macOS keychain during profile initialization.
                        parsedCommandLine.appendSwitch("use-mock-keychain")
                    }
                    state.app.onBeforeCommandLineProcessing(
                        processType?.let(::readCefString),
                        parsedCommandLine,
                    )
                } catch (t: Throwable) {
                    logCefCallbackError("onBeforeCommandLineProcessing", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            appStruct,
            CefLayout.APP_GET_BROWSER_PROCESS_HANDLER,
            CefGetHandlerFn { self ->
                JvmCefRegistry.appState(self)?.bphStruct as Pointer?
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            bphStruct,
            CefLayout.BPH_ON_CONTEXT_INITIALIZED,
            CefBphContextInitializedFn { self ->
                try {
                    JvmCefRegistry.appState(self)?.app?.onContextInitialized()
                } catch (t: Throwable) {
                    logCefCallbackError("onContextInitialized", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            bphStruct,
            CefLayout.BPH_ON_BEFORE_CHILD_PROCESS_LAUNCH,
            CefBphBeforeChildLaunchFn { self, commandLine ->
                try {
                    val state = JvmCefRegistry.appState(self) ?: return@CefBphBeforeChildLaunchFn
                    val commandLinePtr = commandLine ?: return@CefBphBeforeChildLaunchFn
                    state.app.onBeforeChildProcessLaunch(JvmCefCommandLine(commandLinePtr))
                } catch (t: Throwable) {
                    logCefCallbackError("onBeforeChildProcessLaunch", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            bphStruct,
            CefLayout.BPH_ON_SCHEDULE_MESSAGE_PUMP_WORK,
            CefBphScheduleFn { self, delayMs ->
                try {
                    JvmCefRegistry.appState(self)?.app?.onScheduleMessagePumpWork(delayMs)
                } catch (t: Throwable) {
                    logCefCallbackError("onScheduleMessagePumpWork", t)
                }
            },
            keep,
        )

        JvmCefRegistry.registerAppStruct(Pointer.nativeValue(appStruct), this)
        JvmCefRegistry.registerAppStruct(Pointer.nativeValue(bphStruct), this)
        JvmCefRegistry.retain(keep)
    }
}

internal class JvmClientState(
    val client: CefClient,
    initialBounds: CefRect,
) {
    @Volatile
    var viewWidth: Int = if (initialBounds.width > 0) initialBounds.width else 800

    @Volatile
    var viewHeight: Int = if (initialBounds.height > 0) initialBounds.height else 600

    @Volatile
    var browser: JvmCefBrowser? = null

    val clientStruct: Memory
    val renderStruct: Memory
    val lifeSpanStruct: Memory
    val displayStruct: Memory
    val loadStruct: Memory

    private val keep = ArrayList<Any>()

    init {
        clientStruct = JvmCefRegistry.initHandlerStruct(CefLayout.CLIENT_SIZE, keep)
        renderStruct = JvmCefRegistry.initHandlerStruct(CefLayout.RENDER_SIZE, keep)
        lifeSpanStruct = JvmCefRegistry.initHandlerStruct(CefLayout.LIFE_SIZE, keep)
        displayStruct = JvmCefRegistry.initHandlerStruct(CefLayout.DISPLAY_SIZE, keep)
        loadStruct = JvmCefRegistry.initHandlerStruct(CefLayout.LOAD_SIZE, keep)

        installClientCallbacks()
        installRenderCallbacks()
        installLifeSpanCallbacks()
        installDisplayCallbacks()
        installLoadCallbacks()

        for (struct in listOf(clientStruct, renderStruct, lifeSpanStruct, displayStruct, loadStruct)) {
            JvmCefRegistry.registerClientStruct(Pointer.nativeValue(struct), this)
        }
        JvmCefRegistry.retain(keep)
    }

    /** Returns the live browser wrapper, or a borrowed wrapper for early callbacks. */
    fun browserOrBorrowed(browserPtr: Pointer?): JvmCefBrowser? {
        browser?.let { return it }
        if (browserPtr == null) return null
        return JvmCefBrowser(browserPtr, state = this, owned = false, createHost = false)
    }

    fun onBrowserClosed(browser: JvmCefBrowser) {
        if (this.browser === browser) this.browser = null
        JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(clientStruct))
        JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(renderStruct))
        JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(lifeSpanStruct))
        JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(displayStruct))
        JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(loadStruct))
    }

    private fun installClientCallbacks() {
        JvmCefRegistry.putCallback(
            clientStruct,
            CefLayout.CLIENT_GET_DISPLAY_HANDLER,
            CefGetHandlerFn { self -> JvmCefRegistry.clientState(self)?.displayStruct as Pointer? },
            keep,
        )
        JvmCefRegistry.putCallback(
            clientStruct,
            CefLayout.CLIENT_GET_LIFE_SPAN_HANDLER,
            CefGetHandlerFn { self -> JvmCefRegistry.clientState(self)?.lifeSpanStruct as Pointer? },
            keep,
        )
        JvmCefRegistry.putCallback(
            clientStruct,
            CefLayout.CLIENT_GET_LOAD_HANDLER,
            CefGetHandlerFn { self -> JvmCefRegistry.clientState(self)?.loadStruct as Pointer? },
            keep,
        )
        JvmCefRegistry.putCallback(
            clientStruct,
            CefLayout.CLIENT_GET_RENDER_HANDLER,
            CefGetHandlerFn { self -> JvmCefRegistry.clientState(self)?.renderStruct as Pointer? },
            keep,
        )
    }

    private fun installRenderCallbacks() {
        JvmCefRegistry.putCallback(
            renderStruct,
            CefLayout.RENDER_GET_VIEW_RECT,
            CefRenderGetViewRectFn { self, browserPtr, rectPtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefRenderGetViewRectFn
                    val rectPtrValue = rectPtr ?: return@CefRenderGetViewRectFn
                    val browser = state.browserOrBorrowed(browserPtr)
                    val rect = if (browser != null) {
                        state.client.getViewRect(browser)
                    } else {
                        null
                    } ?: CefRect(0, 0, state.viewWidth, state.viewHeight)
                    rectPtrValue.putRect(0, rect)
                } catch (t: Throwable) {
                    logCefCallbackError("getViewRect", t)
                    rectPtr?.putRect(0, CefRect(0, 0, viewWidth, viewHeight))
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            renderStruct,
            CefLayout.RENDER_GET_SCREEN_POINT,
            CefRenderGetScreenPointFn { self, _, viewX, viewY, screenX, screenY ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefRenderGetScreenPointFn 0
                    // Identity mapping: the component overlays the view at the
                    // window origin, which is sufficient for OSR hit-testing.
                    screenX?.setInt(0, viewX)
                    screenY?.setInt(0, viewY)
                    if (screenX != null && screenY != null) 1 else 0
                } catch (t: Throwable) {
                    logCefCallbackError("getScreenPoint", t)
                    0
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            renderStruct,
            CefLayout.RENDER_GET_SCREEN_INFO,
            CefRenderGetScreenInfoFn { self, browserPtr, infoPtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefRenderGetScreenInfoFn 0
                    val info = infoPtr ?: return@CefRenderGetScreenInfoFn 0
                    state.writeScreenInfo(info, state.browserOrBorrowed(browserPtr))
                    1
                } catch (t: Throwable) {
                    logCefCallbackError("getScreenInfo", t)
                    0
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            renderStruct,
            CefLayout.RENDER_ON_PAINT,
            CefRenderOnPaintFn { self, browserPtr, type, dirtyCount, dirtyRectsPtr, bufferPtr, width, height ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefRenderOnPaintFn
                    val buffer = bufferPtr ?: return@CefRenderOnPaintFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefRenderOnPaintFn
                    val count = dirtyCount.coerceAtMost(4096L).toInt()
                    val rects = ArrayList<CefRect>(count)
                    for (i in 0 until count) {
                        val offset = i.toLong() * 16L
                        rects.add(CefRect(
                            x = dirtyRectsPtr?.getInt(offset + 0) ?: 0,
                            y = dirtyRectsPtr?.getInt(offset + 4) ?: 0,
                            width = dirtyRectsPtr?.getInt(offset + 8) ?: 0,
                            height = dirtyRectsPtr?.getInt(offset + 12) ?: 0,
                        ))
                    }
                    val paintType = when (type) {
                        1 -> CefPaintElementType.Popup
                        else -> CefPaintElementType.View
                    }
                    state.client.onPaint(
                        browser,
                        paintType,
                        rects,
                        JnaPaintBuffer(buffer, width, height),
                    )
                } catch (t: Throwable) {
                    logCefCallbackError("onPaint", t)
                }
            },
            keep,
        )
    }

    internal fun writeScreenInfo(info: Pointer, currentBrowser: JvmCefBrowser?) {
        val rect = (if (currentBrowser != null) client.getViewRect(currentBrowser) else null)
            ?: CefRect(0, 0, viewWidth, viewHeight)
        val screenInfo = (if (currentBrowser != null) client.getScreenInfo(currentBrowser) else null)
            ?: CefScreenInfo(
                deviceScaleFactor = 1f,
                depth = 32,
                depthPerComponent = 8,
                isMonochrome = false,
                rect = rect,
                availableRect = rect,
            )
        info.setLong(0, CefLayout.SCREEN_INFO_SIZE.toLong())
        info.setFloat(CefLayout.SCREEN_INFO_DSF, screenInfo.deviceScaleFactor)
        info.setInt(CefLayout.SCREEN_INFO_DEPTH, screenInfo.depth)
        info.setInt(CefLayout.SCREEN_INFO_DEPTH_PER_COMPONENT, screenInfo.depthPerComponent)
        info.setInt(CefLayout.SCREEN_INFO_MONOCHROME, if (screenInfo.isMonochrome) 1 else 0)
        info.putRect(CefLayout.SCREEN_INFO_RECT, screenInfo.rect)
        info.putRect(CefLayout.SCREEN_INFO_AVAILABLE_RECT, screenInfo.availableRect)
    }

    private fun installLifeSpanCallbacks() {
        JvmCefRegistry.putCallback(
            lifeSpanStruct,
            CefLayout.LIFE_ON_BEFORE_POPUP,
            CefLifeBeforePopupFn { self, browserPtr, framePtr, _, targetUrl, targetFrameName, _, userGesture, _, _, _, _, _, _ ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLifeBeforePopupFn 1
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefLifeBeforePopupFn 1
                    val frame = framePtr?.let { JvmCefFrame(it, owned = false) }
                    state.client.onBeforePopup(
                        browser,
                        frame,
                        readCefString(targetUrl),
                        readCefString(targetFrameName),
                        userGesture != 0,
                    )
                } catch (t: Throwable) {
                    logCefCallbackError("onBeforePopup", t)
                }
                // Popup browsers share this single-browser client state and
                // cannot be hosted by off-screen views; always cancel.
                1
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            lifeSpanStruct,
            CefLayout.LIFE_ON_AFTER_CREATED,
            CefLifeAfterCreatedFn { self, browserPtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLifeAfterCreatedFn
                    if (browserPtr == null) return@CefLifeAfterCreatedFn
                    val browser = JvmCefBrowser(browserPtr, state = state, owned = true, createHost = true)
                    state.browser = browser
                    state.client.onAfterCreated(browser)
                } catch (t: Throwable) {
                    logCefCallbackError("onAfterCreated", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            lifeSpanStruct,
            CefLayout.LIFE_DO_CLOSE,
            CefLifeDoCloseFn { self, browserPtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLifeDoCloseFn 0
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefLifeDoCloseFn 0
                    if (state.client.doClose(browser)) 1 else 0
                } catch (t: Throwable) {
                    logCefCallbackError("doClose", t)
                    0
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            lifeSpanStruct,
            CefLayout.LIFE_ON_BEFORE_CLOSE,
            CefLifeBeforeCloseFn { self, browserPtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLifeBeforeCloseFn
                    val browser = state.browser ?: state.browserOrBorrowed(browserPtr) ?: return@CefLifeBeforeCloseFn
                    state.client.onBeforeClose(browser)
                    state.onBrowserClosed(browser)
                    browser.markClosed()
                } catch (t: Throwable) {
                    logCefCallbackError("onBeforeClose", t)
                }
            },
            keep,
        )
    }

    private fun installDisplayCallbacks() {
        JvmCefRegistry.putCallback(
            displayStruct,
            CefLayout.DISPLAY_ON_ADDRESS_CHANGE,
            CefDisplayAddressChangeFn { self, browserPtr, framePtr, urlPtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefDisplayAddressChangeFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefDisplayAddressChangeFn
                    state.client.onAddressChange(
                        browser,
                        framePtr?.let { JvmCefFrame(it, owned = false) },
                        readCefString(urlPtr),
                    )
                } catch (t: Throwable) {
                    logCefCallbackError("onAddressChange", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            displayStruct,
            CefLayout.DISPLAY_ON_TITLE_CHANGE,
            CefDisplayTitleChangeFn { self, browserPtr, titlePtr ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefDisplayTitleChangeFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefDisplayTitleChangeFn
                    state.client.onTitleChange(browser, readCefString(titlePtr))
                } catch (t: Throwable) {
                    logCefCallbackError("onTitleChange", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            displayStruct,
            CefLayout.DISPLAY_ON_FULLSCREEN_MODE_CHANGE,
            CefDisplayFullscreenFn { self, browserPtr, fullscreen ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefDisplayFullscreenFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefDisplayFullscreenFn
                    state.client.onFullscreenModeChange(browser, fullscreen != 0)
                } catch (t: Throwable) {
                    logCefCallbackError("onFullscreenModeChange", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            displayStruct,
            CefLayout.DISPLAY_ON_CONSOLE_MESSAGE,
            CefDisplayConsoleMessageFn { self, browserPtr, level, message, source, line ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefDisplayConsoleMessageFn 0
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefDisplayConsoleMessageFn 0
                    state.client.onConsoleMessage(
                        browser,
                        level,
                        readCefString(message),
                        readCefString(source),
                        line,
                    )
                    0
                } catch (t: Throwable) {
                    logCefCallbackError("onConsoleMessage", t)
                    0
                }
            },
            keep,
        )
    }

    private fun installLoadCallbacks() {
        JvmCefRegistry.putCallback(
            loadStruct,
            CefLayout.LOAD_ON_LOADING_STATE_CHANGE,
            CefLoadStateChangeFn { self, browserPtr, isLoading, canGoBack, canGoForward ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLoadStateChangeFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefLoadStateChangeFn
                    state.client.onLoadingStateChange(browser, isLoading != 0, canGoBack != 0, canGoForward != 0)
                } catch (t: Throwable) {
                    logCefCallbackError("onLoadingStateChange", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            loadStruct,
            CefLayout.LOAD_ON_LOAD_START,
            CefLoadStartFn { self, browserPtr, framePtr, _ ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLoadStartFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefLoadStartFn
                    val frame = framePtr?.let { JvmCefFrame(it, owned = false) }
                    state.client.onLoadStart(browser, frame, frame?.url ?: "")
                } catch (t: Throwable) {
                    logCefCallbackError("onLoadStart", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            loadStruct,
            CefLayout.LOAD_ON_LOAD_END,
            CefLoadEndFn { self, browserPtr, framePtr, statusCode ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLoadEndFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefLoadEndFn
                    state.client.onLoadEnd(
                        browser,
                        framePtr?.let { JvmCefFrame(it, owned = false) },
                        statusCode,
                    )
                } catch (t: Throwable) {
                    logCefCallbackError("onLoadEnd", t)
                }
            },
            keep,
        )
        JvmCefRegistry.putCallback(
            loadStruct,
            CefLayout.LOAD_ON_LOAD_ERROR,
            CefLoadErrorFn { self, browserPtr, framePtr, errorCode, errorText, failedUrl ->
                try {
                    val state = JvmCefRegistry.clientState(self) ?: return@CefLoadErrorFn
                    val browser = state.browserOrBorrowed(browserPtr) ?: return@CefLoadErrorFn
                    state.client.onLoadError(
                        browser,
                        framePtr?.let { JvmCefFrame(it, owned = false) },
                        errorCode,
                        readCefString(errorText),
                        readCefString(failedUrl),
                    )
                } catch (t: Throwable) {
                    logCefCallbackError("onLoadError", t)
                }
            },
            keep,
        )
    }
}

internal fun logCefCallbackError(name: String, error: Throwable) {
    System.err.println("[cef-kmp] Exception in CEF callback $name: $error")
    error.printStackTrace()
}
