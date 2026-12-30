# `cef-kmp`

Kotlin Multiplatform binding for the CEF 158 C API (`158.0.7+g8900448+chromium-158.0.8127.108`),
targeting **JVM** and Kotlin/Native desktop targets (`macosArm64`, `macosX64`, `linuxX64`,
`linuxArm64`, `mingwX64`).

The public API lives in `commonMain` (`cn.enaium.cef`); both backends implement it:

- **JVM** (`jvmMain`): JNA 5.19.1. `libcef` is loaded at runtime with `NativeLibrary`; no JNI
  library is built. Struct offsets and vtable indices are hard-coded per platform/host OS
  (verified against CEF 158 headers with `offsetof` probes).
- **Native** (`nativeMain`): Kotlin/Native cinterop against the CEF C API headers plus a tiny
  static C shim (`libcef_loader.a`) that wraps `dlopen`/`LoadLibrary` and resolves the CEF entry
  points. `libcef` is never a link-time dependency.

## Distribution layout

The Gradle build prepares CEF per platform (see root README for tasks):

```
cef-kmp/build/cef/<platform>/dist/
  include/                                  CEF headers (cinterop)
  Release/                                  libcef / framework (macOS) + staged resources (Windows/Linux)
  Resources/                                raw distribution resources (kept for reference on Windows/Linux)
  cef_helper(.exe)                          built by :cef-kmp:buildCefHelper<Platform>
```

`:cef-kmp:prepareCef<Platform>` runs `:cef-kmp:stageCefResources<Platform>` on Windows/Linux, which
copies `Resources/*` into `Release/`. CEF 158 loads `icudtl.dat` and the `.pak`/locale files from
the directory containing `libcef`, not from `CefSettings.resources_dir_path`; the runtime validates
`Release/icudtl.dat` and fails with an actionable message if a raw distribution was not staged.

Runtime directory resolution:

- JVM: `-Dcef.dist.dir` then `CEF_DIST`.
- Native: `CEF_DIST`.
- Or call `CefRuntime.load(distDir)` directly. `ensureCefLoaded()` applies the defaults above.

The helper executable path defaults to `<dist>/cef_helper(.exe)`; bundled CEF frameworks,
resources and locales are resolved relative to `<dist>`:

- macOS: `main_bundle_path` is synthesized for bare JVM launches (see root README) and framework
  directory defaults to `Release/Chromium Embedded Framework.framework`.
- Windows/Linux: `resources_dir_path` defaults to `<dist>/Release` and `locales_dir_path` to
  `<dist>/Release/locales` (resources staged beside `libcef`; override via `CefSettings` if needed);
  cache directory defaults to a per-user application-data directory.

## Maven publishing

`:cef-kmp` uses the Vanniktech Maven Publish plugin (`com.vanniktech.maven.publish`), not
Gradle's built-in `maven-publish` plugin. Its `build.gradle.kts` contains the `mavenPublishing`
coordinates/POM block, and `gradle.properties` holds the shared POM metadata. Run
`./gradlew :cef-kmp:publishToMavenLocal` to publish directly to `~/.m2/repository`.

The root `kotlinMultiplatform` publication attaches one LZMA2 maximum-level `.7z` CEF runtime
release per platform (`macosarm64`, `macosx64`, `linux64`, `linuxarm64`, `windows64`), so the
local Maven directory contains `cef-kmp-<version>-<platform>.7z` files alongside the POM and
module metadata. Windows/Linux archives contain the staged resources inside `Release/`; macOS
archives keep the CEF framework layout. `:cef-kmp:packCefRelease<Platform>` and
`:cef-kmp:packCefReleases` build the archives independently under `cef-kmp/build/cef-attachments/`.

## Public API

| Type | Purpose |
| --- | --- |
| `CefRuntime` | `load`, `apiHash`, `executeProcess`, `initialize`, `startDedicatedMessageLoop`, `doMessageLoopWork`, `startMessagePump` / `stopMessagePump`, `shutdown`, `getExitCode`, `isLoaded`, `isInitialized`, `loadedDistDir`. |
| `ensureCefLoaded()` / `cefDefaultDistDir()` | Convenience loading using `CEF_DIST` / `-Dcef.dist.dir`. |
| `CefBrowsers.createBrowser(...)` | Creates an off-screen browser. Returns `false` on failure. |
| `CefBrowser` / `CefFrame` | Browser navigation (`loadUrl`, `goBack`, `goForward`, `reload`, `stopLoad`, `executeJavaScript`, `getUrl`, `isMain`, `loadUrl`, `close`), `getHost()`. |
| `CefBrowserHost` | `close(forceClose)`, `setFocus`, `resize`, `sendKeyEvent`, `sendMouseClickEvent`, `sendMouseMoveEvent`, `sendMouseWheelEvent`, zoom, frame rate, audio mute, fullscreen queries. |
| `CefClient` | Callbacks: view rect/screen info, `onPaint`, lifecycle (`onAfterCreated`, `onBeforeClose`, popup cancel), display (`onTitleChange`, `onAddressChange`, `onConsoleMessage`, fullscreen), load state (`onLoadingStateChange`, `onLoadStart`, `onLoadEnd`, `onLoadError`). |
| `CefApp` | Command line processing, context initialization, child-process launch, schedule-message-pump-work. |
| `CefSettings` / `CefBrowserSettings` / `CefWindowInfo` | Plain Kotlin configuration mapped to the corresponding CEF structs. |
| `CefKeyEvent`, `CefMouseButton`, `CefEventFlags`, `CefKeyCodes` | Input helpers. |

