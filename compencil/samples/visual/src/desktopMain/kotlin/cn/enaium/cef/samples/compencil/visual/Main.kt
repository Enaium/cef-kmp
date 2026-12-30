package cn.enaium.cef.samples.compencil.visual

import cn.enaium.cef.CefLogSeverity
import cn.enaium.cef.CefRuntime
import cn.enaium.cef.CefSettings
import cn.enaium.cef.compencil.CefBrowser
import cn.enaium.cef.compencil.CefBrowserController
import cn.enaium.cef.samples.runtime.sampleEnsureCefRuntime
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.graphics.ExternalImageHandle
import cn.enaium.compencil.graphics.RectangleShape
import cn.enaium.compencil.graphics.text.BitmapTextEngine
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.Checkbox
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedTextField
import cn.enaium.compencil.material3.Slider
import cn.enaium.compencil.material3.Surface
import cn.enaium.compencil.material3.TextButton
import cn.enaium.compencil.platform.WindowConfig
import cn.enaium.compencil.platform.sdl.SdlApplication
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.CompositionLocalProvider
import cn.enaium.compencil.runtime.LaunchedEffect
import cn.enaium.compencil.runtime.mutableStateOf
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.thorvg.loadDesktopTextEngine
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.LocalTextEngine
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.fillMaxHeight
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.weight
import cn.enaium.compencil.ui.width
import kotlinx.coroutines.delay
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

private const val HOME_PAGE = "data:text/html," +
    "<html><head><title>CEF + Compencil</title></head>" +
    "<body style='margin:0;font-family:-apple-system,Segoe UI,sans-serif;" +
    "background:linear-gradient(135deg,%231e3a8a,%237c3aed);color:white;" +
    "display:flex;align-items:center;justify-content:center;height:100vh'>" +
    "<div style='text-align:center'>" +
    "<h1 style='font-size:48px;margin:0 0 12px'>CEF + Compencil</h1>" +
    "<p style='font-size:20px;opacity:.9;margin:0 0 24px'>Off-screen Chromium rendered inside a Compencil desktop window</p>" +
    "<button style='font-size:18px;padding:12px 28px;border-radius:999px;border:0;" +
    "background:white;color:%231e3a8a;cursor:pointer' " +
    "onclick=\"document.getElementById('msg').textContent='Clicked at '+new Date().toLocaleTimeString()\">Click me</button>" +
    "<p id='msg' style='margin-top:18px;min-height:22px'></p>" +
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

private class ConsoleState {
    @Volatile var probeResult: String? = null
    @Volatile var errors: Int = 0
}

private data class VisualConfig(
    val initialUrl: String,
    val smoke: Boolean,
    val waitMs: Long,
    val probeEnabled: Boolean,
    val timeoutMs: Long,
    val screenshotPath: String?,
    val windowScreenshotPath: String?,
)

private fun env(name: String): String? = sampleEnv(name)?.takeIf { it.isNotBlank() }

private fun loadConfig(): VisualConfig {
    val url = env("CEF_SAMPLE_URL")
    return VisualConfig(
        initialUrl = url ?: HOME_PAGE,
        smoke = env("CEF_SAMPLE_SMOKE") != null,
        waitMs = env("CEF_SAMPLE_WAIT_MS")?.toLongOrNull()?.coerceAtLeast(0) ?: 1_200L,
        probeEnabled = env("CEF_SAMPLE_PROBE") != null,
        timeoutMs = env("CEF_SAMPLE_TIMEOUT_MS")?.toLongOrNull()?.coerceAtLeast(1_000L) ?: 45_000L,
        screenshotPath = env("CEF_SAMPLE_SCREENSHOT"),
        windowScreenshotPath = env("CEF_SAMPLE_WINDOW_SCREENSHOT"),
    )
}

/**
 * Reads the last presented Compencil composition (toolbar, CEF view, side panel
 * and status bar) from the SDL renderer and saves it as a binary PPM.
 */
private fun saveWindowScreenshot(app: SdlApplication, path: String) {
    val pixels = app.readPixels()
    if (pixels == null) {
        println("CEF + Compencil window screenshot: unavailable ($path)")
        return
    }
    sampleWriteBytes(path, encodePpm(pixels.rgba, pixels.width, pixels.height))
    println("CEF + Compencil window screenshot: $path (${pixels.width}x${pixels.height})")
}

