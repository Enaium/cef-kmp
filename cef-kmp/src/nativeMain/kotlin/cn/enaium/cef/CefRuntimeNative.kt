@file:OptIn(ExperimentalForeignApi::class)

package cn.enaium.cef

import cn.enaium.cef.capi.*
import kotlinx.cinterop.*
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlin.concurrent.Volatile
import platform.posix.memset

private object NativeCefRuntimeState {
    val lock = reentrantLock()
    @Volatile var loaded = false
    @Volatile var distDir: String? = null
    @Volatile var initialized = false
    @Volatile var exitCode = 0
    @Volatile var externalPumpActive = false
    @Volatile var appState: NativeAppState? = null
}

private fun allocHeapCefString(value: String): CPointer<UShortVar>? {
    if (value.isEmpty()) return null
    val buffer = nativeHeap.allocArray<UShortVar>(value.length + 1)
    for (index in value.indices) buffer[index] = value[index].code.toUShort()
    buffer[value.length] = 0u
    return buffer
}

private fun setHeapCefString(target: cef_string_t, value: String) {
    target.str = allocHeapCefString(value)
    target.length = value.length.convert()
    target.dtor = null
}

private fun CPointer<ByteVar>.putIntAt(offset: Int, value: Int) {
    (this + offset)!!.reinterpret<IntVar>().pointed.value = value
}

private fun CPointer<ByteVar>.putLongAt(offset: Int, value: Long) {
    (this + offset)!!.reinterpret<LongVar>().pointed.value = value
}

private fun MemScope.allocUtf16(value: String): CPointer<UShortVar> {
    val buffer = allocArray<UShortVar>(value.length + 1)
    for (index in value.indices) buffer[index] = value[index].code.toUShort()
    buffer[value.length] = 0u
    return buffer
}

private data class NativeEffectiveSettings(
    val settings: CefSettings,
    val browserSubprocessPath: String,
    val frameworkDirPath: String,
    val mainBundlePath: String,
    val multiThreadedMessageLoop: Boolean,
    val externalMessagePump: Boolean,
    val rootCachePath: String,
    val resourcesDirPath: String,
    val localesDirPath: String,
)

