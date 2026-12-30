package cn.enaium.cef

import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

actual fun cefDefaultDistDir(): String? =
    System.getProperty("cef.dist.dir")?.takeIf { it.isNotBlank() }
        ?: System.getenv("CEF_DIST")?.takeIf { it.isNotBlank() }

private object JvmCefRuntimeState {
    val keepAlive = CopyOnWriteArrayList<Any>()
    @Volatile var appState: JvmAppState? = null
    @Volatile var initialized: Boolean = false
    @Volatile var lastExitCode: Int = 0
    @Volatile var externalPumpActive: Boolean = false
    @Volatile var runLoopTimer: Pointer? = null
    @Volatile var timerCallback: RunLoopTimerCallback? = null
    @Volatile var timerCallbackPtr: Pointer? = null
}

private interface HostLibC : Library {
    fun pthread_main_np(): Int
}

private val hostLibC: HostLibC by lazy { Native.load("c", HostLibC::class.java) }

private fun isHostMainThread(): Boolean =
    hostOs != HostOs.Mac || runCatching { hostLibC.pthread_main_np() != 0 }.getOrDefault(false)

/**
 * Runs [block] on the macOS main application thread through the main
 * CFRunLoop. CEF requires its UI thread (initialize, message-loop work and
 * shutdown) to be the process main thread; JVM UI toolkits run on other
 * threads, so calls are marshalled here when needed.
 */

/**
 * CEF requires its UI thread to be the process main thread on macOS. AWT owns
 * the AppKit main run loop on JVM desktop toolkits; initialize it before
 * scheduling work on the main CFRunLoop so JNA callbacks run on AWT's existing
 * AppKit thread instead of attaching a competing Java thread to macOS main.
 */
private fun prepareMacAwtMainThread() {
    if (hostOs != HostOs.Mac || isHostMainThread()) return
    runCatching {
        val graphicsEnvironment = Class.forName("java.awt.GraphicsEnvironment")
        if (graphicsEnvironment.getMethod("isHeadless").invoke(null) == true) return
        Class.forName("java.awt.Toolkit").getMethod("getDefaultToolkit").invoke(null)
    }
}

private fun runOnMacMainLoop(timeoutMs: Long = 15_000, block: () -> Unit) {
    if (hostOs != HostOs.Mac || isHostMainThread()) {
        block()
        return
    }
    prepareMacAwtMainThread()
    val cf = NativeLibrary.getInstance("CoreFoundation")
    val getMain = cf.getFunction("CFRunLoopGetMain")
    val getTime = cf.getFunction("CFAbsoluteTimeGetCurrent")
    val timerCreate = cf.getFunction("CFRunLoopTimerCreate")
    val addTimer = cf.getFunction("CFRunLoopAddTimer")
    val wakeUp = cf.getFunction("CFRunLoopWakeUp")
    val invalidate = cf.getFunction("CFRunLoopTimerInvalidate")
    val commonModes = cf.getGlobalVariableAddress("kCFRunLoopCommonModes").getPointer(0)
        ?: error("kCFRunLoopCommonModes is unavailable")
    val latch = CountDownLatch(1)
    val error = AtomicReference<Throwable?>(null)
    val executed = AtomicBoolean(false)
    val callback = RunLoopTimerCallback { _, _ ->
        if (executed.compareAndSet(false, true)) {
            try {
                block()
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                latch.countDown()
            }
        }
    }
    JvmCefRuntimeState.keepAlive.add(callback)
    try {
        val callbackPtr = CallbackReference.getFunctionPointer(callback)
        val now = getTime.invokeDouble(emptyArray())
        val timer = timerCreate.invokePointer(
            arrayOf(null, now + 0.001, 0.0, 0L, 0L, callbackPtr, null),
        ) ?: error("CFRunLoopTimerCreate failed")
        val mainLoop = getMain.invokePointer(emptyArray()) ?: error("CFRunLoopGetMain returned null")
        addTimer.invokeVoid(arrayOf(mainLoop, timer, commonModes))
        wakeUp.invokeVoid(arrayOf(mainLoop))
        val completed = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        runCatching { invalidate.invokeVoid(arrayOf(timer)) }
        check(completed) { "Timed out waiting for the macOS main run loop to run CEF work" }
        error.get()?.let { throw it }
    } finally {
        JvmCefRuntimeState.keepAlive.remove(callback)
    }
}