private fun saveCefScreenshot(controller: CefBrowserController, path: String) {
    val lease = controller.framePool?.acquireLatestFrame()
    val image = (lease?.frame?.handle as? ExternalImageHandle.Cpu)?.image
    if (lease != null && image != null) {
        try {
            sampleWriteBytes(path, encodePpm(image.pixels, image.width, image.height))
            println("CEF + Compencil screenshot: $path (${image.width}x${image.height})")
        } finally {
            lease.release()
        }
    } else {
        lease?.release()
        println("CEF + Compencil screenshot: unavailable")
    }
}

fun main() {
    sampleEnsureCefRuntime()
    val config = loadConfig()
    val initialized = CefRuntime.startDedicatedMessageLoop(
        CefSettings(
            windowlessRenderingEnabled = true,
            logSeverity = CefLogSeverity.Warning,
        ),
    )
    check(initialized) { "CEF initialization failed (exit=${CefRuntime.getExitCode()})" }
    try {
        loadDesktopTextEngine().use { engine ->
            val app = SdlApplication()
            app.run(WindowConfig("CEF + Compencil", 1320, 820)) {
                CompositionLocalProvider(LocalTextEngine provides (engine ?: BitmapTextEngine)) {
                    VisualApp(app, config)
                }
            }
        }
    } finally {
        CefRuntime.shutdown()
    }
}

