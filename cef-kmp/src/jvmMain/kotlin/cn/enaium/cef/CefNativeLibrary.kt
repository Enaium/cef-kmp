package cn.enaium.cef

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.io.File

internal enum class HostOs { Mac, Linux, Windows }

internal val hostOs: HostOs = run {
    val name = System.getProperty("os.name").lowercase()
    when {
        name.contains("mac") || name.contains("darwin") -> HostOs.Mac
        name.contains("win") -> HostOs.Windows
        else -> HostOs.Linux
    }
}

/**
 * Byte offsets into the CEF C API structures for all supported 64-bit desktop
 * targets. Values were generated from the CEF 158.0.7 minimal distribution
 * headers (offsetof) and are shared across platforms unless noted.
 */
internal object CefLayout {
    const val BASE_SIZE = 40

    // cef_base_ref_counted_t
    const val BASE_ADD_REF = 8L
    const val BASE_RELEASE = 16L
    const val BASE_HAS_ONE_REF = 24L
    const val BASE_HAS_AT_LEAST_ONE_REF = 32L

    // cef_string_t (24 bytes)
    const val STRING_SIZE = 24L
    const val STRING_STR = 0L
    const val STRING_LENGTH = 8L
    const val STRING_DTOR = 16L

    // cef_rect_t
    const val RECT_X = 0L
    const val RECT_Y = 4L
    const val RECT_WIDTH = 8L
    const val RECT_HEIGHT = 12L

    // cef_screen_info_t
    const val SCREEN_INFO_SIZE = 56
    const val SCREEN_INFO_DSF = 8L
    const val SCREEN_INFO_DEPTH = 12L
    const val SCREEN_INFO_DEPTH_PER_COMPONENT = 16L
    const val SCREEN_INFO_MONOCHROME = 20L
    const val SCREEN_INFO_RECT = 24L
    const val SCREEN_INFO_AVAILABLE_RECT = 40L

    // cef_settings_t
    const val SETTINGS_SIZE = 496
    const val SETTINGS_NO_SANDBOX = 8L
    const val SETTINGS_BROWSER_SUBPROCESS_PATH = 16L
    const val SETTINGS_FRAMEWORK_DIR_PATH = 40L
    const val SETTINGS_MAIN_BUNDLE_PATH = 64L
    const val SETTINGS_MULTI_THREADED_MESSAGE_LOOP = 88L
    const val SETTINGS_EXTERNAL_MESSAGE_PUMP = 92L
    const val SETTINGS_WINDOWLESS_RENDERING_ENABLED = 96L
    const val SETTINGS_COMMAND_LINE_ARGS_DISABLED = 100L
    const val SETTINGS_CACHE_PATH = 104L
    const val SETTINGS_ROOT_CACHE_PATH = 128L
    const val SETTINGS_PERSIST_SESSION_COOKIES = 152L
    const val SETTINGS_USER_AGENT = 160L
    const val SETTINGS_USER_AGENT_PRODUCT = 184L
    const val SETTINGS_LOCALE = 208L
    const val SETTINGS_LOG_FILE = 232L
    const val SETTINGS_LOG_SEVERITY = 256L
    const val SETTINGS_JAVASCRIPT_FLAGS = 264L
    const val SETTINGS_RESOURCES_DIR_PATH = 288L
    const val SETTINGS_LOCALES_DIR_PATH = 312L
    const val SETTINGS_REMOTE_DEBUGGING_PORT = 336L
    const val SETTINGS_BACKGROUND_COLOR = 344L
    const val SETTINGS_ACCEPT_LANGUAGE_LIST = 352L
    const val SETTINGS_DISABLE_SIGNAL_HANDLERS = 436L

    // cef_browser_settings_t
    const val BROWSER_SETTINGS_SIZE = 264
    const val BROWSER_SETTINGS_WINDOWLESS_FRAME_RATE = 8L
    const val BROWSER_SETTINGS_DEFAULT_FONT_SIZE = 160L
    const val BROWSER_SETTINGS_DEFAULT_FIXED_FONT_SIZE = 164L
    const val BROWSER_SETTINGS_MINIMUM_FONT_SIZE = 168L
    const val BROWSER_SETTINGS_MINIMUM_LOGICAL_FONT_SIZE = 172L
    const val BROWSER_SETTINGS_DEFAULT_ENCODING = 176L
    const val BROWSER_SETTINGS_JAVASCRIPT = 204L
    const val BROWSER_SETTINGS_BACKGROUND_COLOR = 248L

