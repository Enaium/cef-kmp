# `compencil`

Compencil 0.1.6 desktop component that embeds an off-screen CEF browser. Targets the **JVM** and
Kotlin/Native desktop targets (`macosArm64`, `macosX64`, `linuxX64`, `linuxArm64`, `mingwX64`).
Depends on `:cef-kmp`, Compencil runtime/UI/graphics/geometry, and applies the Compencil compiler
plugin (`cn.enaium.compencil.compiler`).

## API

`cn.enaium.cef.compencil.CefBrowserController`

| Member | Description |
| --- | --- |
| `title`, `url`, `isLoading`, `canGoBack`, `canGoForward`, `isReady` | Compencil observable page state updated from CEF callbacks. |
| `frameCount` | Number of frames published to the current pool. |
| `framePool` | Current `OffscreenFramePool` (`BGRA8`, CPU-backed `ImageBitmap` slots), recreated when the host size changes; `null` before first layout/dispose. |
| `browser` | Current `cn.enaium.cef.CefBrowser`, or `null`. |
| `onConsoleMessage`, `onBrowserCreated` | Optional hooks. |
| `loadUrl`, `goBack`, `goForward`, `reload`, `stopLoad`, `executeJavaScript`, `getMainFrame` | Navigation/scripting helpers. |

`cn.enaium.cef.compencil.CefBrowser(modifier, controller, url)`

- Tracks its size with `Modifier.onSizeChanged`; `CefBrowserController.onViewSizeChanged`
  creates a matching `OffscreenFramePool` and resizes the CEF browser.
- CEF's `onPaint` copies the BGRA paint buffer directly into the pooled CPU `ImageBitmap`'s
  `pixels` array (little-endian BGRA bytes equal packed `0xAARRGGBB`, Compencil's
  `ImageBitmap` layout) and publishes the frame; no extra conversion buffer is allocated.
- Displays frames with `ExternalSurface(..., contentScale = ContentScale.FillBounds)`, which
  works for both JVM/Compenci SDL and native Compencil hosts because frame publication invalidates
  drawing through `UiComposition.externalFrameDispatcher`.
- Forwards pointer press/move/release/enter/exit with double-click detection, wheel deltas via
  `Modifier.nestedScroll` (`NestedScrollSource.Wheel`), and keyboard events with modifier state
  and Windows virtual-key mapping. Pointer/wheel coordinates are converted from layout pixels to
  DIPs using `LocalDensity`, and `CefScreenInfo.deviceScaleFactor` carries the density so CEF's
  paint buffer matches the physical surface size.
- Calls `controller.dispose()` when it leaves the composition.

## Usage

CEF must be loaded and initialized before composing `CefBrowser`. Both JVM and Native desktop
hosts use `CefRuntime.startDedicatedMessageLoop` before entering the SDL loop. On macOS this must
run on the main application thread (the JVM sample passes `-XstartOnFirstThread`; Native `main` is
already main): CEF initializes on the main thread and is pumped by a main-run-loop timer. On
Windows/Linux it initializes on the calling main thread with CEF's multi-threaded message loop:

```kotlin
fun main() {
    ensureCefLoaded()
    check(CefRuntime.startDedicatedMessageLoop(CefSettings(windowlessRenderingEnabled = true)))
    try {
        loadDesktopTextEngine().use { engine ->
            val app = SdlApplication()
            app.run(WindowConfig("CEF + Compencil", 1100, 760)) {
                CompositionLocalProvider(LocalTextEngine provides (engine ?: BitmapTextEngine)) {
                    val controller = remember { CefBrowserController() }
                    Box(Modifier.fillMaxSize()) {
                        CefBrowser(controller, url = "https://example.com", modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    } finally {
        CefRuntime.shutdown()
    }
}
```

The Compencil compiler Gradle plugin must be applied to modules containing `@Composable`
functions that call `CefBrowser`:

```kotlin
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compencil.compiler)
}
```

On the JVM, SDL requires `-XstartOnFirstThread` on macOS; the sample `run` task adds it
automatically, making the Java main thread the process main thread. Both SDL and CEF then share
that main thread: SDL owns the event loop, while `CefRuntime.startDedicatedMessageLoop` installs
the main `CFRunLoopTimer` that drives CEF. On Native the SDL loop also runs on the main thread and
the same timer pump is used. (Despite the historical name, no dedicated CEF UI thread is used on
macOS; CEF 158 requires its UI thread to be the main application thread.)

## Samples

Both samples target JVM and the five desktop Native platforms.

- `samples/pure`: headless CEF usage (no Compencil UI), JVM + Native (`commonMain`). Loads a data
  URL, verifies the painted frame and JavaScript title update, and writes
  `build/output/pure-screenshot.ppm` (640×400).