@Composable
private fun VisualApp(app: SdlApplication, config: VisualConfig) {
    val controller = remember { CefBrowserController() }
    val address = remember { mutableStateOf(config.initialUrl) }
    val zoom = remember { mutableStateOf(0f) }
    val muted = remember { mutableStateOf(false) }
    val console = remember { ConsoleState() }

    controller.onConsoleMessage = { level, message, source, line ->
        if (message.startsWith(PROBE_PREFIX)) {
            console.probeResult = message.removePrefix(PROBE_PREFIX)
        }
        if (level >= 4) console.errors += 1
        println("[console:$level] $message ($source:$line)")
    }

    fun applyZoom(next: Float) {
        val value = next.coerceIn(-3f, 3f)
        zoom.value = value
        controller.browser?.getHost()?.setZoomLevel(value.toDouble())
    }

    LaunchedEffect(controller, config) {
        if (!config.smoke) return@LaunchedEffect
        var elapsed = 0L
        while (elapsed < config.timeoutMs) {
            val loaded = controller.isReady &&
                controller.frameCount > 0 &&
                !controller.isLoading &&
                controller.url.isNotBlank() &&
                controller.url != "about:blank"
            if (loaded) break
            delay(100)
            elapsed += 100
        }
        if (elapsed >= config.timeoutMs) {
            println(
                "CEF + Compencil timeout: title='${controller.title}', url='${controller.url}', " +
                    "ready=${controller.isReady}, loading=${controller.isLoading}, frames=${controller.frameCount}",
            )
            config.screenshotPath?.let { saveCefScreenshot(controller, it) }
            config.windowScreenshotPath?.let { saveWindowScreenshot(app, it) }
            app.requestExit()
            return@LaunchedEffect
        }
        delay(config.waitMs)
        if (config.probeEnabled) {
            console.probeResult = null
            controller.executeJavaScript(PROBE_SCRIPT)
            var waited = 0L
            while (console.probeResult == null && waited < 8_000L) {
                delay(100)
                waited += 100
            }
        }
        delay(250)
        println(
            "CEF + Compencil page: title='${controller.title}', url='${controller.url}', " +
                "frames=${controller.frameCount}, pool=${controller.framePool?.size?.width}x${controller.framePool?.size?.height}, " +
                "consoleErrors=${console.errors}",
        )
        if (config.probeEnabled) {
            println("CEF + Compencil probe: ${console.probeResult ?: "<timeout after 8000ms>"}")
        }
        config.screenshotPath?.let { saveCefScreenshot(controller, it) }
        config.windowScreenshotPath?.let { saveWindowScreenshot(app, it) }
        app.requestExit()
    }

    MaterialTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RectangleShape,
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { controller.goBack() }, enabled = controller.canGoBack) {
                        Text("Back")
                    }
                    Button(onClick = { controller.goForward() }, enabled = controller.canGoForward) {
                        Text("Forward")
                    }
                    Button(onClick = {
                        if (controller.isLoading) controller.stopLoad() else controller.reload()
                    }) {
                        Text(if (controller.isLoading) "Stop" else "Reload")
                    }
                    Button(onClick = {
                        address.value = HOME_PAGE
                        controller.loadUrl(HOME_PAGE)
                    }) {
                        Text("Home")
                    }
                    OutlinedTextField(
                        value = address.value,
                        onValueChange = { address.value = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    Button(onClick = { controller.loadUrl(address.value) }) {
                        Text("Go")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = HorizontalArrangement.spacedBy(4.dp),
                ) {
                    Text("Quick links:")
                    for ((label, url) in QUICK_LINKS) {
                        TextButton(onClick = {
                            address.value = url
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
                            url = config.initialUrl,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Surface(
                        modifier = Modifier.width(250.dp).fillMaxHeight(),
                        shape = RectangleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = VerticalArrangement.spacedBy(8.dp),
                        ) {
                            Text("Page")
                            Text("Title: ${controller.title.ifBlank { "-" }.take(60)}")
                            Text("URL: ${controller.url.ifBlank { "-" }.take(120)}")
                            Text("Ready: ${controller.isReady}")
                            Text("Loading: ${controller.isLoading}")
                            Text("Frames: ${controller.frameCount}")
                            Text(
                                "Pool: ${controller.framePool?.size?.let { "${it.width}x${it.height}" } ?: "-"}",
                            )
                            Text("Zoom: ${(zoom.value * 10).roundToInt() / 10.0}")
                            Slider(
                                value = zoom.value,
                                onValueChange = { applyZoom(it) },
                                valueRange = -3f..3f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = HorizontalArrangement.spacedBy(6.dp)) {
                                Button(onClick = { applyZoom(zoom.value - 0.5f) }) { Text("-") }
                                Button(onClick = { applyZoom(0f) }) { Text("100%") }
                                Button(onClick = { applyZoom(zoom.value + 0.5f) }) { Text("+") }
                            }
                            Row(horizontalArrangement = HorizontalArrangement.spacedBy(6.dp)) {
                                Checkbox(
                                    checked = muted.value,
                                    onCheckedChange = {
                                        muted.value = it
                                        controller.browser?.getHost()?.setAudioMuted(it)
                                    },
                                )
                                Text("Mute audio")
                            }
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RectangleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = HorizontalArrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            "Status: ${if (controller.isLoading) "loading" else if (controller.isReady) "ready" else "starting"}",
                        )
                        Text("Title: ${controller.title.ifBlank { "-" }.take(60)}")
                        Text(
                            "Pool: ${controller.framePool?.size?.let { "${it.width}x${it.height}" } ?: "-"}",
                        )
                    }
                }
            }
        }
    }
}

/** Packs 0xAARRGGBB pixels into a binary PPM (P6) image. */
private fun encodePpm(pixels: IntArray, width: Int, height: Int): ByteArray {
    val header = "P6\n$width $height\n255\n".encodeToByteArray()
    val body = ByteArray(width * height * 3)
    for (index in 0 until width * height) {
        val pixel = pixels[index]
        val offset = index * 3
        body[offset] = ((pixel shr 16) and 0xFF).toByte()
        body[offset + 1] = ((pixel shr 8) and 0xFF).toByte()
        body[offset + 2] = (pixel and 0xFF).toByte()
    }
    return header + body
}

/** Packs RGBA bytes into a binary PPM (P6) image. */
private fun encodePpm(rgba: ByteArray, width: Int, height: Int): ByteArray {
    val header = "P6\n$width $height\n255\n".encodeToByteArray()
    val body = ByteArray(width * height * 3)
    for (index in 0 until width * height) {
        val source = index * 4
        val target = index * 3
        body[target] = rgba[source]
        body[target + 1] = rgba[source + 1]
        body[target + 2] = rgba[source + 2]
    }
    return header + body
}