    // cef_window_info_t (platform-specific)
    val WINDOW_INFO_SIZE: Int = when (hostOs) {
        HostOs.Mac -> 96
        HostOs.Windows -> 112
        HostOs.Linux -> 88
    }
    val WINDOW_INFO_WINDOW_NAME: Long = when (hostOs) {
        HostOs.Mac -> 8L
        HostOs.Windows -> 16L
        HostOs.Linux -> 8L
    }
    val WINDOW_INFO_BOUNDS: Long = when (hostOs) {
        HostOs.Mac -> 32L
        HostOs.Windows -> 44L
        HostOs.Linux -> 32L
    }
    val WINDOW_INFO_HIDDEN: Long? = if (hostOs == HostOs.Mac) 48L else null
    val WINDOW_INFO_PARENT: Long = when (hostOs) {
        HostOs.Mac -> 56L
        HostOs.Windows -> 64L
        HostOs.Linux -> 48L
    }
    val WINDOW_INFO_WINDOWLESS: Long = when (hostOs) {
        HostOs.Mac -> 64L
        HostOs.Windows -> 80L
        HostOs.Linux -> 56L
    }
    val WINDOW_INFO_SHARED_TEXTURE: Long = when (hostOs) {
        HostOs.Mac -> 68L
        HostOs.Windows -> 84L
        HostOs.Linux -> 60L
    }
    val WINDOW_INFO_EXTERNAL_BEGIN_FRAME: Long = when (hostOs) {
        HostOs.Mac -> 72L
        HostOs.Windows -> 88L
        HostOs.Linux -> 64L
    }
    val WINDOW_INFO_VIEW: Long = when (hostOs) {
        HostOs.Mac -> 80L
        HostOs.Windows -> 96L
        HostOs.Linux -> 72L
    }
    val WINDOW_INFO_RUNTIME_STYLE: Long = when (hostOs) {
        HostOs.Mac -> 88L
        HostOs.Windows -> 104L
        HostOs.Linux -> 80L
    }

    // cef_mouse_event_t
    const val MOUSE_EVENT_SIZE = 12
    const val MOUSE_EVENT_X = 0L
    const val MOUSE_EVENT_Y = 4L
    const val MOUSE_EVENT_MODIFIERS = 8L

    // cef_key_event_t
    const val KEY_EVENT_SIZE = 40
    const val KEY_EVENT_TYPE = 8L
    const val KEY_EVENT_MODIFIERS = 12L
    const val KEY_EVENT_WINDOWS_KEY_CODE = 16L
    const val KEY_EVENT_NATIVE_KEY_CODE = 20L
    const val KEY_EVENT_IS_SYSTEM_KEY = 24L
    const val KEY_EVENT_CHARACTER = 28L
    const val KEY_EVENT_UNMODIFIED_CHARACTER = 30L
    const val KEY_EVENT_FOCUS_ON_EDITABLE_FIELD = 32L

    // Method table index helpers
    fun methodOffset(index: Int): Long = BASE_SIZE + index * 8L

    // cef_app_t
    const val APP_ON_BEFORE_COMMAND_LINE_PROCESSING = 0
    const val APP_GET_BROWSER_PROCESS_HANDLER = 3
    const val APP_SIZE = 80

    // cef_browser_process_handler_t
    const val BPH_ON_CONTEXT_INITIALIZED = 1
    const val BPH_ON_BEFORE_CHILD_PROCESS_LAUNCH = 2
    const val BPH_ON_SCHEDULE_MESSAGE_PUMP_WORK = 4
    const val BPH_SIZE = 96

    // cef_client_t
    const val CLIENT_GET_DISPLAY_HANDLER = 4
    const val CLIENT_GET_LIFE_SPAN_HANDLER = 13
    const val CLIENT_GET_LOAD_HANDLER = 14
    const val CLIENT_GET_RENDER_HANDLER = 16
    const val CLIENT_SIZE = 200

    // cef_render_handler_t
    const val RENDER_GET_VIEW_RECT = 2
    const val RENDER_GET_SCREEN_POINT = 3
    const val RENDER_GET_SCREEN_INFO = 4
    const val RENDER_ON_PAINT = 7
    const val RENDER_SIZE = 176

