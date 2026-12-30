@file:OptIn(androidx.compose.runtime.tooling.ComposeToolingApi::class)

package cn.enaium.cef.samples.compose.visual

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import cn.enaium.cef.CefLogSeverity
import cn.enaium.cef.CefRuntime
import cn.enaium.cef.CefSettings
import cn.enaium.cef.compose.CefBrowser
import cn.enaium.cef.compose.CefBrowserController
import cn.enaium.cef.samples.runtime.sampleEnsureCefRuntime
import kotlinx.coroutines.delay
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO

private const val HOME_PAGE = "data:text/html," +
    "<html><head><title>CEF + Compose</title></head>" +
    "<body style='margin:0;font-family:-apple-system,Segoe UI,sans-serif;" +
    "background:linear-gradient(135deg,%231e3a8a,%237c3aed);color:white;" +
    "display:flex;align-items:center;justify-content:center;height:100vh'>" +
    "<div style='text-align:center'>" +
    "<h1 style='font-size:48px;margin:0 0 12px'>CEF + Compose</h1>" +
    "<p style='font-size:20px;opacity:.9;margin:0 0 24px'>Off-screen Chromium rendered inside Compose Desktop</p>" +
    "<button style='font-size:18px;padding:12px 28px;border-radius:999px;border:0;" +
    "background:white;color:%231e3a8a;cursor:pointer' " +
    "onclick=\"document.getElementById('msg').textContent='Clicked at '+new Date().toLocaleTimeString()\">Click me</button>" +
    "<p id='msg' style='margin-top:18px;min-height:24px'></p>" +
    "</div></body></html>"

private val QUICK_LINKS = listOf(
    "Google" to "https://www.google.com/",
    "WebGL 1" to "https://get.webgl.org/",
    "WebGL 2" to "https://get.webgl.org/webgl2/",
    "WebGL Report" to "https://webglreport.com/?v=2",
    "WebGPU" to "https://webgpureport.org/",
    "Chart.js" to "https://www.chartjs.org/",
    "WASM" to "https://wasm-feature-detect.surma.technology/",
    "HTML5test" to "https://html5test.com/",
)

private const val PROBE_PREFIX = "__CEF_PROBE__"

/**
 * Runs in the loaded page and reports the browser capabilities used by the
 * visual page tests. Results are sent back through `console.log` because the
 * CEF C API executes JavaScript without returning a value.
 */
