@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.cef

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.getpid
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CefNativeSmokeTest {
    private class State {
        var browser: CefBrowser? = null
        var painted = false
        var firstPixel = 0
        var title = ""
        var loadEnded = false
        var address = ""
        var closed = false
        val errors = ArrayList<String>()
    }

    @Test
    fun offscreenRenderingNavigationAndJavaScript() {
        ensureCefLoaded()
        val state = State()
        val cacheDir = nativeDefaultCacheDir() + "/native-test-${getpid()}"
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
            rootCachePath = cacheDir,
            logFile = "$cacheDir/debug.log",
            logSeverity = CefLogSeverity.Warning,
        )
        assertTrue(CefRuntime.initialize(settings), "cef_initialize failed (exit=${CefRuntime.getExitCode()})")
        try {
            assertTrue(
                CefBrowsers.createBrowser(
                    CefWindowInfo(bounds = CefRect(0, 0, 320, 240), windowlessRenderingEnabled = true),
                    client,
                    "data:text/html,<html><head><title>CEF KMP</title></head>" +
                        "<body style='margin:0;background:%23ff0000'>hello</body></html>",
                    CefBrowserSettings(windowlessFrameRate = 30),
                ),
                "cef_browser_host_create_browser failed",
            )

            pumpUntil(20_000) {
                state.painted && state.loadEnded && state.title == "CEF KMP" && state.address.isNotEmpty()
            }
            val browser = state.browser
            assertNotNull(browser, "onAfterCreated was not called")
            assertTrue(state.painted, "no paint received")
            assertEquals(0xFFFF0000.toInt(), state.firstPixel, "expected red background pixel")
            assertEquals("CEF KMP", state.title)
            assertTrue(state.address.startsWith("data:text/html"), "unexpected address: ${state.address}")
            assertTrue(state.errors.isEmpty(), "load errors: ${state.errors}")

            assertTrue(browser.executeJavaScript("document.title = 'Updated by JS'"))
            pumpUntil(10_000) { state.title == "Updated by JS" }
            assertEquals("Updated by JS", state.title)

            browser.getHost().close()
            pumpUntil(10_000) { state.closed }
            assertTrue(state.closed, "onBeforeClose was not called")
        } finally {
            CefRuntime.shutdown()
        }
    }

    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean) {
        val iterations = (timeoutMs / 5).toInt()
        var remaining = iterations
        while (!condition() && remaining > 0) {
            CefRuntime.doMessageLoopWork()
            usleep(5_000u)
            remaining--
        }
        CefRuntime.doMessageLoopWork()
    }
}