    // cef_life_span_handler_t
    const val LIFE_ON_BEFORE_POPUP = 0
    const val LIFE_ON_AFTER_CREATED = 3
    const val LIFE_DO_CLOSE = 4
    const val LIFE_ON_BEFORE_CLOSE = 5
    const val LIFE_SIZE = 88

    // cef_display_handler_t
    const val DISPLAY_ON_ADDRESS_CHANGE = 0
    const val DISPLAY_ON_TITLE_CHANGE = 1
    const val DISPLAY_ON_FULLSCREEN_MODE_CHANGE = 3
    const val DISPLAY_ON_CONSOLE_MESSAGE = 6
    const val DISPLAY_SIZE = 144

    // cef_load_handler_t
    const val LOAD_ON_LOADING_STATE_CHANGE = 0
    const val LOAD_ON_LOAD_START = 1
    const val LOAD_ON_LOAD_END = 2
    const val LOAD_ON_LOAD_ERROR = 3
    const val LOAD_SIZE = 72

    // cef_browser_t
    const val BROWSER_IS_VALID = 0
    const val BROWSER_GET_HOST = 1
    const val BROWSER_CAN_GO_BACK = 2
    const val BROWSER_GO_BACK = 3
    const val BROWSER_CAN_GO_FORWARD = 4
    const val BROWSER_GO_FORWARD = 5
    const val BROWSER_IS_LOADING = 6
    const val BROWSER_RELOAD = 7
    const val BROWSER_RELOAD_IGNORE_CACHE = 8
    const val BROWSER_STOP_LOAD = 9
    const val BROWSER_GET_IDENTIFIER = 10
    const val BROWSER_GET_MAIN_FRAME = 14
    const val BROWSER_GET_FOCUSED_FRAME = 15

    // cef_browser_host_t
    const val HOST_GET_BROWSER = 0
    const val HOST_CLOSE_BROWSER = 1
    const val HOST_TRY_CLOSE_BROWSER = 2
    const val HOST_SET_FOCUS = 4
    const val HOST_GET_ZOOM_LEVEL = 14
    const val HOST_SET_ZOOM_LEVEL = 15
    const val HOST_WAS_RESIZED = 33
    const val HOST_WAS_HIDDEN = 34
    const val HOST_NOTIFY_SCREEN_INFO_CHANGED = 35
    const val HOST_INVALIDATE = 36
    const val HOST_SEND_KEY_EVENT = 38
    const val HOST_SEND_MOUSE_CLICK_EVENT = 39
    const val HOST_SEND_MOUSE_MOVE_EVENT = 40
    const val HOST_SEND_MOUSE_WHEEL_EVENT = 41
    const val HOST_GET_WINDOWLESS_FRAME_RATE = 45
    const val HOST_SET_WINDOWLESS_FRAME_RATE = 46
    const val HOST_SET_AUDIO_MUTED = 60
    const val HOST_IS_AUDIO_MUTED = 61
    const val HOST_IS_FULLSCREEN = 62

    // cef_frame_t
    const val FRAME_LOAD_URL = 13
    const val FRAME_EXECUTE_JAVA_SCRIPT = 14
    const val FRAME_IS_MAIN = 15
    const val FRAME_GET_NAME = 17
    const val FRAME_GET_IDENTIFIER = 18
    const val FRAME_GET_URL = 20

    // cef_command_line_t
    const val CMDLINE_HAS_SWITCH = 11
    const val CMDLINE_GET_SWITCH_VALUE = 12
    const val CMDLINE_APPEND_SWITCH = 14
    const val CMDLINE_APPEND_SWITCH_WITH_VALUE = 15
    const val CMDLINE_APPEND_ARGUMENT = 18
}

/** Cache of resolved CEF entry points from the loaded libcef. */
internal object CefNativeLibrary {
    private val lock = Any()

    @Volatile
    var loaded: Boolean = false
        private set

    @Volatile
    var distDir: String? = null
        private set

    private lateinit var library: NativeLibrary

