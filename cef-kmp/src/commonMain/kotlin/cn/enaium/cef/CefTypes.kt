package cn.enaium.cef

/** The pinned CEF/Chromium release this binding targets. */
object CefVersionInfo {
    const val CEF_VERSION: String = "158.0.7+g8900448+chromium-158.0.8127.108"
    const val CEF_VERSION_MAJOR: Int = 158
    const val CEF_VERSION_MINOR: Int = 0
    const val CEF_VERSION_PATCH: Int = 7
    const val CHROMIUM_VERSION: String = "158.0.8127.108"
}

/** Logging verbosity for the CEF log file. */
enum class CefLogSeverity(val value: Int) {
    Default(0),
    Verbose(1),
    Info(2),
    Warning(3),
    Error(4),
    Fatal(5),
    Disable(6),
}

/** Tri-state setting used by CEF WebPreferences. */
enum class CefState(val value: Int) {
    Default(0),
    Enabled(1),
    Disabled(2),
}

/** Rectangle in view, DIP or screen coordinates depending on the callback. */
data class CefRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
}

data class CefSize(val width: Int, val height: Int)

/** Screen information returned from [CefClient.getScreenInfo]. */
data class CefScreenInfo(
    val deviceScaleFactor: Float = 1f,
    val depth: Int = 32,
    val depthPerComponent: Int = 8,
    val isMonochrome: Boolean = false,
    val rect: CefRect = CefRect(0, 0, 0, 0),
    val availableRect: CefRect = rect,
)

/** Window information passed when creating a browser. */
data class CefWindowInfo(
    val windowName: String = "",
    val bounds: CefRect = CefRect(0, 0, 800, 600),
    val hidden: Boolean = false,
    /** Native parent view handle: NSView*, HWND or X11 Window depending on the platform. */
    val parentView: Long = 0L,
    /** Native view handle for windowed rendering: NSView*, HWND or X11 Window. */
    val view: Long = 0L,
    /** Enables off-screen rendering through [CefClient.onPaint]. Required for the Compose/Compencil components. */
    val windowlessRenderingEnabled: Boolean = true,
    /** Shared-texture OSR (Windows D3D11 only). CPU paint is used when false. */
    val sharedTextureEnabled: Boolean = false,
    /** Lets the client drive frames with [CefBrowserHost.sendExternalBeginFrame]. */
    val externalBeginFrameEnabled: Boolean = false,
    /** CEF runtime style: 0 = default, 1 = Alloy, 2 = Chrome. Windowless browsers always use Alloy. */
    val runtimeStyle: Int = 0,
)

/** Per-browser settings (maps to `cef_browser_settings_t`). */
data class CefBrowserSettings(
    /** Maximum OSR frame rate; CEF's default is 30. */
    val windowlessFrameRate: Int = 30,
    val defaultFontSize: Int = 16,
    val defaultFixedFontSize: Int = 13,
    val minimumFontSize: Int = 0,
    val minimumLogicalFontSize: Int = 0,
    val defaultEncoding: String = "",
    val javascript: CefState = CefState.Default,
    /** ARGB background color. Opaque white by default so pages never flash transparent. */
    val backgroundColor: Int = 0xFFFFFFFF.toInt(),
)

/**
 * Process-wide settings (maps to `cef_settings_t`).
 *
 * Paths left empty are derived from the loaded CEF distribution:
 * - `browserSubprocessPath`: `<dist>/cef_helper` (`.exe` on Windows)
 * - `frameworkDirPath` (macOS): `<dist>/Release/Chromium Embedded Framework.framework`
 * - `resourcesDirPath` / `localesDirPath` (Windows/Linux): `<dist>/Resources` /
 *   `<dist>/Resources/locales` when present, otherwise `<dist>/Release` / `<dist>/Release/locales`
 * - `rootCachePath`: a per-user application data directory; when only [cachePath]
 *   is set, CEF uses that value as the root cache path
 *
 * On macOS CEF only supports [externalMessagePump] message-loop integration, so
 * [multiThreadedMessageLoop] defaults to `true` on Windows/Linux and `false` on macOS.
 * At least one message loop must be enabled: this binding does not expose CEF's
 * main-thread `cef_run_message_loop`, so disabling both is rejected.
 */