`CefPaintBuffer.copyPixelsToArgb(...)` converts CEF's BGRA paint buffer into packed ARGB
(`0xAARRGGBB`) `IntArray`s. On all supported little-endian targets this is a direct bulk copy.

### Lifecycle and threading

```kotlin
ensureCefLoaded()
val exitCode = CefRuntime.executeProcess(arrayOf("app")) // -1 in the browser process
if (exitCode >= 0) return exitCode
CefRuntime.initialize(CefSettings())                      // main thread
```

- `CefClient` callbacks are invoked on CEF browser-process threads (the message-loop thread).
- `CefRuntime.shutdown()` must be called after all browsers are closed.
- `startDedicatedMessageLoop(settings, app)` is the GUI-toolkit integration entry point. CEF
  requires its UI thread to be the process main application thread:
  - On macOS it initializes CEF on the main thread and installs a main-run-loop `CFRunLoopTimer`
    that calls `doMessageLoopWork` every 10 ms. On the JVM, calls from other threads are
    marshalled to the main CFRunLoop and AWT's AppKit main thread is initialized first when
    available and non-headless; on Native the caller must be on the main thread.
  - On Windows/Linux it initializes on the calling (main) thread with
    `multi_threaded_message_loop = true`, letting CEF run its own message-loop thread.
  - Despite the historical name, no dedicated CEF UI thread is created on macOS.
- `startMessagePump()` installs a `CFRunLoopTimer` on the main run loop (macOS only; no-op
  elsewhere) for apps that run a main run loop themselves.
- On Windows/Linux, `CefSettings` defaults to the multi-threaded message loop unless
  `externalMessagePump = true` or `multiThreadedMessageLoop = false` is set. On macOS only
  external pumping is supported (`multiThreadedMessageLoop = true` throws). Disabling both
  loops is rejected because CEF's main-thread `cef_run_message_loop` is not exposed.

### Defaults

- `noSandbox = true`, `windowlessRenderingEnabled = true`.
- `disableSignalHandlers = true` by default; the JVM backend always forces it so the JVM keeps
  ownership of POSIX signal handlers (safepoint polling / implicit null checks).
- On macOS both backends append `--use-mock-keychain` before user command-line processing so
  Chromium never blocks on a login keychain prompt.

## Native backend notes

- `src/nativeInterop/cinterop/cef.def` + `cef_all.h` compile the CEF C API headers with
  `CEF_API_VERSION=999999` (experimental API hash used before any other call).
- `native/cef_loader.c` exports `cef_kmp_load_library`, `cef_kmp_api_hash`,
  `cef_kmp_execute_process`, `cef_kmp_initialize`, `cef_kmp_shutdown`,
  `cef_kmp_do_message_loop_work`, `cef_kmp_browser_host_create_browser`,
  `cef_kmp_string_userfree_free`, `cef_kmp_mkdir`, `cef_kmp_current_module`, and the macOS
  CFRunLoop pump helpers. The static archive is passed to cinterop with
  `-libraryPath ... -staticLibrary libcef_loader.a` when a compatible toolchain is available.
- `helper/cef_helper.c` is a header-free subprocess helper; it finds the CEF library relative to
  its own executable directory (or `CEF_KMP_LIBRARY_PATH`), calls `cef_api_hash` and
  `cef_execute_process`.
- Offsets for `cef_window_info_t` and `cef_main_args_t` differ per OS and are built manually in
  `CefRuntimeNative.kt` (macOS 96 bytes, Windows 112, Linux 88; see the CEF
  `cef_types_{mac,win,linux}.h` headers).
- Frame references returned by `cef_browser_get_main_frame` are owned; `CefFrame` wrappers release
  them via `close()`/Cleaner-style cleanup. Borrowed frames passed to callbacks are not released.

## Smoke tests

```bash
./gradlew :cef-kmp:jvmCefSmoke                       # JVM main thread, manual pump
CEF_SMOKE_THREAD=1 ./gradlew :cef-kmp:jvmCefSmoke    # JVM worker thread
CEF_SMOKE_DEDICATED=1 ./gradlew :cef-kmp:jvmCefSmoke # JVM startDedicatedMessageLoop integration
./gradlew :cef-kmp:macosArm64Test                    # Native (host target) OSR test
```

The smoke tests initialize CEF in off-screen mode, load a data URL, verify the painted background
pixel, title/address callbacks, JavaScript title update, close the browser, and shut CEF down.
`CefJvmSmoke` lives in `src/jvmTest`; `CefNativeSmokeTest` in `src/nativeTest`.

## Known limitations

- Windowed (non-OSR) browser hosting is not part of the binding; only off-screen rendering is
  implemented.
- Popup browsers (`window.open` / `target="_blank"`) are always canceled because one `CefClient`
  tracks a single browser; `CefClient.onBeforePopup` is a notification hook for handling the
  target URL yourself.
- Creating browsers before `CefRuntime.initialize` returns fails/throws via `createBrowser`'s
  initialization check.
- Native browser creation must happen while the message loop is running (manual pump,
  multi-threaded loop, or the main-run-loop pump installed by `startDedicatedMessageLoop`).
- Cross-compiling Native **executables** for another OS requires a C cross compiler for that
  target to build the helper and loader shim.