    lateinit var cefExecuteProcess: Function
        private set
    lateinit var cefInitialize: Function
        private set
    lateinit var cefGetExitCode: Function
        private set
    lateinit var cefShutdown: Function
        private set
    lateinit var cefDoMessageLoopWork: Function
        private set
    lateinit var cefCreateBrowser: Function
        private set
    var cefStringUserfreeFree: Function? = null
        private set

    fun load(dir: String) {
        synchronized(lock) {
            if (loaded) return
            val dist = File(dir).absoluteFile
            check(dist.isDirectory) { "CEF distribution directory does not exist: ${dist.path}" }
            val releaseDir = if (File(dist, "Release").isDirectory) File(dist, "Release") else dist
            val libFile = when (hostOs) {
                HostOs.Mac -> listOf(
                    File(releaseDir, "Chromium Embedded Framework.framework/Chromium Embedded Framework"),
                    File(dist, "Chromium Embedded Framework.framework/Chromium Embedded Framework"),
                ).firstOrNull { it.isFile }
                HostOs.Linux -> listOf(
                    File(releaseDir, "libcef.so"),
                    File(dist, "libcef.so"),
                ).firstOrNull { it.isFile }
                HostOs.Windows -> listOf(
                    File(releaseDir, "libcef.dll"),
                    File(dist, "libcef.dll"),
                ).firstOrNull { it.isFile }
            } ?: error(
                "No CEF library found under ${dist.path}. " +
                    "Expected " + when (hostOs) {
                        HostOs.Mac -> "Release/Chromium Embedded Framework.framework/Chromium Embedded Framework"
                        HostOs.Linux -> "Release/libcef.so"
                        HostOs.Windows -> "Release\\libcef.dll"
                    },
            )
            val lib = NativeLibrary.getInstance(libFile.absolutePath)
            library = lib
            // Configure the C API version before any other entry point is called.
            lib.getFunction("cef_api_hash").invokePointer(arrayOf(API_VERSION_EXPERIMENTAL, 0))
            cefExecuteProcess = lib.getFunction("cef_execute_process")
            cefInitialize = lib.getFunction("cef_initialize")
            cefGetExitCode = lib.getFunction("cef_get_exit_code")
            cefShutdown = lib.getFunction("cef_shutdown")
            cefDoMessageLoopWork = lib.getFunction("cef_do_message_loop_work")
            cefCreateBrowser = lib.getFunction("cef_browser_host_create_browser")
            cefStringUserfreeFree = runCatching { lib.getFunction("cef_string_userfree_utf16_free") }.getOrNull()
            distDir = dist.path
            loaded = true
        }
    }

    fun requireLoaded(): NativeLibrary {
        check(loaded) {
            "CEF has not been loaded. Call CefRuntime.load(distDir) or set CEF_DIST first."
        }
        return library
    }

    fun apiHash(): String {
        val hash = requireLoaded().getFunction("cef_api_hash")
            .invokePointer(arrayOf(API_VERSION_EXPERIMENTAL, 0))
            ?: return ""
        return hash.getString(0)
    }

    const val API_VERSION_EXPERIMENTAL = 999999
}

/** JNA callback for CFRunLoop timers (macOS message pump). */
internal fun interface RunLoopTimerCallback : Callback {
    fun invoke(timer: Pointer?, info: Pointer?)
}

internal fun Pointer.putCefString(offset: Long, value: String, keep: MutableList<Memory>) {
    if (value.isEmpty()) {
        setPointer(offset + CefLayout.STRING_STR, null)
        setLong(offset + CefLayout.STRING_LENGTH, 0)
        setPointer(offset + CefLayout.STRING_DTOR, null)
        return
    }
    val bytes = value.toByteArray(Charsets.UTF_16LE)
    val buffer = Memory((bytes.size + 2).toLong())
    buffer.write(0, bytes, 0, bytes.size)
    buffer.setShort(bytes.size.toLong(), 0)
    keep.add(buffer)
    setPointer(offset + CefLayout.STRING_STR, buffer)
    setLong(offset + CefLayout.STRING_LENGTH, value.length.toLong())
    setPointer(offset + CefLayout.STRING_DTOR, null)
}

internal fun readCefString(ptr: Pointer?): String {
    if (ptr == null) return ""
    val str = ptr.getPointer(CefLayout.STRING_STR) ?: return ""
    val length = ptr.getLong(CefLayout.STRING_LENGTH)
    if (length <= 0 || length > Int.MAX_VALUE / 2) return ""
    val bytes = str.getByteArray(0, (length * 2).toInt())
    return String(bytes, Charsets.UTF_16LE)
}

