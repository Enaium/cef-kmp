package cn.enaium.cef

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.exitProcess

/**
 * End-to-end smoke check for the JVM binding. It must run on the JVM main
 * thread: CEF initializes AppKit on macOS and refuses to initialize from a
 * non-main thread there.
 */
fun main() {
    fun run() {
        try {
            runSmoke()
            println("CEF JVM smoke test passed")
        } catch (t: Throwable) {
            System.err.println("CEF JVM smoke test failed: $t")
            t.printStackTrace()
            exitProcess(1)
        }
    }
    if (System.getenv("CEF_SMOKE_DEDICATED") == "1") {
        try {
            runDedicatedSmoke()
            println("CEF JVM dedicated-loop smoke test passed")
        } catch (t: Throwable) {
            System.err.println("CEF JVM dedicated-loop smoke test failed: $t")
            t.printStackTrace()
            exitProcess(1)
        }
    } else if (System.getenv("CEF_SMOKE_THREAD") == "1") {
        val thread = Thread({ run() }, "cef-ui-test")
        thread.start()
        thread.join()
    } else {
        run()
    }
}

private fun runDedicatedSmoke() {
    ensureCefLoaded()
    val cacheDir = File("build/cef-smoke-cache-dedicated").absoluteFile
    cacheDir.deleteRecursively()
    cacheDir.mkdirs()
    val state = SmokeState()
    val client = object : CefClient {
        override fun getViewRect(browser: CefBrowser): CefRect = CefRect(0, 0, 320, 240)

        override fun onAfterCreated(browser: CefBrowser) {
            state.browser = browser
        }

        override fun onPaint(
            browser: CefBrowser,
            type: CefPaintElementType,
            dirtyRects: List<CefRect>,
            buffer: CefPaintBuffer,
        ) {
            if (type == CefPaintElementType.View && buffer.width == 320 && buffer.height == 240) {
                val pixels = IntArray(buffer.width * buffer.height)
                buffer.copyPixelsToArgb(pixels)
                if (!state.painted) state.firstPixel = pixels[0]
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

        override fun onBeforeClose(browser: CefBrowser) {
            state.closed = true
        }
    }
    val initOk = CefRuntime.startDedicatedMessageLoop(
        CefSettings(
            noSandbox = true,
            externalMessagePump = true,
            windowlessRenderingEnabled = true,
            rootCachePath = cacheDir.absolutePath,
            logFile = File(cacheDir, "debug.log").absolutePath,
        ),
    )
    check(initOk) { "cef_initialize failed (exit=${CefRuntime.getExitCode()})" }
    try {
        check(
            CefBrowsers.createBrowser(
                CefWindowInfo(bounds = CefRect(0, 0, 320, 240), windowlessRenderingEnabled = true),
                client,
                "data:text/html,<html><head><title>CEF KMP</title></head>" +
                    "<body style='margin:0;background:%23ff0000'>hello</body></html>",
                CefBrowserSettings(windowlessFrameRate = 30),
            ),
        ) { "cef_browser_host_create_browser failed" }
        check(
            waitUntil(20_000) {
                state.painted && state.loadEnded && state.title == "CEF KMP" && state.address.isNotEmpty()
            },
        ) { "browser did not load: painted=${state.painted} loadEnd=${state.loadEnded} title=${state.title}" }
        check(state.firstPixel == 0xFFFF0000.toInt()) { "unexpected first pixel" }
        val browser = state.browser ?: error("onAfterCreated was not called")
        check(browser.executeJavaScript("document.title = 'Updated by JS'")) { "executeJavaScript failed" }
        check(waitUntil(10_000) { state.title == "Updated by JS" }) { "JS title update was not delivered" }
        browser.getHost().close()
        check(waitUntil(10_000) { state.closed }) { "onBeforeClose was not called" }
    } finally {
        CefRuntime.shutdown()
    }
}

private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
    while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
    return condition()
}

private fun check(condition: Boolean, message: () -> String) {
    if (!condition) throw AssertionError(message())
}

private class SmokeState {
    var browser: CefBrowser? = null
    var painted = false
    var firstPixel = 0
    var title = ""
    var loadEnded = false
    var address = ""
    var closed = false
    val errors = CopyOnWriteArrayList<String>()
}

private fun runSmoke() {
    ensureCefLoaded()
    val cacheDir = File("build/cef-smoke-cache").absoluteFile
    cacheDir.deleteRecursively()
    cacheDir.mkdirs()

    val state = SmokeState()
    val client = object : CefClient {
        override fun getViewRect(browser: CefBrowser): CefRect = CefRect(0, 0, 320, 240)

        override fun onAfterCreated(browser: CefBrowser) {
            state.browser = browser
        }

        override fun onPaint(
            browser: CefBrowser,
            type: CefPaintElementType,
            dirtyRects: List<CefRect>,
            buffer: CefPaintBuffer,
        ) {
            if (type == CefPaintElementType.View && buffer.width == 320 && buffer.height == 240) {
                val pixels = IntArray(buffer.width * buffer.height)
                buffer.copyPixelsToArgb(pixels)
                if (!state.painted) state.firstPixel = pixels[0]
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

    val settings = CefSettings(
        noSandbox = true,
        externalMessagePump = true,
        multiThreadedMessageLoop = false,
        windowlessRenderingEnabled = true,
        rootCachePath = cacheDir.absolutePath,
        logFile = File(cacheDir, "debug.log").absolutePath,
    )
    val subprocessExit = CefRuntime.executeProcess(arrayOf("cef-kmp"))
    check(subprocessExit < 0) { "unexpected subprocess exit code: $subprocessExit" }
    val initOk = CefRuntime.initialize(settings)
    check(initOk) {
        "cef_initialize failed (exit=${CefRuntime.getExitCode()})"
    }

    try {
        check(
            CefBrowsers.createBrowser(
                CefWindowInfo(bounds = CefRect(0, 0, 320, 240), windowlessRenderingEnabled = true),
                client,
                "data:text/html,<html><head><title>CEF KMP</title></head>" +
                    "<body style='margin:0;background:%23ff0000'>hello</body></html>",
                CefBrowserSettings(windowlessFrameRate = 30),
            ),
        ) { "cef_browser_host_create_browser failed" }

        pumpUntil(20_000) {
            state.painted && state.loadEnded && state.title == "CEF KMP" && state.address.isNotEmpty()
        }
        val browser = state.browser
        check(browser != null) { "onAfterCreated was not called" }
        check(state.painted) { "no paint received" }
        check(state.firstPixel == 0xFFFF0000.toInt()) {
            "expected red background pixel, got 0x${state.firstPixel.toUInt().toString(16)}"
        }
        check(state.title == "CEF KMP") { "unexpected title: ${state.title}" }
        check(state.address.startsWith("data:text/html")) { "unexpected address: ${state.address}" }
        check(state.errors.isEmpty()) { "load errors: ${state.errors}" }

        check(browser!!.executeJavaScript("document.title = 'Updated by JS'")) {
            "executeJavaScript returned false"
        }
        pumpUntil(10_000) { state.title == "Updated by JS" }
        check(state.title == "Updated by JS") { "JS title update was not delivered: ${state.title}" }

        browser.getHost().close()
        pumpUntil(10_000) { state.closed }
        check(state.closed) { "onBeforeClose was not called" }
    } finally {
        CefRuntime.shutdown()
    }
}

private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
    while (!condition() && System.nanoTime() < deadline) {
        CefRuntime.doMessageLoopWork()
        Thread.sleep(5)
    }
    CefRuntime.doMessageLoopWork()
}