data class CefSettings(
    val noSandbox: Boolean = true,
    val browserSubprocessPath: String = "",
    val frameworkDirPath: String = "",
    val mainBundlePath: String = "",
    /** `null` selects the platform default: `true` on Windows/Linux, `false` on macOS. */
    val multiThreadedMessageLoop: Boolean? = null,
    /** `null` selects `!multiThreadedMessageLoop`. */
    val externalMessagePump: Boolean? = null,
    val windowlessRenderingEnabled: Boolean = true,
    val commandLineArgsDisabled: Boolean = false,
    val cachePath: String = "",
    val rootCachePath: String = "",
    val persistSessionCookies: Boolean = false,
    val userAgent: String = "",
    val userAgentProduct: String = "",
    val locale: String = "",
    val logFile: String = "",
    val logSeverity: CefLogSeverity = CefLogSeverity.Default,
    val javascriptFlags: String = "",
    val resourcesDirPath: String = "",
    val localesDirPath: String = "",
    val remoteDebuggingPort: Int = 0,
    /** ARGB background color; 0 keeps CEF's default. */
    val backgroundColor: Int = 0,
    val acceptLanguageList: String = "",
    /**
     * Disables CEF's POSIX signal handlers. Enabled by default because CEF's
     * handlers replace those installed by the JVM or Kotlin/Native runtime,
     * which breaks safepoint polling and crash reporting. Set to `false` only
     * for standalone native apps that want CEF to own crash signal handling.
     */
    val disableSignalHandlers: Boolean = true,
)

/** Element painted by CEF's off-screen renderer. */
enum class CefPaintElementType(val value: Int) {
    View(0),
    Popup(1),
}

/** Mouse button used by [CefBrowserHost.sendMouseClickEvent]. */
enum class CefMouseButton(val value: Int) {
    Left(0),
    Middle(1),
    Right(2),
}

/** Keyboard event types used by [CefKeyEvent]. */
enum class CefKeyEventType(val value: Int) {
    RawKeyDown(0),
    KeyDown(1),
    KeyUp(2),
    Char(3),
}

/**
 * Portable key event (maps to `cef_key_event_t`).
 *
 * [windowsKeyCode] uses the Windows virtual key codes (VK_*), which CEF also
 * uses on macOS and Linux. [character] is the UTF-16 code unit for
 * [CefKeyEventType.Char] events (0 for other event types).
 */
data class CefKeyEvent(
    val type: CefKeyEventType,
    val modifiers: Int = CefEventFlags.NONE,
    val windowsKeyCode: Int = 0,
    val nativeKeyCode: Int = 0,
    val isSystemKey: Boolean = false,
    val character: Char = '\u0000',
    val unmodifiedCharacter: Char = '\u0000',
    val focusOnEditableField: Boolean = false,
)

/** Mouse position and button/modifier flags (maps to `cef_mouse_event_t`). */
data class CefMouseEvent(
    val x: Int,
    val y: Int,
    val modifiers: Int = CefEventFlags.NONE,
)

/** Bit values of `cef_event_flags_t`. */
object CefEventFlags {
    const val NONE: Int = 0
    const val CAPS_LOCK_ON: Int = 1 shl 0
    const val SHIFT_DOWN: Int = 1 shl 1
    const val CONTROL_DOWN: Int = 1 shl 2
    const val ALT_DOWN: Int = 1 shl 3
    const val LEFT_MOUSE_BUTTON: Int = 1 shl 4
    const val MIDDLE_MOUSE_BUTTON: Int = 1 shl 5
    const val RIGHT_MOUSE_BUTTON: Int = 1 shl 6
    const val COMMAND_DOWN: Int = 1 shl 7
    const val NUM_LOCK_ON: Int = 1 shl 8
    const val IS_KEY_PAD: Int = 1 shl 9
    const val IS_LEFT: Int = 1 shl 10
    const val IS_RIGHT: Int = 1 shl 11
    const val ALTGR_DOWN: Int = 1 shl 12
    const val IS_REPEAT: Int = 1 shl 13
    const val PRECISION_SCROLLING_DELTA: Int = 1 shl 14
    const val SCROLL_BY_PAGE: Int = 1 shl 15
    const val BACK_MOUSE_BUTTON: Int = 1 shl 16
    const val FORWARD_MOUSE_BUTTON: Int = 1 shl 17
}