internal fun readCefUserfreeString(ptr: Pointer?): String {
    if (ptr == null) return ""
    val value = readCefString(ptr)
    runCatching { CefNativeLibrary.cefStringUserfreeFree?.invokeVoid(arrayOf(ptr)) }
    return value
}

internal fun Pointer.putRect(offset: Long, rect: CefRect) {
    setInt(offset + CefLayout.RECT_X, rect.x)
    setInt(offset + CefLayout.RECT_Y, rect.y)
    setInt(offset + CefLayout.RECT_WIDTH, rect.width)
    setInt(offset + CefLayout.RECT_HEIGHT, rect.height)
}

internal fun Pointer.readRect(offset: Long): CefRect = CefRect(
    x = getInt(offset + CefLayout.RECT_X),
    y = getInt(offset + CefLayout.RECT_Y),
    width = getInt(offset + CefLayout.RECT_WIDTH),
    height = getInt(offset + CefLayout.RECT_HEIGHT),
)

/** Invokes a CEF interface method stored as a function pointer in the struct's method table. */
internal fun callMethodInt(struct: Pointer, index: Int, vararg args: Any?): Int {
    val fn = struct.getPointer(CefLayout.methodOffset(index)) ?: return 0
    return Function.getFunction(fn, Function.C_CONVENTION).invokeInt(arrayOf(struct, *args))
}

internal fun callMethodLong(struct: Pointer, index: Int, vararg args: Any?): Long {
    val fn = struct.getPointer(CefLayout.methodOffset(index)) ?: return 0L
    return Function.getFunction(fn, Function.C_CONVENTION).invoke(Long::class.java, arrayOf(struct, *args)) as Long
}

internal fun callMethodDouble(struct: Pointer, index: Int, vararg args: Any?): Double {
    val fn = struct.getPointer(CefLayout.methodOffset(index)) ?: return 0.0
    return Function.getFunction(fn, Function.C_CONVENTION).invokeDouble(arrayOf(struct, *args))
}

internal fun callMethodPointer(struct: Pointer, index: Int, vararg args: Any?): Pointer? {
    val fn = struct.getPointer(CefLayout.methodOffset(index)) ?: return null
    return Function.getFunction(fn, Function.C_CONVENTION).invokePointer(arrayOf(struct, *args))
}

internal fun callMethodVoid(struct: Pointer, index: Int, vararg args: Any?) {
    val fn = struct.getPointer(CefLayout.methodOffset(index)) ?: return
    Function.getFunction(fn, Function.C_CONVENTION).invokeVoid(arrayOf(struct, *args))
}

internal fun baseAddRef(obj: Pointer) {
    val fn = obj.getPointer(CefLayout.BASE_ADD_REF) ?: return
    Function.getFunction(fn, Function.C_CONVENTION).invokeVoid(arrayOf(obj))
}

internal fun baseRelease(obj: Pointer) {
    val fn = obj.getPointer(CefLayout.BASE_RELEASE) ?: return
    Function.getFunction(fn, Function.C_CONVENTION).invokeInt(arrayOf(obj))
}

internal class JnaPaintBuffer(
    private val buffer: Pointer,
    override val width: Int,
    override val height: Int,
) : CefPaintBuffer {
    override val sizeBytes: Long get() = width.toLong() * height.toLong() * 4L

    override fun copyPixelsToArgb(destination: IntArray) {
        copyPixelsToArgb(destination, 0, width * height, 0)
    }

    override fun copyPixelsToArgb(
        destination: IntArray,
        pixelOffset: Int,
        pixelCount: Int,
        destinationOffset: Int,
    ) {
        require(pixelOffset >= 0 && pixelCount >= 0 && destinationOffset >= 0)
        require(destinationOffset + pixelCount <= destination.size) {
            "destination too small: ${destination.size} < ${destinationOffset + pixelCount}"
        }
        require(pixelOffset + pixelCount <= width * height) {
            "pixel range out of bounds: $pixelOffset + $pixelCount > ${width * height}"
        }
        if (pixelCount == 0) return
        buffer.read(pixelOffset.toLong() * 4L, destination, destinationOffset, pixelCount)
    }
}