private val PROBE_SCRIPT = """
(async () => {
  const out = {};
  const check = async (name, fn) => {
    try { out[name] = await fn(); }
    catch (e) { out[name] = { error: String(e && e.message || e) }; }
  };
  out.title = document.title;
  out.url = location.href;
  out.readyState = document.readyState;
  out.userAgent = navigator.userAgent;
  out.devicePixelRatio = window.devicePixelRatio;
  out.viewport = [window.innerWidth, window.innerHeight];
  out.bodyTextLength = ((document.body && document.body.innerText) || '').length;
  out.images = document.images.length;
  out.canvases = document.querySelectorAll('canvas').length;
  await check('canvas2d', () => {
    const canvas = document.createElement('canvas');
    canvas.width = 32; canvas.height = 32;
    const ctx = canvas.getContext('2d');
    if (!ctx) return { supported: false };
    ctx.fillStyle = '#ff3355';
    ctx.fillRect(0, 0, 32, 32);
    const px = ctx.getImageData(16, 16, 1, 1).data;
    return { supported: true, pixel: [px[0], px[1], px[2], px[3]] };
  });
  const probeWebGL = (type) => {
    const canvas = document.createElement('canvas');
    canvas.width = 16; canvas.height = 16;
    const gl = canvas.getContext(type);
    if (!gl) return { supported: false };
    const ext = gl.getExtension('WEBGL_debug_renderer_info');
    gl.clearColor(0.2, 0.4, 0.6, 1);
    gl.clear(gl.COLOR_BUFFER_BIT);
    const px = new Uint8Array(4);
    gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
    return {
      supported: true,
      version: gl.getParameter(gl.VERSION),
      shadingLanguage: gl.getParameter(gl.SHADING_LANGUAGE_VERSION),
      vendor: ext ? gl.getParameter(ext.UNMASKED_VENDOR_WEBGL) : gl.getParameter(gl.VENDOR),
      renderer: ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER),
      pixel: [px[0], px[1], px[2], px[3]],
      contextLost: gl.isContextLost()
    };
  };
  await check('webgl1', () => probeWebGL('webgl') || probeWebGL('experimental-webgl'));
  await check('webgl2', () => probeWebGL('webgl2'));
  await check('webgpu', async () => {
    if (!navigator.gpu) return { supported: false };
    const timeout = {};
    const adapter = await Promise.race([
      navigator.gpu.requestAdapter(),
      new Promise(resolve => setTimeout(() => resolve(timeout), 2500)),
    ]);
    return { supported: true, adapter: !!adapter, timedOut: adapter === timeout };
  });
  await check('webassembly', async () => {
    if (typeof WebAssembly === 'undefined') return { supported: false };
    const bytes = new Uint8Array([0,97,115,109,1,0,0,0,1,5,1,96,0,1,127,3,2,1,0,7,5,1,1,102,0,0,10,6,1,4,0,65,42,11]);
    const instance = await WebAssembly.instantiate(bytes);
    return { supported: true, result: instance.instance.exports.f() };
  });
  await check('audio', () => {
    if (typeof AudioContext === 'undefined') return { supported: false };
    const context = new AudioContext();
    const result = { supported: true, sampleRate: context.sampleRate, state: context.state };
    context.close();
    return result;
  });
  await check('storage', () => {
    localStorage.setItem('__cef_probe', 'ok');
    const value = localStorage.getItem('__cef_probe');
    localStorage.removeItem('__cef_probe');
    return { localStorage: value === 'ok', indexedDB: typeof indexedDB !== 'undefined' };
  });
  await check('webrtc', () => ({
    peerConnection: typeof RTCPeerConnection !== 'undefined',
    getUserMedia: !!(navigator.mediaDevices && navigator.mediaDevices.getUserMedia)
  }));
  await check('websocket', () => ({ supported: typeof WebSocket !== 'undefined' }));
  await check('fetch', async () => {
    const target = location.protocol === 'http:' || location.protocol === 'https:'
      ? location.href
      : 'data:text/plain,cef';
    const timeout = {};
    const response = await Promise.race([
      (async () => {
        const r = await fetch(target, { cache: 'no-store' });
        return { status: r.status, ok: r.ok, bytes: (await r.arrayBuffer()).byteLength };
      })(),
      new Promise(resolve => setTimeout(() => resolve(timeout), 2500)),
    ]);
    if (response === timeout) return { supported: true, timedOut: true };
    return { supported: true, ...response };
  });
  await check('css', () => ({
    flex: CSS.supports('display', 'flex'),
    grid: CSS.supports('display', 'grid'),
    backdropFilter: CSS.supports('backdrop-filter', 'blur(1px)'),
    aspectRatio: CSS.supports('aspect-ratio', '1 / 1')
  }));
  console.log('__CEF_PROBE__' + JSON.stringify(out));
})().catch(e => console.log('__CEF_PROBE__' + JSON.stringify({ fatal: String(e) })));
"""

private fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

private fun saveWindowScreenshot(window: ComposeWindow?, file: File) {
    if (window == null) {
        System.err.println("Cannot save window screenshot: window not available (${file.absolutePath})")
        return
    }
    file.absoluteFile.parentFile?.mkdirs()
    val image = window.captureContentToImage()
    if (image == null) {
        System.err.println("Cannot save window screenshot: capture returned null (${file.absolutePath})")
        return
    }
    ImageIO.write(image, "png", file)
    println("CEF + Compose window screenshot: ${file.absolutePath} (${image.width}x${image.height})")
}

