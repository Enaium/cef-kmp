package cn.enaium.cef.samples.compencil.pure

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

private const val WIDTH = 640
private const val HEIGHT = 400
private const val SCREENSHOT_PATH = "build/output/pure-screenshot.ppm"

private val PAGE = "data:text/html," +
    "<html><head><title>CEF Pure</title></head>" +
    "<body style='margin:0;font-family:sans-serif;background:linear-gradient(135deg,%230f766e,%232563eb);color:white;" +
    "display:flex;align-items:center;justify-content:center;height:100vh'>" +
    "<div style='text-align:center'>" +
    "<h1 style='font-size:40px;margin:0 0 8px'>CEF Pure</h1>" +
    "<p style='font-size:18px;opacity:.9;margin:0'>Headless off-screen Chromium without a UI toolkit</p>" +
    "</div></body></html>"

private class PureState {
    var browser: CefBrowser? = null
    var painted = false
    var pixels: IntArray? = null
    var title = ""
    var address = ""
    var loadEnded = false
    var closed = false
}

fun main() {
    sampleEnsureCefRuntime()
    val state = PureState()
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
            if (type != CefPaintElementType.View) return
            if (buffer.width != WIDTH || buffer.height != HEIGHT) return
            val frame = IntArray(buffer.width * buffer.height)
            buffer.copyPixelsToArgb(frame)
            state.pixels = frame
            state.painted = true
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

        override fun onBeforeClose(browser: CefBrowser) {
            state.closed = true
        }
    }

    val settings = CefSettings(
        noSandbox = true,
        externalMessagePump = true,
        multiThreadedMessageLoop = false,
        windowlessRenderingEnabled = true,
        logSeverity = CefLogSeverity.Warning,
    )
    check(CefRuntime.initialize(settings)) { "cef_initialize failed (exit=${CefRuntime.getExitCode()})" }
    try {
        check(
            CefBrowsers.createBrowser(
                CefWindowInfo(bounds = CefRect(0, 0, WIDTH, HEIGHT), windowlessRenderingEnabled = true),
                client,
                PAGE,
                CefBrowserSettings(windowlessFrameRate = 30),
            ),
        ) { "cef_browser_host_create_browser failed" }

        pumpUntil(20_000) { state.painted && state.loadEnded && state.title == "CEF Pure" && state.address.isNotEmpty() }
        val browser = state.browser ?: error("onAfterCreated was not called")
        check(state.painted) { "no frame was painted" }
        println("Title:   ${state.title}")
        println("Address: ${state.address.take(64)}...")

        check(browser.executeJavaScript("document.title = 'Updated by JavaScript'")) {
            "executeJavaScript returned false"
        }
        pumpUntil(10_000) { state.title == "Updated by JavaScript" }
        check(state.title == "Updated by JavaScript") { "JavaScript title update was not delivered" }
        println("Title after JavaScript: ${state.title}")

        val frame = state.pixels ?: error("no frame pixels")
        sampleWriteBytes(SCREENSHOT_PATH, encodePpm(frame, WIDTH, HEIGHT))
        println("Screenshot written to: $SCREENSHOT_PATH")

        browser.getHost().close()
        pumpUntil(10_000) { state.closed }
        check(state.closed) { "onBeforeClose was not called" }
    } finally {
        CefRuntime.shutdown()
    }
}

/** Packs 0xAARRGGBB pixels into a binary PPM (P6) image. */
private fun encodePpm(pixels: IntArray, width: Int, height: Int): ByteArray {
    val header = "P6\n$width $height\n255\n".encodeToByteArray()
    val body = ByteArray(width * height * 3)
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val offset = index * 3
        body[offset] = ((pixel shr 16) and 0xFF).toByte()
        body[offset + 1] = ((pixel shr 8) and 0xFF).toByte()
        body[offset + 2] = (pixel and 0xFF).toByte()
    }
    return header + body
}

private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean) {
    var remaining = timeoutMs
    while (!condition() && remaining > 0) {
        CefRuntime.doMessageLoopWork()
        sampleSleepMs(5)
        remaining -= 5
    }
    CefRuntime.doMessageLoopWork()
}

internal expect fun sampleSleepMs(milliseconds: Long)

internal expect fun sampleWriteBytes(path: String, bytes: ByteArray)