- `samples/visual`: SDL/Compencil desktop window with a Material 3 toolbar (Back/Forward/Stop or
  Reload/Home, address field, Go), quick-link buttons (Google, WebGL 1/2, WebGL Report, WebGPU,
  Chart.js, WASM, HTML5test), a page info panel (title, URL, ready/loading/frames/pool, zoom
  slider with -/100%/+ buttons, mute checkbox), a bottom status bar and the `CefBrowser`
  component. Shared desktop source lives in `src/desktopMain` and is attached to `jvmMain` and
  `nativeMain`.

```bash
./gradlew :compencil:samples:pure:jvmRun
./gradlew :compencil:samples:pure:runDebugExecutableMacosArm64

CEF_SAMPLE_SMOKE=1 ./gradlew :compencil:samples:visual:jvmRun
CEF_SAMPLE_SMOKE=1 ./gradlew :compencil:samples:visual:runDebugExecutableMacosArm64
```

The samples use the Kotlin Multiplatform plugin's built-in tasks (no custom run tasks):
`jvmRun` executes on the JVM, and `runDebugExecutable<HostTarget>` links and runs the native
executable (`MacosArm64` on Apple Silicon, `MacosX64`, `LinuxX64`, `LinuxArm64`, or `MingwX64`).
The sample build scripts only add `:cef-kmp:prepareCefHost` as a dependency of those built-in run
tasks; runtime placement is still automatic instead of setting `CEF_DIST`.

 `CEF_SAMPLE_SMOKE=1` waits for the page to load and prints the page title/URL. Visual page tests
 also support `CEF_SAMPLE_URL`, `CEF_SAMPLE_WAIT_MS`, `CEF_SAMPLE_TIMEOUT_MS`,
 `CEF_SAMPLE_PROBE` (Web API probe compiled to JSON), `CEF_SAMPLE_SCREENSHOT` (saves the
 latest CEF view frame as a binary PPM file) and `CEF_SAMPLE_WINDOW_SCREENSHOT` (reads the
 last presented SDL frame via `SdlApplication.readPixels()` and saves the full Compencil window
 including toolbar, embedded CEF view, side panel and status bar as a binary PPM file).

All Compencil samples (JVM and Native) automatically place the CEF runtime under
`build/cef-runtime/<platform>-<version>` (or `CEF_SAMPLE_RUNTIME_DIR` when set) at startup:
they resolve `CEF_DIST` first, then an already placed runtime, then a nearby CEF distribution
(`cef-kmp/build/cef/<platform>/dist`, `cef`, ...), and finally a matching
`cef-kmp-*-<platform>.7z` Maven attachment extracted with the 7-Zip CLI. Native placement
preserves the macOS framework symlinks (`cp -a`) and stages raw `Resources/` beside `libcef`
when the source distribution was not prepared by Gradle.

### Safe close

`CefBrowserController` disposal navigates the main frame to `about:blank` and closes the browser
from a deferred coroutine task after that load completes. CEF 158 can trap in the browser process
when an Alloy/OSR browser is torn down directly on certain pages (observed on
`https://www.google.com/`); closing after an `about:blank` load avoids that path.

## Verification and limitations

- Verified on macOS arm64: JVM and `macosArm64` visual samples paint `CEF + Compencil` in the
  SDL window; JVM and `macosArm64` pure samples print titles/URL and write the PPM screenshot.
- `mingwX64` visual/pure executables and the native smoke test run on Windows 10 (AMD Radeon 780M
  ANGLE/D3D11), including WebGL 1/2, WebGL Report, WebGPU Report, Chart.js, Wasm, Web Audio and
  HTML5test pages; full-window screenshots (1320x820, toolbar/CEF view/side panel/status bar)
  are captured through `CEF_SAMPLE_WINDOW_SCREENSHOT`. CEF runtime resources are staged beside
  `libcef.dll`. `linuxX64`/`linuxArm64` Kotlin compilation succeeds; linking Linux executables
  from macOS requires a Linux-target C cross compiler for `cef_helper` and `libcef_loader.a`.
- Keyboard character generation assumes a US layout; Compencil's `KeyEvent` does not expose
  native keycodes or text codepoints, so `nativeKeyCode` is sent as `0`.
- Resizing recreates the `OffscreenFramePool` and drops frames that arrive for the previous size.
- Popup browsers are always canceled because one `CefClient` tracks a single browser.
- Pointer modifiers (Shift/Ctrl/Alt/Meta) are tracked from keyboard events received by the
  focused browser; modifier keys pressed before the browser gains focus are not known to mouse
  events until the next key event.