private fun resolveNativeSettings(settings: CefSettings, distDir: String): NativeEffectiveSettings {
    val isMac = nativeOs == NativeOs.Mac
    if (isMac && settings.multiThreadedMessageLoop == true) {
        throw IllegalArgumentException(
            "multi_threaded_message_loop is not supported on macOS; use the external message pump instead",
        )
    }
    if (settings.multiThreadedMessageLoop == true && settings.externalMessagePump == true) {
        throw IllegalArgumentException("multiThreadedMessageLoop and externalMessagePump cannot both be enabled")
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

    val releaseDir = nativeReleaseDir(distDir)
    val helperPath = nativeNormalizePath(settings.browserSubprocessPath.ifEmpty { nativeDefaultHelperPath(distDir) })
    if (settings.browserSubprocessPath.isEmpty()) {
        check(nativeFileExists(helperPath)) {
            "CEF helper executable not found at $helperPath. " +
                "Run :cef-kmp:prepareCefHost (or the matching prepareCef<Platform> task) " +
                "to download the CEF distribution and build the helper."
        }
    }
    val frameworkDir = nativeNormalizePath(if (isMac) {
        settings.frameworkDirPath.ifEmpty { "$releaseDir/Chromium Embedded Framework.framework" }
    } else {
        settings.frameworkDirPath
    })
    val resourcesDir = nativeNormalizePath(settings.resourcesDirPath.ifEmpty {
        if (isMac) "" else releaseDir
    })
    val localesDir = nativeNormalizePath(settings.localesDirPath.ifEmpty {
        if (isMac) "" else "$releaseDir/locales"
    })
    if (!isMac) {
        val icuData = nativeNormalizePath("$releaseDir/icudtl.dat")
        check(nativeFileExists(icuData)) {
            "CEF runtime resources are missing: $icuData. " +
                "CEF 158 requires icudtl.dat, .pak files and locales beside libcef; " +
                "copy <dist>/Resources/* into <dist>/Release or run :cef-kmp:prepareCefHost."
        }
    }
    val rootCachePath = nativeNormalizePath(settings.rootCachePath.ifEmpty {
        if (settings.cachePath.isNotEmpty()) {
            // Leave empty so CEF defaults root_cache_path to cache_path, as
            // documented in cef_types.h.
            ""
        } else {
            nativeDefaultCacheDir()
        }
    })
    val mainBundlePath = nativeNormalizePath(settings.mainBundlePath)
    return NativeEffectiveSettings(
        settings = settings,
        browserSubprocessPath = helperPath,
        frameworkDirPath = frameworkDir,
        mainBundlePath = mainBundlePath,
        multiThreadedMessageLoop = multiThreaded,
        externalMessagePump = externalPump,
        rootCachePath = rootCachePath,
        resourcesDirPath = resourcesDir,
        localesDirPath = localesDir,
    )
}

private fun buildSettingsStruct(effective: NativeEffectiveSettings): cef_settings_t {
    val settings = effective.settings
    val memory = nativeHeap.alloc<cef_settings_t>()
    memset(memory.ptr, 0, sizeOf<cef_settings_t>().toULong())
    memory.size = sizeOf<cef_settings_t>().toULong()
    memory.no_sandbox = if (settings.noSandbox) 1 else 0
    setHeapCefString(memory.browser_subprocess_path, effective.browserSubprocessPath)
    setHeapCefString(memory.framework_dir_path, effective.frameworkDirPath)
    setHeapCefString(memory.main_bundle_path, effective.mainBundlePath)
    memory.multi_threaded_message_loop = if (effective.multiThreadedMessageLoop) 1 else 0
    memory.external_message_pump = if (effective.externalMessagePump) 1 else 0
    memory.windowless_rendering_enabled = if (settings.windowlessRenderingEnabled) 1 else 0
    memory.command_line_args_disabled = if (settings.commandLineArgsDisabled) 1 else 0
    setHeapCefString(memory.cache_path, nativeNormalizePath(settings.cachePath))
    setHeapCefString(memory.root_cache_path, effective.rootCachePath)
    memory.persist_session_cookies = if (settings.persistSessionCookies) 1 else 0
    setHeapCefString(memory.user_agent, settings.userAgent)
    setHeapCefString(memory.user_agent_product, settings.userAgentProduct)
    setHeapCefString(memory.locale, settings.locale)
    setHeapCefString(memory.log_file, nativeNormalizePath(settings.logFile))
    memory.log_severity = settings.logSeverity.value.toUInt()
    setHeapCefString(memory.javascript_flags, settings.javascriptFlags)
    setHeapCefString(memory.resources_dir_path, effective.resourcesDirPath)
    setHeapCefString(memory.locales_dir_path, effective.localesDirPath)
    memory.remote_debugging_port = settings.remoteDebuggingPort
    memory.background_color = settings.backgroundColor.toUInt()
    setHeapCefString(memory.accept_language_list, settings.acceptLanguageList)
    memory.disable_signal_handlers = if (settings.disableSignalHandlers) 1 else 0
    nativeRetainedAdd(memory)
    return memory
}

// Exposed from CefNativeHandlers via a function to keep the retained list private there.
private fun MemScope.buildNativeMainArgs(args: Array<String>): CPointer<cef_main_args_t> {
    if (nativeOs == NativeOs.Windows) {
        val memory = allocArray<ByteVar>(8)
        memset(memory, 0, 8uL)
        val module = cef_kmp_current_module()
        memory.putLongAt(0, module?.rawValue?.toLong() ?: 0L)
        return memory.reinterpret()
    }
    val memory = allocArray<ByteVar>(16)
    memset(memory, 0, 16uL)
    val argv = allocArray<CPointerVar<ByteVar>>(args.size + 1)
    for (index in args.indices) {
        val bytes = args[index].encodeToByteArray()
        val buffer = allocArray<ByteVar>(bytes.size + 1)
        for (byteIndex in bytes.indices) buffer[byteIndex] = bytes[byteIndex]
        buffer[bytes.size] = 0
        argv[index] = buffer
    }
    argv[args.size] = null
    memory.putIntAt(0, args.size)
    memory.putLongAt(8, argv.rawValue.toLong())
    return memory.reinterpret()
}

private fun buildNativeMainArgsHeap(args: Array<String>): CPointer<cef_main_args_t> {
    if (nativeOs == NativeOs.Windows) {
        val memory = nativeHeap.allocArray<ByteVar>(8)
        memset(memory, 0, 8uL)
        val module = cef_kmp_current_module()
        memory.putLongAt(0, module?.rawValue?.toLong() ?: 0L)
        return memory.reinterpret()
    }
    val memory = nativeHeap.allocArray<ByteVar>(16)
    memset(memory, 0, 16uL)
    val argv = nativeHeap.allocArray<CPointerVar<ByteVar>>(args.size + 1)
    for (index in args.indices) {
        val bytes = args[index].encodeToByteArray()
        val buffer = nativeHeap.allocArray<ByteVar>(bytes.size + 1)
        for (byteIndex in bytes.indices) buffer[byteIndex] = bytes[byteIndex]
        buffer[bytes.size] = 0
        argv[index] = buffer
    }
    argv[args.size] = null
    memory.putIntAt(0, args.size)
    memory.putLongAt(8, argv.rawValue.toLong())
    return memory.reinterpret()
}

private fun MemScope.allocWindowInfo(info: CefWindowInfo): CPointer<cef_window_info_t> {
    val size = when (nativeOs) {
        NativeOs.Mac -> 96
        NativeOs.Windows -> 112
        NativeOs.Linux -> 88
    }
    val memory = allocArray<ByteVar>(size)
    memset(memory, 0, size.toULong())
    memory.putLongAt(0, size.toLong())

    val nameOffset = when (nativeOs) {
        NativeOs.Mac -> 8
        NativeOs.Windows -> 16
        NativeOs.Linux -> 8
    }
    if (info.windowName.isNotEmpty()) {
        val name = allocUtf16(info.windowName)
        memory.putLongAt(nameOffset, name.rawValue.toLong())
        memory.putLongAt(nameOffset + 8, info.windowName.length.toLong())
        memory.putLongAt(nameOffset + 16, 0L)
    }

    val boundsOffset = when (nativeOs) {
        NativeOs.Mac -> 32
        NativeOs.Windows -> 44
        NativeOs.Linux -> 32
    }
    memory.putIntAt(boundsOffset, info.bounds.x)
    memory.putIntAt(boundsOffset + 4, info.bounds.y)
    memory.putIntAt(boundsOffset + 8, info.bounds.width)
    memory.putIntAt(boundsOffset + 12, info.bounds.height)

    if (nativeOs == NativeOs.Mac) {
        memory.putIntAt(48, if (info.hidden) 1 else 0)
    }
    val parentOffset = when (nativeOs) {
        NativeOs.Mac -> 56
        NativeOs.Windows -> 64
        NativeOs.Linux -> 48
    }
    memory.putLongAt(parentOffset, info.parentView)

    val windowlessOffset = when (nativeOs) {
        NativeOs.Mac -> 64
        NativeOs.Windows -> 80
        NativeOs.Linux -> 56
    }
    memory.putIntAt(windowlessOffset, if (info.windowlessRenderingEnabled) 1 else 0)
    memory.putIntAt(windowlessOffset + 4, if (info.sharedTextureEnabled) 1 else 0)
    memory.putIntAt(windowlessOffset + 8, if (info.externalBeginFrameEnabled) 1 else 0)

    val viewOffset = when (nativeOs) {
        NativeOs.Mac -> 80
        NativeOs.Windows -> 96
        NativeOs.Linux -> 72
    }
    memory.putLongAt(viewOffset, info.view)

    val runtimeOffset = when (nativeOs) {
        NativeOs.Mac -> 88
        NativeOs.Windows -> 104
        NativeOs.Linux -> 80
    }
    memory.putIntAt(runtimeOffset, info.runtimeStyle)
    return memory.reinterpret()
}

private fun MemScope.allocBrowserSettings(settings: CefBrowserSettings): CPointer<cef_browser_settings_t> {
    val memory = alloc<cef_browser_settings_t>()
    memset(memory.ptr, 0, sizeOf<cef_browser_settings_t>().toULong())
    memory.size = sizeOf<cef_browser_settings_t>().toULong()
    memory.windowless_frame_rate = settings.windowlessFrameRate
    memory.default_font_size = settings.defaultFontSize
    memory.default_fixed_font_size = settings.defaultFixedFontSize
    memory.minimum_font_size = settings.minimumFontSize
    memory.minimum_logical_font_size = settings.minimumLogicalFontSize
    if (settings.defaultEncoding.isNotEmpty()) {
        writeCefString(memory.default_encoding.ptr, settings.defaultEncoding)
    }
    memory.javascript = settings.javascript.value.toUInt()
    memory.background_color = settings.backgroundColor.toUInt()
    return memory.ptr
}

private fun nativeMessagePumpCallback() {
    try {
        cef_kmp_do_message_loop_work()
    } catch (error: Throwable) {
        nativeCallbackFailure("messagePump", error)
    }
}

actual object CefRuntime {
    actual val isLoaded: Boolean
        get() = NativeCefRuntimeState.loaded

    actual val isInitialized: Boolean
        get() = NativeCefRuntimeState.initialized

    actual val loadedDistDir: String?
        get() = NativeCefRuntimeState.distDir

    actual fun load(distDir: String) {
        NativeCefRuntimeState.lock.withLock {
            if (NativeCefRuntimeState.loaded) return
            val libraryPath = nativeLibraryPath(distDir)
            val loaded = cef_kmp_load_library(libraryPath) != 0
            check(loaded) { "Failed to load libcef from $libraryPath" }
            NativeCefRuntimeState.distDir = distDir
            NativeCefRuntimeState.loaded = true
        }
    }

    actual fun apiHash(): String = cef_kmp_api_hash()?.toKString() ?: ""

    actual fun executeProcess(args: Array<String>): Int {
        check(NativeCefRuntimeState.loaded) {
            "CEF has not been loaded. Call CefRuntime.load(distDir) or set CEF_DIST first."
        }
        return memScoped {
            val mainArgs = buildNativeMainArgs(args)
            cef_kmp_execute_process(mainArgs, null, null)
        }
    }

    actual fun initialize(settings: CefSettings, app: CefApp): Boolean {
        check(NativeCefRuntimeState.loaded) {
            "CEF has not been loaded. Call CefRuntime.load(distDir) or set CEF_DIST first."
        }
        if (nativeOs == NativeOs.Mac && cef_kmp_is_main_thread() == 0) {
            throw IllegalStateException("CefRuntime.initialize must be called on the macOS main application thread")
        }
        NativeCefRuntimeState.lock.withLock {
            check(!NativeCefRuntimeState.initialized) { "CEF is already initialized" }
            return initializeInternal(settings, app)
        }
    }

    private fun initializeInternal(settings: CefSettings, app: CefApp): Boolean {
        val distDir = NativeCefRuntimeState.distDir ?: error("CEF distribution is not loaded")
        val effective = resolveNativeSettings(settings, distDir)
        val settingsStruct = buildSettingsStruct(effective)
        val appState = NativeAppState(app)
        val mainArgs = buildNativeMainArgsHeap(arrayOf("cef-kmp"))
        nativeRetainedAdd(mainArgs)
        NativeCefRuntimeState.appState = appState
        val ok = cef_kmp_initialize(mainArgs, settingsStruct.ptr, appState.appStruct.ptr, null) != 0
        NativeCefRuntimeState.initialized = ok
        NativeCefRuntimeState.externalPumpActive = effective.externalMessagePump && !effective.multiThreadedMessageLoop
        NativeCefRuntimeState.exitCode = if (ok) 0 else cef_kmp_get_exit_code()
        return ok
    }

    actual fun startDedicatedMessageLoop(settings: CefSettings, app: CefApp): Boolean {
        check(NativeCefRuntimeState.loaded) {
            "CEF has not been loaded. Call CefRuntime.load(distDir) or set CEF_DIST first."
        }
        if (nativeOs == NativeOs.Mac && cef_kmp_is_main_thread() == 0) {
            throw IllegalStateException(
                "CefRuntime.startDedicatedMessageLoop must be called on the macOS main application thread",
            )
        }
        NativeCefRuntimeState.lock.withLock {
            check(!NativeCefRuntimeState.initialized) { "CEF is already initialized" }
            return if (nativeOs == NativeOs.Mac) {
                // CEF requires CefInitialize and message-loop pumping on the
                // process main application thread on macOS. Initialize on the
                // calling (main) thread and install the main-run-loop pump.
                val forced = settings.copy(multiThreadedMessageLoop = false, externalMessagePump = true)
                val ok = try {
                    initializeInternal(forced, app)
                } catch (error: Throwable) {
                    nativeCallbackFailure("initialize", error)
                    false
                }
                if (ok) startMessagePump()
                ok
            } else {
                // multi_threaded_message_loop is supported on Windows/Linux and
                // runs CEF's loop on a CEF-managed thread; initialization still
                // happens on the calling main thread as required by CEF.
                val forced = settings.copy(multiThreadedMessageLoop = true, externalMessagePump = false)
                try {
                    initializeInternal(forced, app)
                } catch (error: Throwable) {
                    nativeCallbackFailure("initialize", error)
                    false
                }
            }
        }
    }

    actual fun getExitCode(): Int = NativeCefRuntimeState.exitCode

    actual fun shutdown() {
        if (nativeOs == NativeOs.Mac && NativeCefRuntimeState.initialized && cef_kmp_is_main_thread() == 0) {
            throw IllegalStateException("CefRuntime.shutdown must be called on the macOS main application thread")
        }
        if (!NativeCefRuntimeState.initialized) {
            stopMessagePump()
            return
        }
        stopMessagePump()
        cef_kmp_shutdown()
        NativeCefRuntimeState.initialized = false
        NativeCefRuntimeState.externalPumpActive = false
    }

    actual fun doMessageLoopWork() {
        if (!NativeCefRuntimeState.initialized || !NativeCefRuntimeState.externalPumpActive) return
        cef_kmp_do_message_loop_work()
    }

    actual fun startMessagePump() {
        if (nativeOs != NativeOs.Mac) return
        if (!NativeCefRuntimeState.initialized || !NativeCefRuntimeState.externalPumpActive) return
        val started = cef_kmp_mac_start_message_pump(staticCFunction(::nativeMessagePumpCallback)) != 0
        check(started) { "Could not install the macOS CEF message pump timer" }
    }

    actual fun stopMessagePump() {
        if (nativeOs != NativeOs.Mac) return
        cef_kmp_mac_stop_message_pump()
    }
}

actual object CefBrowsers {
    actual fun createBrowser(
        windowInfo: CefWindowInfo,
        client: CefClient,
        url: String,
        settings: CefBrowserSettings,
    ): Boolean {
        check(NativeCefRuntimeState.initialized) {
            "CefRuntime.initialize must be called before creating browsers"
        }
        val state = NativeClientState(client, windowInfo.bounds)
        val created = memScoped {
            val window = allocWindowInfo(windowInfo)
            val browserSettings = allocBrowserSettings(settings)
            val urlString = alloc<cef_string_t>()
            writeCefString(urlString.ptr, url)
            cef_kmp_browser_host_create_browser(window, state.clientStruct.ptr, urlString.ptr, browserSettings)
        }
        if (created == 0) unregisterNativeClient(state)
        return created != 0
    }
}