private fun saveScreenshot(image: ImageBitmap?, file: File) {
    if (image == null) {
        System.err.println("Cannot save screenshot: no painted frame yet (${file.absolutePath})")
        return
    }
    file.absoluteFile.parentFile?.mkdirs()
    val pixels = image.toPixelMap()
    val buffered = BufferedImage(pixels.width, pixels.height, BufferedImage.TYPE_INT_ARGB)
    buffered.setRGB(0, 0, pixels.width, pixels.height, pixels.buffer, pixels.bufferOffset, pixels.stride)
    ImageIO.write(buffered, "png", file)
    println("CEF + Compose screenshot: ${file.absolutePath} (${pixels.width}x${pixels.height})")
}

fun main() {
    sampleEnsureCefRuntime()
    val cacheDir = File(System.getProperty("java.io.tmpdir"), "cef-kmp-compose-visual-${ProcessHandle.current().pid()}")
    cacheDir.mkdirs()
    val initialized = CefRuntime.startDedicatedMessageLoop(
        CefSettings(
            windowlessRenderingEnabled = true,
            rootCachePath = cacheDir.absolutePath,
            logFile = File(cacheDir, "debug.log").absolutePath,
            logSeverity = CefLogSeverity.Warning,
        ),
    )
    check(initialized) { "CEF initialization failed (exit=${CefRuntime.getExitCode()})" }
    try {
        runApp(cacheDir)
    } finally {
        CefRuntime.shutdown()
    }
}

