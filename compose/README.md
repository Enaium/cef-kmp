# `compose`

Compose Multiplatform (Desktop, JVM only) UI component that embeds an off-screen CEF browser.
Depends on `:cef-kmp` (JVM/JNA backend) and Compose Multiplatform 1.13.0.

## API

`cn.enaium.cef.compose.CefBrowserController`

| Member | Description |
| --- | --- |
| `title`, `url`, `isLoading`, `canGoBack`, `canGoForward`, `isReady` | Compose-observable page state updated from CEF callbacks. |
| `frameCount` | Number of painted frames; useful for smoke tests. |
| `latestFrame` | Latest painted `ImageBitmap`, or `null` before the first paint / after close. |
| `browser` | Current `cn.enaium.cef.CefBrowser`, or `null`. |
| `onConsoleMessage` | Optional hook for JavaScript console messages. |
| `onBrowserCreated` | Optional hook invoked after the browser exists. |
| `loadUrl(url)`, `goBack()`, `goForward()`, `reload()`, `stopLoad()` | Navigation; `loadUrl` is queued before the browser is created. |
| `executeJavaScript(code)` | Runs script in the main frame. |

`cn.enaium.cef.compose.CefBrowser(modifier, controller, url)`

- Reports its layout size via `onSizeChanged`, resizes the CEF view and creates the browser
  lazily from a `LaunchedEffect`.
- Converts each painted BGRA buffer to a Compose `ImageBitmap` (Skia `BGRA_8888`) and draws it
  with `ContentScale.FillBounds`.
- Forwards mouse press/release/move/enter/exit, double-click counts, wheel scrolling, and
  keyboard events (with modifier flags and Windows virtual-key mapping) to CEF.
- Reports the view rectangle in DIPs and the Compose `LocalDensity` scale factor through
  `CefScreenInfo`, so CEF's HiDPI paint buffer matches the host surface and pointer coordinates are
  converted to DIPs.
- Calls `controller.dispose()` when it leaves the composition (closes the browser).

## Usage

CEF must be loaded and initialized before composing `CefBrowser`. On Compose Desktop, AWT owns
the macOS main thread, so use `CefRuntime.startDedicatedMessageLoop`, which prepares AWT's AppKit
main thread, initializes CEF on the macOS main thread, and pumps CEF from the main run loop:

```kotlin
fun main() {
    ensureCefLoaded()
    check(CefRuntime.startDedicatedMessageLoop(CefSettings(windowlessRenderingEnabled = true)))
    try {
        application {
            val controller = remember { CefBrowserController() }
            Window(onCloseRequest = ::exitApplication, title = "CEF + Compose") {
                CefBrowser(controller, url = "https://example.com", modifier = Modifier.fillMaxSize())
            }
        }
    } finally {
        CefRuntime.shutdown()
    }
}
```

Do **not** pass `-XstartOnFirstThread` to Compose Desktop: Compose 1.13 + AWT hangs with it.
`startDedicatedMessageLoop` installs the macOS `CFRunLoopTimer` pump on the main run loop and
marshals CEF initialization/work/shutdown to the process main thread (CEF 158 requires its UI
thread to be the main application thread; a separate worker thread triggers AppKit/Text Services
Manager `SIGTRAP` crashes on macOS).

## Samples

- `samples/pure` (`src/jvmMain/.../Main.kt`): headless CEF usage (no Compose UI) with the manual
  pump; loads a data URL, verifies a painted frame and JavaScript title update, and writes
  `build/output/pure-screenshot.ppm`.
- `samples/visual` (`src/jvmMain/.../Main.kt`): Compose Desktop window with Back/Forward/Reload/
  Home toolbar, address field, quick-link buttons (Google, WebGL 1/2, WebGL Report, WebGPU,
  Chart.js, WASM, HTML5test), a page info panel (title, URL, ready/loading/frames, zoom slider
  with -/100%/+ buttons, mute checkbox), a bottom status bar, and the `CefBrowser` component.

```bash
./gradlew :compose:samples:pure:jvmRun
CEF_SAMPLE_SMOKE=1 ./gradlew :compose:samples:visual:jvmRun
```

 `CEF_SAMPLE_SMOKE=1` waits for the page to load, prints the page title/URL, and exits. Visual
 page tests also support `CEF_SAMPLE_URL`, `CEF_SAMPLE_WAIT_MS`, `CEF_SAMPLE_TIMEOUT_MS`,
 `CEF_SAMPLE_PROBE`, `CEF_SAMPLE_SCREENSHOT` (CEF view PNG) and `CEF_SAMPLE_WINDOW_SCREENSHOT`
 (full Compose window PNG).

Both JVM samples use the shared sample runtime helper: on startup it places the CEF runtime under
`build/cef-runtime/<platform>-<version>` (or `CEF_SAMPLE_RUNTIME_DIR` if set) by copying
`cef-kmp/build/cef/<platform>/dist` (or another nearby CEF distribution / `.7z` attachment), then
loads it automatically; `CEF_DIST` / `-Dcef.dist.dir` remain explicit overrides.

### Safe close

`CefBrowserController.close()` / composition disposal navigates the main frame to `about:blank`
and closes the browser from a deferred task after that load completes. CEF 158 can trap in the
browser process when an Alloy/OSR browser is torn down directly on certain pages (observed on
`https://www.google.com/`); closing after an `about:blank` load avoids that path.

## Notes and limitations

- Compose Desktop is JVM-only here; generic Compose Multiplatform native/JS targets are not
  supported by this module.
- Pixels are copied into a new `ImageBitmap` on each CEF paint; there is no zero-copy GPU path.
- The component requires CEF off-screen rendering (`windowlessRenderingEnabled = true`, set by
  `CefSettings` default).
- Popup browsers are always canceled; handle `window.open`/`target="_blank"` navigations from the
  page via `onAddressChange`/JavaScript or your own navigation UI.
- Keyboard mapping uses Windows virtual-key codes and assumes a US-layout character mapping for
  generated `Char` events.