actual object CefRuntime {
    actual val isLoaded: Boolean
        get() = CefNativeLibrary.loaded

    actual val isInitialized: Boolean
        get() = JvmCefRuntimeState.initialized

    actual val loadedDistDir: String?
        get() = CefNativeLibrary.distDir

    actual fun load(distDir: String) {
        CefNativeLibrary.load(distDir)
    }

    actual fun apiHash(): String = CefNativeLibrary.apiHash()

    actual fun executeProcess(args: Array<String>): Int {
        CefNativeLibrary.requireLoaded()
        val mainArgs = buildMainArgs(args, keepAlive = JvmCefRuntimeState.keepAlive)
        return CefNativeLibrary.cefExecuteProcess.invokeInt(arrayOf(mainArgs, null, null))
    }

    actual fun initialize(settings: CefSettings, app: CefApp): Boolean {
        CefNativeLibrary.requireLoaded()
        synchronized(JvmCefRuntimeState) {
            check(!JvmCefRuntimeState.initialized) { "CEF is already initialized" }
            if (hostOs == HostOs.Mac) {
                var result = false
                runOnMacMainLoop { result = initializeInternal(settings, app) }
                return result
            }
            return initializeInternal(settings, app)
        }
    }

    private fun initializeInternal(settings: CefSettings, app: CefApp): Boolean {
        val distDir = CefNativeLibrary.distDir ?: error("CEF distribution is not loaded")
        val effective = resolveEffectiveSettings(settings, distDir)
        val settingsMemory = buildSettingsMemory(effective, distDir)
        val appState = JvmAppState(app)
        val argv0 = runCatching {
            ProcessHandle.current().info().command().orElse(null)
        }.getOrNull() ?: "cef-kmp"
        val mainArgs = buildMainArgs(arrayOf(argv0), keepAlive = JvmCefRuntimeState.keepAlive)
        JvmCefRuntimeState.keepAlive.add(settingsMemory)
        JvmCefRuntimeState.appState = appState
        val ok = CefNativeLibrary.cefInitialize.invokeInt(
            arrayOf(mainArgs, settingsMemory, appState.appStruct, null),
        ) != 0
        JvmCefRuntimeState.initialized = ok
        JvmCefRuntimeState.externalPumpActive = effective.externalMessagePump && !effective.multiThreadedMessageLoop
        JvmCefRuntimeState.lastExitCode = if (ok) 0 else runCatching {
            CefNativeLibrary.cefGetExitCode.invokeInt(emptyArray())
        }.getOrDefault(-1)
        return ok
    }

    actual fun startDedicatedMessageLoop(settings: CefSettings, app: CefApp): Boolean {
        CefNativeLibrary.requireLoaded()
        synchronized(JvmCefRuntimeState) {
            check(!JvmCefRuntimeState.initialized) { "CEF is already initialized" }
            if (hostOs == HostOs.Mac) {
                val forced = settings.copy(multiThreadedMessageLoop = false, externalMessagePump = true)
                var ok = false
                runOnMacMainLoop {
                    ok = try {
                        initializeInternal(forced, app)
                    } catch (t: Throwable) {
                        System.err.println("[cef-kmp] CEF initialization failed: $t")
                        t.printStackTrace()
                        false
                    }
                    if (ok) installMessagePumpOnMain()
                }
                return ok
            }
            // CEF requires CefInitialize on the main application thread. On
            // Windows/Linux the browser process message loop can run on CEF's
            // own thread via multi_threaded_message_loop, so the calling UI
            // thread keeps running the toolkit loop.
            val forced = settings.copy(multiThreadedMessageLoop = true, externalMessagePump = false)
            return try {
                initializeInternal(forced, app)
            } catch (t: Throwable) {
                System.err.println("[cef-kmp] CEF initialization failed: $t")
                t.printStackTrace()
                false
            }
        }
    }

    actual fun getExitCode(): Int = JvmCefRuntimeState.lastExitCode

    actual fun shutdown() {
        if (!JvmCefRuntimeState.initialized) {
            stopMessagePump()
            return
        }
        if (hostOs == HostOs.Mac) {
            runOnMacMainLoop {
                removeMessagePumpOnMain()
                if (JvmCefRuntimeState.initialized) {
                    CefNativeLibrary.cefShutdown.invokeVoid(emptyArray())
                    JvmCefRuntimeState.initialized = false
                    JvmCefRuntimeState.externalPumpActive = false
                }
            }
            return
        }
        stopMessagePump()
        CefNativeLibrary.cefShutdown.invokeVoid(emptyArray())
        JvmCefRuntimeState.initialized = false
        JvmCefRuntimeState.externalPumpActive = false
    }

    actual fun doMessageLoopWork() {
        if (!JvmCefRuntimeState.initialized || !JvmCefRuntimeState.externalPumpActive) return
        if (hostOs == HostOs.Mac && !isHostMainThread()) {
            runOnMacMainLoop {
                if (JvmCefRuntimeState.initialized && JvmCefRuntimeState.externalPumpActive) {
                    CefNativeLibrary.cefDoMessageLoopWork.invokeVoid(emptyArray())
                }
            }
            return
        }
        CefNativeLibrary.cefDoMessageLoopWork.invokeVoid(emptyArray())
    }

    actual fun startMessagePump() {
        if (hostOs != HostOs.Mac) return
        if (!JvmCefRuntimeState.initialized || !JvmCefRuntimeState.externalPumpActive) return
        if (JvmCefRuntimeState.runLoopTimer != null) return
        if (!isHostMainThread()) {
            runOnMacMainLoop { installMessagePumpOnMain() }
        } else {
            installMessagePumpOnMain()
        }
    }

    actual fun stopMessagePump() {
        if (hostOs != HostOs.Mac) return
        if (JvmCefRuntimeState.runLoopTimer == null) return
        if (!isHostMainThread()) {
            runCatching { runOnMacMainLoop { removeMessagePumpOnMain() } }
        } else {
            removeMessagePumpOnMain()
        }
    }

    private fun installMessagePumpOnMain() {
        if (JvmCefRuntimeState.runLoopTimer != null) return
        val cf = NativeLibrary.getInstance("CoreFoundation")
        val getMain = cf.getFunction("CFRunLoopGetMain")
        val getTime = cf.getFunction("CFAbsoluteTimeGetCurrent")
        val timerCreate = cf.getFunction("CFRunLoopTimerCreate")
        val addTimer = cf.getFunction("CFRunLoopAddTimer")
        val commonModes = cf.getGlobalVariableAddress("kCFRunLoopCommonModes").getPointer(0)
            ?: error("kCFRunLoopCommonModes is unavailable")
        val callback = RunLoopTimerCallback { _, _ ->
            try {
                CefNativeLibrary.cefDoMessageLoopWork.invokeVoid(emptyArray())
            } catch (t: Throwable) {
                System.err.println("[cef-kmp] CEF message pump failed: $t")
                t.printStackTrace()
            }
        }
        val callbackPtr = CallbackReference.getFunctionPointer(callback)
        JvmCefRuntimeState.timerCallback = callback
        JvmCefRuntimeState.timerCallbackPtr = callbackPtr
        val now = getTime.invokeDouble(emptyArray())
        val timer = timerCreate.invokePointer(
            arrayOf(null, now, 0.01, 0L, 0L, callbackPtr, null),
        ) ?: error("CFRunLoopTimerCreate failed")
        val mainLoop = getMain.invokePointer(emptyArray()) ?: error("CFRunLoopGetMain returned null")
        addTimer.invokeVoid(arrayOf(mainLoop, timer, commonModes))
        JvmCefRuntimeState.runLoopTimer = timer
    }

    private fun removeMessagePumpOnMain() {
        val timer = JvmCefRuntimeState.runLoopTimer ?: return
        JvmCefRuntimeState.runLoopTimer = null
        JvmCefRuntimeState.timerCallback = null
        JvmCefRuntimeState.timerCallbackPtr = null
        runCatching {
            NativeLibrary.getInstance("CoreFoundation")
                .getFunction("CFRunLoopTimerInvalidate")
                .invokeVoid(arrayOf(timer))
        }
    }
}