/** Windows virtual key codes accepted in [CefKeyEvent.windowsKeyCode]. */
object CefKeyCodes {
    const val BACK: Int = 0x08
    const val TAB: Int = 0x09
    const val ENTER: Int = 0x0D
    const val SHIFT: Int = 0x10
    const val CONTROL: Int = 0x11
    const val ALT: Int = 0x12
    const val PAUSE: Int = 0x13
    const val CAPS_LOCK: Int = 0x14
    const val ESCAPE: Int = 0x1B
    const val SPACE: Int = 0x20
    const val PAGE_UP: Int = 0x21
    const val PAGE_DOWN: Int = 0x22
    const val END: Int = 0x23
    const val HOME: Int = 0x24
    const val LEFT: Int = 0x25
    const val UP: Int = 0x26
    const val RIGHT: Int = 0x27
    const val DOWN: Int = 0x28
    const val PRINT_SCREEN: Int = 0x2C
    const val INSERT: Int = 0x2D
    const val DELETE: Int = 0x2E
    const val NUM_0: Int = 0x30
    const val NUM_1: Int = 0x31
    const val NUM_2: Int = 0x32
    const val NUM_3: Int = 0x33
    const val NUM_4: Int = 0x34
    const val NUM_5: Int = 0x35
    const val NUM_6: Int = 0x36
    const val NUM_7: Int = 0x37
    const val NUM_8: Int = 0x38
    const val NUM_9: Int = 0x39
    const val A: Int = 0x41
    const val B: Int = 0x42
    const val C: Int = 0x43
    const val D: Int = 0x44
    const val E: Int = 0x45
    const val F: Int = 0x46
    const val G: Int = 0x47
    const val H: Int = 0x48
    const val I: Int = 0x49
    const val J: Int = 0x4A
    const val K: Int = 0x4B
    const val L: Int = 0x4C
    const val M: Int = 0x4D
    const val N: Int = 0x4E
    const val O: Int = 0x4F
    const val P: Int = 0x50
    const val Q: Int = 0x51
    const val R: Int = 0x52
    const val S: Int = 0x53
    const val T: Int = 0x54
    const val U: Int = 0x55
    const val V: Int = 0x56
    const val W: Int = 0x57
    const val X: Int = 0x58
    const val Y: Int = 0x59
    const val Z: Int = 0x5A
    const val F1: Int = 0x70
    const val F2: Int = 0x71
    const val F3: Int = 0x72
    const val F4: Int = 0x73
    const val F5: Int = 0x74
    const val F6: Int = 0x75
    const val F7: Int = 0x76
    const val F8: Int = 0x77
    const val F9: Int = 0x78
    const val F10: Int = 0x79
    const val F11: Int = 0x7A
    const val F12: Int = 0x7B
    const val NUM_LOCK: Int = 0x90
    const val SCROLL_LOCK: Int = 0x91
    const val SEMICOLON: Int = 0xBA
    const val EQUALS: Int = 0xBB
    const val COMMA: Int = 0xBC
    const val MINUS: Int = 0xBD
    const val PERIOD: Int = 0xBE
    const val SLASH: Int = 0xBF
    const val BACKTICK: Int = 0xC0
    const val OPEN_BRACKET: Int = 0xDB
    const val BACKSLASH: Int = 0xDC
    const val CLOSE_BRACKET: Int = 0xDD
    const val QUOTE: Int = 0xDE
}
