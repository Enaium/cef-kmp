package cn.enaium.cef.samples.compose.pure

import cn.enaium.cef.CefBrowser
import cn.enaium.cef.CefBrowserSettings
import cn.enaium.cef.CefBrowsers
import cn.enaium.cef.CefClient
import cn.enaium.cef.CefFrame
import cn.enaium.cef.CefLogSeverity
import cn.enaium.cef.CefPaintBuffer
import cn.enaium.cef.CefPaintElementType
import cn.enaium.cef.CefRect
import cn.enaium.cef.CefRuntime
import cn.enaium.cef.CefSettings
import cn.enaium.cef.CefWindowInfo
import cn.enaium.cef.samples.runtime.sampleEnsureCefRuntime
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

private const val WIDTH = 640
private const val HEIGHT = 480

private val DEFAULT_PAGE = "data:text/html," +
    "<html><head><title>CEF Pure</title></head>" +
    "<body style='margin:0;font-family:sans-serif;background:%230f172a;color:%23e2e8f0;" +
    "display:flex;align-items:center;justify-content:center;height:100vh'>" +
    "<div style='text-align:center'>" +
    "<h1 style='font-size:44px;margin:0 0 8px'>Pure CEF</h1>" +
    "<p style='opacity:.8;margin:0'>No UI toolkit, only CefRuntime / CefBrowsers / CefClient</p>" +
    "</div></body></html>"

private class SampleState {
    @Volatile var browser: CefBrowser? = null
    @Volatile var painted = false
    @Volatile var framePixels: IntArray? = null
    @Volatile var title = ""
    @Volatile var address = ""
    @Volatile var loadEnded = false
    @Volatile var closed = false
    val errors = CopyOnWriteArrayList<String>()
}

/**
 * Pure CEF usage sample: initializes the runtime, creates a headless
 * off-screen browser, waits for navigation and JavaScript, writes a PPM
 * screenshot and shuts CEF down. No UI toolkit is involved.
 */
fun main(args: Array<String>) {
    sampleEnsureCefRuntime()
    val url = args.firstOrNull() ?: DEFAULT_PAGE
    val cacheDir = File(System.getProperty("java.io.tmpdir"), "cef-kmp-pure-${ProcessHandle.current().pid()}")
    cacheDir.mkdirs()
    val outputDir = File("build/output").apply { mkdirs() }

    val state = SampleState()
    val client = object : CefClient {
        override fun getViewRect(browser: CefBrowser): CefRect = CefRect(0, 0, WIDTH, HEIGHT)

        override fun onAfterCreated(browser: CefBrowser) {
            state.browser = browser
        }

        override fun onPaint(
            browser: CefBrowser,
            type: CefPaintElementType,
            dirtyRects: List<CefRect>,
            buffer: CefPaintBuffer,
        ) {
            if (type == CefPaintElementType.View && buffer.width == WIDTH && buffer.height == HEIGHT) {
                val pixels = IntArray(buffer.width * buffer.height)
                buffer.copyPixelsToArgb(pixels)
                state.framePixels = pixels
                state.painted = true
            }
        }

        override fun onTitleChange(browser: CefBrowser, title: String) {
            state.title = title
        }

        override fun onAddressChange(browser: CefBrowser, frame: CefFrame?, url: String) {
            state.address = url
        }

        override fun onLoadEnd(browser: CefBrowser, frame: CefFrame?, httpStatusCode: Int) {
            if (frame?.isMain == true) state.loadEnded = true
        }

        override fun onLoadError(
            browser: CefBrowser,
            frame: CefFrame?,
            errorCode: Int,
            errorText: String,
            failedUrl: String,
        ) {
            state.errors.add("$errorCode $errorText $failedUrl")
        }

        override fun onBeforeClose(browser: CefBrowser) {
            state.closed = true
        }
    }

    val initialized = CefRuntime.initialize(
        CefSettings(
            noSandbox = true,
            externalMessagePump = true,
            multiThreadedMessageLoop = false,
            windowlessRenderingEnabled = true,
            rootCachePath = cacheDir.absolutePath,
            logFile = File(cacheDir, "debug.log").absolutePath,
            logSeverity = CefLogSeverity.Warning,
        ),
    )
    check(initialized) { "CEF initialization failed (exit=${CefRuntime.getExitCode()})" }
    try {
        check(
            CefBrowsers.createBrowser(
                CefWindowInfo(bounds = CefRect(0, 0, WIDTH, HEIGHT), windowlessRenderingEnabled = true),
                client,
                url,
                CefBrowserSettings(windowlessFrameRate = 30, backgroundColor = 0xFF0F172A.toInt()),
            ),
        ) { "Could not create the CEF browser" }

        pumpUntil(20_000) {
            state.painted && state.loadEnded && state.title.isNotEmpty() && state.address.isNotEmpty()
        }
        val browser = state.browser ?: error("onAfterCreated was not called")
        check(state.painted) { "No frame was painted" }
        check(state.errors.isEmpty()) { "Load errors: ${state.errors}" }

        println("Title:   ${state.title}")
        println("Address: ${if (state.address.length > 80) state.address.take(77) + "..." else state.address}")

        check(browser.executeJavaScript("document.title = 'CEF Pure Updated'; void 0")) {
            "executeJavaScript returned false"
        }
        pumpUntil(10_000) { state.title == "CEF Pure Updated" }
        check(state.title == "CEF Pure Updated") { "JavaScript did not update the title: ${state.title}" }
        println("Title after JavaScript: ${state.title}")

        val screenshot = File(outputDir, "pure-screenshot.ppm")
        writePpm(screenshot, state.framePixels ?: error("No frame captured"))
        println("Screenshot written to: ${screenshot.absolutePath}")

        browser.getHost().close()
        pumpUntil(10_000) { state.closed }
        check(state.closed) { "onBeforeClose was not called" }
    } finally {
        CefRuntime.shutdown()
    }
}

private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean) {
    val iterations = (timeoutMs / 5).toInt()
    var remaining = iterations
    while (!condition() && remaining > 0) {
        CefRuntime.doMessageLoopWork()
        Thread.sleep(5)
        remaining--
    }
    CefRuntime.doMessageLoopWork()
}

private fun writePpm(file: File, pixels: IntArray) {
    file.outputStream().buffered().use { output ->
        output.write("P6\n$WIDTH $HEIGHT\n255\n".toByteArray(Charsets.US_ASCII))
        val row = ByteArray(WIDTH * 3)
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                val pixel = pixels[y * WIDTH + x]
                val offset = x * 3
                row[offset] = ((pixel shr 16) and 0xFF).toByte()
                row[offset + 1] = ((pixel shr 8) and 0xFF).toByte()
                row[offset + 2] = (pixel and 0xFF).toByte()
            }
            output.write(row)
        }
    }
}