actual object CefBrowsers {
    actual fun createBrowser(
        windowInfo: CefWindowInfo,
        client: CefClient,
        url: String,
        settings: CefBrowserSettings,
    ): Boolean {
        CefNativeLibrary.requireLoaded()
        check(JvmCefRuntimeState.initialized) {
            "CefRuntime.initialize must be called before creating browsers"
        }
        val keep = ArrayList<Memory>()
        val state = JvmClientState(client, windowInfo.bounds)
        val windowInfoMem = buildWindowInfoMemory(windowInfo, keep)
        val browserSettingsMem = buildBrowserSettingsMemory(settings, keep)
        val urlMem = buildCefString(url, keep)
        JvmCefRuntimeState.keepAlive.add(keep)
        val created = CefNativeLibrary.cefCreateBrowser.invokeInt(
            arrayOf(windowInfoMem, state.clientStruct, urlMem, browserSettingsMem, null, null),
        )
        if (created == 0) {
            JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(state.clientStruct))
            JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(state.renderStruct))
            JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(state.lifeSpanStruct))
            JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(state.displayStruct))
            JvmCefRegistry.unregisterClientStruct(Pointer.nativeValue(state.loadStruct))
        }
        return created != 0
    }
}

internal data class EffectiveCefSettings(
    val noSandbox: Boolean,
    val browserSubprocessPath: String,
    val frameworkDirPath: String,
    val mainBundlePath: String,
    val multiThreadedMessageLoop: Boolean,
    val externalMessagePump: Boolean,
    val windowlessRenderingEnabled: Boolean,
    val commandLineArgsDisabled: Boolean,
    val cachePath: String,
    val rootCachePath: String,
    val persistSessionCookies: Boolean,
    val userAgent: String,
    val userAgentProduct: String,
    val locale: String,
    val logFile: String,
    val logSeverity: Int,
    val javascriptFlags: String,
    val resourcesDirPath: String,
    val localesDirPath: String,
    val remoteDebuggingPort: Int,
    val backgroundColor: Int,
    val acceptLanguageList: String,
    val disableSignalHandlers: Boolean,
)