private fun runApp(cacheDir: File) {
    val smoke = env("CEF_SAMPLE_SMOKE") != null
    val initialUrl = env("CEF_SAMPLE_URL") ?: HOME_PAGE
    val waitMs = env("CEF_SAMPLE_WAIT_MS")?.toLongOrNull()?.coerceAtLeast(0) ?: 1_200L
    val screenshotFile = env("CEF_SAMPLE_SCREENSHOT")?.let(::File)
    val windowScreenshotFile = env("CEF_SAMPLE_WINDOW_SCREENSHOT")?.let(::File)
    val probeEnabled = env("CEF_SAMPLE_PROBE") != null
    val consoleErrors = AtomicInteger()
    val probeResult = AtomicReference<String?>(null)

    application {
        val closeApp: () -> Unit = { exitApplication() }
        val controller = remember { CefBrowserController() }
        val windowRef = remember { AtomicReference<ComposeWindow?>(null) }
        var address by remember { mutableStateOf(initialUrl) }
        var zoom by remember { mutableStateOf(0f) }
        var muted by remember { mutableStateOf(false) }

        LaunchedEffect(controller) {
            controller.onConsoleMessage = { level, message, source, line ->
                if (message.startsWith(PROBE_PREFIX)) {
                    probeResult.set(message.removePrefix(PROBE_PREFIX))
                }
                if (level >= 4) consoleErrors.incrementAndGet()
                println("[console:$level] $message ($source:$line)")
            }
        }
        val hasFrame = controller.frameCount > 0
        LaunchedEffect(
            controller,
            hasFrame,
            controller.isReady,
            controller.isLoading,
            controller.url,
        ) {
            if (!smoke) return@LaunchedEffect
            if (!controller.isReady || !hasFrame || controller.isLoading) return@LaunchedEffect
            val loadedUrl = controller.url
            if (loadedUrl.isBlank() || loadedUrl == "about:blank") return@LaunchedEffect
            delay(waitMs)
            if (probeEnabled) {
                probeResult.set(null)
                controller.executeJavaScript(PROBE_SCRIPT)
                var waited = 0L
                while (probeResult.get() == null && waited < 8_000L) {
                    delay(100)
                    waited += 100
                }
            }
            delay(250)
            screenshotFile?.let { saveScreenshot(controller.latestFrame, it) }
            windowScreenshotFile?.let { saveWindowScreenshot(windowRef.get(), it) }
            println(
                "CEF + Compose page: title='${controller.title}', url='${controller.url}', " +
                    "frames=${controller.frameCount}, frame=${controller.latestFrame?.width}x${controller.latestFrame?.height}, " +
                    "consoleErrors=${consoleErrors.get()}",
            )
            if (probeEnabled) {
                println("CEF + Compose probe: ${probeResult.get() ?: "<timeout after 8000ms>"}")
            }
            closeApp()
        }

        // Watchdog so smoke tests terminate even if a page never finishes loading.
        LaunchedEffect(controller) {
            if (!smoke) return@LaunchedEffect
            val timeoutMs = env("CEF_SAMPLE_TIMEOUT_MS")?.toLongOrNull()?.coerceAtLeast(1_000L) ?: 45_000L
            delay(timeoutMs)
            println(
                "CEF + Compose timeout: title='${controller.title}', url='${controller.url}', " +
                    "ready=${controller.isReady}, loading=${controller.isLoading}, frames=${controller.frameCount}",
            )
            screenshotFile?.let { saveScreenshot(controller.latestFrame, it) }
            closeApp()
        }

        fun applyZoom(next: Float) {
            val value = next.coerceIn(-3f, 3f)
            zoom = value
            controller.browser?.getHost()?.setZoomLevel(value.toDouble())
        }

        Window(
            onCloseRequest = closeApp,
            title = "CEF + Compose",
            state = rememberWindowState(width = 1320.dp, height = 820.dp),
        ) {
            windowRef.set(window)
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(onClick = { controller.goBack() }, enabled = controller.canGoBack) {
                                Text("Back")
                            }
                            Button(onClick = { controller.goForward() }, enabled = controller.canGoForward) {
                                Text("Forward")
                            }
                            Button(onClick = {
                                if (controller.isLoading) controller.stopLoading() else controller.reload()
                            }) {
                                Text(if (controller.isLoading) "Stop" else "Reload")
                            }
                            Button(onClick = {
                                address = HOME_PAGE
                                controller.loadUrl(HOME_PAGE)
                            }) {
                                Text("Home")
                            }
                            OutlinedTextField(
                                value = address,
                                onValueChange = { address = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                            )
                            Button(onClick = { controller.loadUrl(address) }) {
                                Text("Go")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Quick links:", style = MaterialTheme.typography.labelMedium)
                            for ((label, url) in QUICK_LINKS) {
                                TextButton(onClick = {
                                    address = url
                                    controller.loadUrl(url)
                                }) {
                                    Text(label)
                                }
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth().weight(1f)) {
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                CefBrowser(
                                    controller = controller,
                                    url = initialUrl,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Surface(
                                modifier = Modifier.width(250.dp).fillMaxHeight(),
                                tonalElevation = 2.dp,
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Page", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Title: ${controller.title.ifBlank { "-" }.take(80)}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        "URL: ${controller.url.ifBlank { "-" }.take(180)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text("Ready: ${controller.isReady}", style = MaterialTheme.typography.bodySmall)
                                    Text("Loading: ${controller.isLoading}", style = MaterialTheme.typography.bodySmall)
                                    Text("Frames: ${controller.frameCount}", style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        "Bitmap: ${controller.latestFrame?.let { "${it.width}x${it.height}" } ?: "-"}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text("Zoom: ${"%.1f".format(zoom)}", style = MaterialTheme.typography.bodySmall)
                                    Slider(
                                        value = zoom,
                                        onValueChange = ::applyZoom,
                                        valueRange = -3f..3f,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Button(onClick = { applyZoom(zoom - 0.5f) }) { Text("-") }
                                        Button(onClick = { applyZoom(0f) }) { Text("100%") }
                                        Button(onClick = { applyZoom(zoom + 0.5f) }) { Text("+") }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Checkbox(
                                            checked = muted,
                                            onCheckedChange = {
                                                muted = it
                                                controller.browser?.getHost()?.setAudioMuted(it)
                                            },
                                        )
                                        Text("Mute audio", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }

                        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Text(
                                    "Status: ${if (controller.isLoading) "loading" else if (controller.isReady) "ready" else "starting"}",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Text(
                                    "Title: ${controller.title.ifBlank { "-" }.take(60)}",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Text(
                                    "Viewport: ${controller.latestFrame?.width ?: 0}x${controller.latestFrame?.height ?: 0}",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