internal fun releaseDirectory(distDir: String): File {
    val dist = File(distDir)
    val release = File(dist, "Release")
    return if (release.isDirectory) release else dist
}

internal fun defaultHelperPath(distDir: String): File {
    val name = if (hostOs == HostOs.Windows) "cef_helper.exe" else "cef_helper"
    return File(distDir, name)
}

/**
 * CEF derives its macOS Mach port rendezvous service name from the main
 * bundle identifier. Bare executables (such as `java` started from a terminal)
 * have no usable bundle, which makes bootstrap registration fail and child
 * processes die with "Unknown service name". A minimal `.app` bundle with a
 * stable CFBundleIdentifier passed through `cef_settings_t.main_bundle_path`
 * fixes this without requiring the host application to be packaged.
 */
internal fun macSyntheticBundlePath(): String {
    val bundle = File(File(platformDefaultCacheDir()).parentFile, "cef-kmp-bundle.app")
    val contents = File(bundle, "Contents")
    File(contents, "Resources").mkdirs()
    val info = File(contents, "Info.plist")
    val expected = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
          <key>CFBundleIdentifier</key>
          <string>cn.enaium.cef.kmp</string>
          <key>CFBundleName</key>
          <string>cef-kmp</string>
          <key>CFBundlePackageType</key>
          <string>APPL</string>
        </dict>
        </plist>
    """.trimIndent() + "\n"
    if (!info.isFile || info.readText() != expected) info.writeText(expected)
    return bundle.absolutePath
}

internal fun runningInMacAppBundle(): Boolean {
    val command = runCatching {
        ProcessHandle.current().info().command().orElse("")
    }.getOrNull().orEmpty()
    return command.contains(".app/Contents/MacOS/")
}

internal fun resolveEffectiveSettings(settings: CefSettings, distDir: String): EffectiveCefSettings {
    val isMac = hostOs == HostOs.Mac
    if (isMac && settings.multiThreadedMessageLoop == true) {
        throw IllegalArgumentException(
            "multi_threaded_message_loop is not supported on macOS; use the external message pump instead",
        )
    }
    if (settings.multiThreadedMessageLoop == true && settings.externalMessagePump == true) {
        throw IllegalArgumentException(
            "multiThreadedMessageLoop and externalMessagePump cannot both be enabled",
        )
    }
    val multiThreaded = when {
        settings.multiThreadedMessageLoop != null -> settings.multiThreadedMessageLoop
        settings.externalMessagePump == true -> false
        else -> !isMac
    }
    val externalPump = if (multiThreaded) false else (settings.externalMessagePump ?: true)
    if (!multiThreaded && !externalPump) {
        throw IllegalArgumentException(
            "CEF message loop is disabled (multiThreadedMessageLoop=false and externalMessagePump=false). " +
                "This binding requires either the multi-threaded message loop or the external message pump; " +
                "use CefRuntime.doMessageLoopWork()/startMessagePump()/startDedicatedMessageLoop() with external pumping.",
        )
    }

    val releaseDir = releaseDirectory(distDir)
    val helperPath = settings.browserSubprocessPath.ifEmpty {
        defaultHelperPath(distDir).absolutePath
    }
    if (settings.browserSubprocessPath.isEmpty()) {
        val helper = File(helperPath)
        check(helper.isFile && (hostOs == HostOs.Windows || helper.canExecute())) {
            "CEF helper executable not found at ${helper.absolutePath}. " +
                "Run :cef-kmp:prepareCefHost (or the matching prepareCef<Platform> task) " +
                "to download the CEF distribution and build the helper."
        }
    }
    val frameworkDir = if (hostOs == HostOs.Mac) {
        settings.frameworkDirPath.ifEmpty {
            File(releaseDir, "Chromium Embedded Framework.framework").absolutePath
        }
    } else {
        settings.frameworkDirPath
    }
    val resourcesDir = settings.resourcesDirPath.ifEmpty {
        if (hostOs == HostOs.Mac) "" else releaseDir.absolutePath
    }
    val localesDir = settings.localesDirPath.ifEmpty {
        if (hostOs == HostOs.Mac) "" else File(releaseDir, "locales").absolutePath
    }
    if (hostOs != HostOs.Mac) {
        val icuData = File(releaseDir, "icudtl.dat")
        check(icuData.isFile) {
            "CEF runtime resources are missing: ${icuData.absolutePath}. " +
                "CEF 158 requires icudtl.dat, .pak files and locales beside libcef; " +
                "copy <dist>/Resources/* into <dist>/Release or run :cef-kmp:prepareCefHost."
        }
    }
    val rootCachePath = settings.rootCachePath.ifEmpty {
        if (settings.cachePath.isNotEmpty()) {
            // Leave empty so CEF defaults root_cache_path to cache_path, as
            // documented in cef_types.h.
            ""
        } else {
            platformDefaultCacheDir()
        }
    }
    val mainBundlePath = if (isMac && settings.mainBundlePath.isEmpty() && !runningInMacAppBundle()) {
        macSyntheticBundlePath()
    } else {
        settings.mainBundlePath
    }
    return EffectiveCefSettings(
        noSandbox = settings.noSandbox,
        browserSubprocessPath = helperPath,
        frameworkDirPath = frameworkDir,
        mainBundlePath = mainBundlePath,
        multiThreadedMessageLoop = multiThreaded,
        externalMessagePump = externalPump,
        windowlessRenderingEnabled = settings.windowlessRenderingEnabled,
        commandLineArgsDisabled = settings.commandLineArgsDisabled,
        cachePath = settings.cachePath,
        rootCachePath = rootCachePath,
        persistSessionCookies = settings.persistSessionCookies,
        userAgent = settings.userAgent,
        userAgentProduct = settings.userAgentProduct,
        locale = settings.locale,
        logFile = settings.logFile,
        logSeverity = settings.logSeverity.value,
        javascriptFlags = settings.javascriptFlags,
        resourcesDirPath = resourcesDir,
        localesDirPath = localesDir,
        remoteDebuggingPort = settings.remoteDebuggingPort,
        backgroundColor = settings.backgroundColor,
        acceptLanguageList = settings.acceptLanguageList,
        // The JVM owns the process signal handlers (safepoint polls, implicit
        // null checks on Linux); never let CEF replace them.
        disableSignalHandlers = true,
    )
}

private fun platformDefaultCacheDir(): String {
    val home = System.getProperty("user.home") ?: "."
    val base = when (hostOs) {
        HostOs.Mac -> File(home, "Library/Application Support/cef-kmp")
        HostOs.Windows -> File(System.getenv("LOCALAPPDATA") ?: home, "cef-kmp")
        HostOs.Linux -> File(System.getenv("XDG_CACHE_HOME") ?: File(home, ".cache").path, "cef-kmp")
    }
    val dataDir = File(base, "data")
    dataDir.mkdirs()
    return dataDir.absolutePath
}

private fun buildSettingsMemory(settings: EffectiveCefSettings, distDir: String): Memory {
    val keep = ArrayList<Memory>()
    val memory = Memory(CefLayout.SETTINGS_SIZE.toLong())
    memory.clear()
    memory.setLong(0, CefLayout.SETTINGS_SIZE.toLong())
    memory.setInt(CefLayout.SETTINGS_NO_SANDBOX, if (settings.noSandbox) 1 else 0)
    memory.putCefString(CefLayout.SETTINGS_BROWSER_SUBPROCESS_PATH, settings.browserSubprocessPath, keep)
    memory.putCefString(CefLayout.SETTINGS_FRAMEWORK_DIR_PATH, settings.frameworkDirPath, keep)
    memory.putCefString(CefLayout.SETTINGS_MAIN_BUNDLE_PATH, settings.mainBundlePath, keep)
    memory.setInt(CefLayout.SETTINGS_MULTI_THREADED_MESSAGE_LOOP, if (settings.multiThreadedMessageLoop) 1 else 0)
    memory.setInt(CefLayout.SETTINGS_EXTERNAL_MESSAGE_PUMP, if (settings.externalMessagePump) 1 else 0)
    memory.setInt(CefLayout.SETTINGS_WINDOWLESS_RENDERING_ENABLED, if (settings.windowlessRenderingEnabled) 1 else 0)
    memory.setInt(CefLayout.SETTINGS_COMMAND_LINE_ARGS_DISABLED, if (settings.commandLineArgsDisabled) 1 else 0)
    memory.putCefString(CefLayout.SETTINGS_CACHE_PATH, settings.cachePath, keep)
    memory.putCefString(CefLayout.SETTINGS_ROOT_CACHE_PATH, settings.rootCachePath, keep)
    memory.setInt(CefLayout.SETTINGS_PERSIST_SESSION_COOKIES, if (settings.persistSessionCookies) 1 else 0)
    memory.putCefString(CefLayout.SETTINGS_USER_AGENT, settings.userAgent, keep)
    memory.putCefString(CefLayout.SETTINGS_USER_AGENT_PRODUCT, settings.userAgentProduct, keep)
    memory.putCefString(CefLayout.SETTINGS_LOCALE, settings.locale, keep)
    memory.putCefString(CefLayout.SETTINGS_LOG_FILE, settings.logFile, keep)
    memory.setInt(CefLayout.SETTINGS_LOG_SEVERITY, settings.logSeverity)
    memory.putCefString(CefLayout.SETTINGS_JAVASCRIPT_FLAGS, settings.javascriptFlags, keep)
    memory.putCefString(CefLayout.SETTINGS_RESOURCES_DIR_PATH, settings.resourcesDirPath, keep)
    memory.putCefString(CefLayout.SETTINGS_LOCALES_DIR_PATH, settings.localesDirPath, keep)
    memory.setInt(CefLayout.SETTINGS_REMOTE_DEBUGGING_PORT, settings.remoteDebuggingPort)
    memory.setInt(CefLayout.SETTINGS_BACKGROUND_COLOR, settings.backgroundColor)
    memory.putCefString(CefLayout.SETTINGS_ACCEPT_LANGUAGE_LIST, settings.acceptLanguageList, keep)
    memory.setInt(CefLayout.SETTINGS_DISABLE_SIGNAL_HANDLERS, if (settings.disableSignalHandlers) 1 else 0)
    JvmCefRuntimeState.keepAlive.add(keep)
    return memory
}

private fun buildBrowserSettingsMemory(settings: CefBrowserSettings, keep: MutableList<Memory>): Memory {
    val memory = Memory(CefLayout.BROWSER_SETTINGS_SIZE.toLong())
    memory.clear()
    memory.setLong(0, CefLayout.BROWSER_SETTINGS_SIZE.toLong())
    memory.setInt(CefLayout.BROWSER_SETTINGS_WINDOWLESS_FRAME_RATE, settings.windowlessFrameRate)
    memory.setInt(CefLayout.BROWSER_SETTINGS_DEFAULT_FONT_SIZE, settings.defaultFontSize)
    memory.setInt(CefLayout.BROWSER_SETTINGS_DEFAULT_FIXED_FONT_SIZE, settings.defaultFixedFontSize)
    memory.setInt(CefLayout.BROWSER_SETTINGS_MINIMUM_FONT_SIZE, settings.minimumFontSize)
    memory.setInt(CefLayout.BROWSER_SETTINGS_MINIMUM_LOGICAL_FONT_SIZE, settings.minimumLogicalFontSize)
    memory.putCefString(CefLayout.BROWSER_SETTINGS_DEFAULT_ENCODING, settings.defaultEncoding, keep)
    memory.setInt(CefLayout.BROWSER_SETTINGS_JAVASCRIPT, settings.javascript.value)
    memory.setInt(CefLayout.BROWSER_SETTINGS_BACKGROUND_COLOR, settings.backgroundColor)
    keep.add(memory)
    return memory
}

private fun buildWindowInfoMemory(info: CefWindowInfo, keep: MutableList<Memory>): Memory {
    val memory = Memory(CefLayout.WINDOW_INFO_SIZE.toLong())
    memory.clear()
    memory.setLong(0, CefLayout.WINDOW_INFO_SIZE.toLong())
    memory.putCefString(CefLayout.WINDOW_INFO_WINDOW_NAME, info.windowName, keep)
    memory.putRect(CefLayout.WINDOW_INFO_BOUNDS, info.bounds)
    CefLayout.WINDOW_INFO_HIDDEN?.let { offset ->
        memory.setInt(offset, if (info.hidden) 1 else 0)
    }
    memory.setPointer(CefLayout.WINDOW_INFO_PARENT, Pointer(info.parentView))
    memory.setInt(CefLayout.WINDOW_INFO_WINDOWLESS, if (info.windowlessRenderingEnabled) 1 else 0)
    memory.setInt(CefLayout.WINDOW_INFO_SHARED_TEXTURE, if (info.sharedTextureEnabled) 1 else 0)
    memory.setInt(CefLayout.WINDOW_INFO_EXTERNAL_BEGIN_FRAME, if (info.externalBeginFrameEnabled) 1 else 0)
    memory.setPointer(CefLayout.WINDOW_INFO_VIEW, Pointer(info.view))
    memory.setInt(CefLayout.WINDOW_INFO_RUNTIME_STYLE, info.runtimeStyle)
    keep.add(memory)
    return memory
}

private fun buildMainArgs(args: Array<String>, keepAlive: MutableList<Any>): Memory {
    if (hostOs == HostOs.Windows) {
        val memory = Memory(8)
        memory.clear()
        val instance = runCatching {
            NativeLibrary.getInstance("kernel32")
                .getFunction("GetModuleHandleW")
                .invokePointer(arrayOf<Any?>(null))
        }.getOrNull()
        memory.setPointer(0, instance)
        keepAlive.add(memory)
        return memory
    }
    val memory = Memory(16)
    memory.clear()
    val argv = Memory((args.size + 1).toLong() * 8L)
    val strings = ArrayList<Memory>()
    args.forEachIndexed { index, argument ->
        val bytes = (argument + "\u0000").toByteArray(Charsets.UTF_8)
        val buffer = Memory(bytes.size.toLong())
        buffer.write(0, bytes, 0, bytes.size)
        strings.add(buffer)
        argv.setPointer(index.toLong() * 8L, buffer)
    }
    argv.setPointer(args.size.toLong() * 8L, null)
    memory.setInt(0, args.size)
    memory.setPointer(8, argv)
    keepAlive.add(memory)
    keepAlive.add(argv)
    keepAlive.addAll(strings)
    return memory
}
