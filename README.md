# cef-kmp

Kotlin Multiplatform bindings for the [Chromium Embedded Framework](https://bitbucket.org/chromiumembedded/cef)
(C API) plus desktop UI components for two graphics stacks:

| Module | Description |
| --- | --- |
| `cef-kmp` | KMP binding for CEF. JVM backend uses JNA (dynamic `libcef` loading); Native backend uses Kotlin/Native cinterop + a small dynamic-loader shim. Common API for off-screen rendering, browser lifecycle, navigation, JavaScript, input events and runtime lifecycle. |
| `compose` | Compose Multiplatform (Desktop, JVM) `CefBrowser` composable and `CefBrowserController`. |
| `compencil` | Compencil (KMP desktop: JVM + Native) `CefBrowser` composable and `CefBrowserController`, rendering through `OffscreenFramePool` + `ExternalSurface`. |
| `compose/samples/*` | Compose samples: `pure` (headless CEF usage) and `visual` (browser inside a Compose Desktop window). |
| `compencil/samples/*` | Compencil samples: `pure` (headless CEF usage, JVM + Native) and `visual` (browser inside an SDL/Compencil desktop window, JVM + Native). |

- Kotlin `2.4.21`, Gradle `9.9.4`
- Compose Multiplatform `1.13.0`
- Compencil `0.1.6` (compiler plugin `0.1.1`)
- CEF version pinned to **158.0.7+g8900448+chromium-158.0.8127.108** (Current Stable, Minimal Distribution)

## Requirements

- JDK 26 (required to run Gradle with the Compencil Gradle plugin; bytecode target remains 21).
- Network access on first build, to download the pinned CEF minimal distribution from
  `https://cef-builds.spotifycdn.com/` (SHA-1 verified, cached under `cef-kmp/build/cef/downloads/`).
- A C compiler + ar for the host platform (macOS: Xcode command line tools; Linux: gcc/clang;
  Windows: mingw-w64 gcc/ar). They build the CEF subprocess helper and the Native loader shim.
- The Gradle wrapper downloads the Kotlin/Native toolchain for Native targets on demand.

## CEF distributions

CEF binaries are **not** committed. The `:cef-kmp` build downloads, verifies and extracts the
minimal distribution per platform and builds the two small C artifacts:

| Task | Purpose |
| --- | --- |
| `:cef-kmp:extractCef<Platform>` | Downloads (`cef-kmp/build/cef/downloads/`) and extracts `cef-kmp/build/cef/<platform>/dist`. |
| `:cef-kmp:buildCefHelper<Platform>` | Builds `cef_helper` (`.exe` on Windows) into the distribution directory; called by CEF for renderer/GPU/utility subprocesses. Skipped when no compatible C compiler is found. |
| `:cef-kmp:buildCefLoader<Platform>` | Builds the static `libcef_loader.a` dynamic-loader shim embedded in the Native cinterop klib. Skipped when no C toolchain is available. |
| `:cef-kmp:prepareCef<Platform>` | Runs all three steps above. |
| `:cef-kmp:prepareCefHost` | Runs the tasks for the current host platform. |

`<Platform>` is one of `Macosarm64`, `Macosx64`, `Linux64`, `Linuxarm64`, `Windows64`.
Sample `run` tasks depend on `:cef-kmp:prepareCefHost`.

> Cross-compiling Native **executables** for a different OS from the host requires a C cross
> compiler for that target (to build `cef_helper` and `libcef_loader.a`). Kotlin compilation for
> all Native targets works without it; for example Linux targets compile on macOS but linking a
> Linux executable there requires an x86_64/aarch64 Linux cross toolchain. Building on the target
> OS is the simplest path.

## Maven publishing

Publishing is configured with the **Vanniktech Maven Publish plugin**
(`com.vanniktech.maven.publish` 0.37.0), applied in `cef-kmp`, `compose` and `compencil`.
No Gradle built-in `maven-publish` plugin is applied directly; publishing is configured through the
Vanniktech plugin.

Each publishable module declares its Maven configuration in its own `build.gradle.kts`:

```kotlin
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.vanniktech.maven.publish)
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("cn.enaium.cef", "cef-kmp", project.version.toString())
    configure(
        KotlinMultiplatform(
            javadocJar = JavadocJar.Empty(),
            sourcesJar = SourcesJar.Sources(),
        ),
    )
    pom {
        name.set("cef-kmp")
        description.set("Kotlin Multiplatform bindings for Chromium Embedded Framework (CEF)")
    }
}
```

Shared POM metadata (`POM_URL`, `POM_LICENSE_*`, `POM_DEVELOPER_*`, `POM_SCM_*`) lives in
`gradle.properties`. Publishing writes directly to the local Maven repository
(`~/.m2/repository`):

```bash
./gradlew publishToMavenLocal                 # all publishable modules + CEF attachments
./gradlew :cef-kmp:publishToMavenLocal        # single module
./gradlew :compose:publishToMavenLocal
./gradlew :compencil:publishToMavenLocal
```

The plugin's standard `publishToMavenLocal` tasks also generate POMs, Gradle module metadata
(`.module`) for KMP variant resolution and sources jars. PGP signing and Maven Central publishing
are wired through the same plugin. Pass the signing properties to sign every published artifact,
and the Central Portal credentials to publish:

```bash
./gradlew publishToMavenLocal \
  -Psigning.keyId=<8-hex-digit-key-id> \
  -Psigning.secretKeyRingFile=/path/to/signing-key.gpg \
  -Psigning.password=<passphrase>

ORG_GRADLE_PROJECT_mavenCentralUsername=<token-user> \
ORG_GRADLE_PROJECT_mavenCentralPassword=<token-password> \
./gradlew \
  :cef-kmp:publishKotlinMultiplatformPublicationToMavenCentralRepository \
  :cef-kmp:publishJvmPublicationToMavenCentralRepository \
  :cef-kmp:publishMacosArm64PublicationToMavenCentralRepository \
  :cef-kmp:publishMacosX64PublicationToMavenCentralRepository \
  :cef-kmp:publishLinuxX64PublicationToMavenCentralRepository \
  :cef-kmp:publishLinuxArm64PublicationToMavenCentralRepository \
  :cef-kmp:publishMingwX64PublicationToMavenCentralRepository \
  :compose:publishToMavenCentral \
  :compencil:publishToMavenCentral \
  -Psigning.keyId=<8-hex-digit-key-id> \
  -Psigning.secretKeyRingFile=/path/to/signing-key.gpg \
  -Psigning.password=<passphrase>
```

### GitHub Actions

- `.github/workflows/test.yml` (`workflow_dispatch`): publishes every module to Maven Local with
  signing, verifies the generated `.asc` signatures (including the five CEF `.7z` attachments
  on macOS), and runs the JVM/native smoke tests and headless pure samples. The Linux job
  publishes and verifies the Linux/MinGW target publications using apt cross toolchains.
- `.github/workflows/publish.yml` (`workflow_dispatch`): publishes the root `cef-kmp` KMP
  metadata (with its five signed CEF `.7z` attachments), JVM and macOS klibs from
  `macos-latest`, and Linux/MinGW klibs from `ubuntu-latest` to Maven Central. Both workflows
  cross-compile CEF helpers/loaders (Homebrew cross toolchains on macOS, apt cross toolchains on
  Linux) and use these repository secrets:

| Secret | Purpose |
| --- | --- |
| `SIGNING_KEY` | Base64-encoded binary PGP secret key ring (`.gpg`). |
| `SIGNING_KEY_ID` | 8-hex-digit signing key id (without `0x`). |
| `SIGNING_PASSWORD` | Signing key passphrase. |
| `MAVEN_CENTRAL_USERNAME` | Sonatype Central Portal user-token username (publish workflow). |
| `MAVEN_CENTRAL_PASSWORD` | Sonatype Central Portal user-token password (publish workflow). |

Coordinates (group `cn.enaium.cef`, version `1.0.1-fixed.158.0.7`):

- `cef-kmp` (root KMP metadata) plus `cef-kmp-jvm`, `cef-kmp-macosarm64`, `cef-kmp-macosx64`,
  `cef-kmp-linuxx64`, `cef-kmp-linuxarm64`, `cef-kmp-mingwx64` (klib + `cinterop-cef` klib).
- `compose` plus `compose-jvm`.
- `compencil` plus `compencil-jvm` and the five native target artifacts.

### CEF release attachments (7z)

The `:cef-kmp` root KMP publication (`kotlinMultiplatform`) additionally attaches one 7z archive
per CEF platform to the Maven publication, so `publishToMavenLocal` writes them next to the POM
and module metadata in `~/.m2/repository/cn/enaium/cef/cef-kmp/<version>/`:

```
cef-kmp-<version>-macosarm64.7z
cef-kmp-<version>-macosx64.7z
cef-kmp-<version>-linux64.7z
cef-kmp-<version>-linuxarm64.7z
cef-kmp-<version>-windows64.7z
```

The classifier is the CEF platform name. Each archive is created with the 7-Zip CLI using
**LZMA2 at maximum compression level** (`7z a -t7z -m0=lzma2 -mx=9`) and contains the CEF runtime
release layout relative to a distribution root:

- `Release/` (libcef / Chromium Embedded Framework framework; on Windows/Linux this also contains
  the staged runtime resources — `icudtl.dat`, `*.pak` and `locales/` — because CEF 158 loads them
  from beside `libcef` rather than from `resources_dir_path`),
- `Resources/` only on macOS when present (macOS resources live inside the framework bundle),
- `LICENSE.txt` / `CREDITS.html`,
- `cef_helper` / `cef_helper.exe` when it has been built by `:cef-kmp:buildCefHelper<Platform>`.

On Linux, CEF 158's official `*_minimal` archives ship unstripped `libcef.so` with ~1-2 GiB of DWARF
debug sections (`1.49 GiB` x64 / `2.54 GiB` arm64). Before packing, `packCefReleaseLinux64` /
`packCefReleaseLinuxarm64` strip a staged copy of `Release/libcef.so` and
`Release/libvk_swiftshader.so` with the matching cross `strip --strip-debug --strip-unneeded`, which
keeps the dynamic symbol table intact and reduces each Linux 7z attachment from ~250-300 MiB to
~100 MiB.

The attachments are attached in `cef-kmp/build.gradle.kts` via:

```kotlin
extensions.configure<PublishingExtension> {
    publications.withType<MavenPublication>().configureEach {
        if (name == "kotlinMultiplatform") {
            for ((platform, packTask) in packCefReleaseTasks) {
                artifact(File(cefAttachmentDir, "${project.name}-${project.version}-$platform.7z")) {
                    classifier = platform
                    extension = "7z"
                    builtBy(packTask)
                }
            }
        }
    }
}
```

Individual tasks are `:cef-kmp:packCefRelease<Platform>` (`Macosarm64`, `Macosx64`, `Linux64`,
`Linuxarm64`, `Windows64`); `:cef-kmp:packCefReleases` packs all five. Archives are cached under
`cef-kmp/build/cef-attachments/` and published as regular Maven publication artifacts.
Packaging requires a 7-Zip CLI (`7zz`, `7z` or `7za` on `PATH`, or `SEVEN_ZIP` pointing to the
executable). The helper is included when its build task produced it; on hosts without a C
compiler for a given platform (for example Linux cross-compilation on macOS) the attachment still
contains the CEF-provided release/resource files without that platform's `cef_helper`.

## Runtime setup

1. Load the CEF distribution:
   - JVM: system property `-Dcef.dist.dir=<path>` or environment `CEF_DIST`.
   - Native: environment `CEF_DIST`.
   - Or call `CefRuntime.load(distDir)` explicitly.
   - On Windows/Linux, CEF 158 requires `icudtl.dat`, the `.pak` files and `locales/` beside
     `libcef` in `Release/`. `:cef-kmp:prepareCef<Platform>` (or `prepareCefHost`) stages
     `<dist>/Resources/*` into `<dist>/Release/` automatically; when using a raw minimal
     distribution manually, copy `Resources/*` into `Release/` first.
2. Initialize CEF (`CefRuntime.initialize(settings)` on the main thread or
   `CefRuntime.startDedicatedMessageLoop(settings)` for GUI toolkits).
3. Create browsers with `CefBrowsers.createBrowser(...)`, or compose a `CefBrowser` component.
4. Call `CefRuntime.shutdown()` after all browsers are closed.

### Message pump modes

| Mode | When to use |
| --- | --- |
| Manual `CefRuntime.doMessageLoopWork()` loop | Headless/pure samples, tests (`externalMessagePump = true`, `multiThreadedMessageLoop = false`). |
| `CefRuntime.startMessagePump()` / `stopMessagePump()` | macOS main-run-loop timer (`CFRunLoopTimer`) driving `doMessageLoopWork`; useful for pure macOS apps. No-op on Windows/Linux. |
| `CefRuntime.startDedicatedMessageLoop()` / `shutdown()` | **Recommended for Compose Desktop and Compencil/SDL.** On macOS it initializes CEF on the main application thread and drives `cef_do_message_loop_work` from a main `CFRunLoopTimer` (the JVM backend marshals to the main CFRunLoop and prepares AWT's AppKit thread when available; Native must call it from the main thread). On Windows/Linux it initializes on the calling main thread with `multi_threaded_message_loop = true`, so CEF pumps on its own thread. |

`CefRuntime.startDedicatedMessageLoop` overrides the message-loop settings for the selected
platform. On Windows/Linux, `CefSettings` defaults to the multi-threaded message loop when neither
`multiThreadedMessageLoop` nor `externalMessagePump` is specified; on macOS CEF only supports
external pumping, so the default is external. CEF 158 requires its UI thread (initialize,
message-loop work and shutdown) to be the process main application thread; running the loop on a
worker thread causes macOS AppKit/Text Services Manager assertion crashes (`SIGTRAP`).

## Platform notes

- **macOS**
  - The JVM backend automatically appends `--use-mock-keychain` to CEF's command line. Without it,
    Chromium's attempt to access the login keychain blocks on a keychain prompt when the launching
    binary's code signature is not already authorized, which stalls `cef_shutdown()` until CEF's
    teardown watchdog kills the process. The Native runtime appends the same switch on macOS.
  - `CefSettings.disableSignalHandlers` defaults to `true` and the JVM backend always forces it:
    CEF's POSIX signal handlers replace the JVM's handlers, breaking safepoint polling
    (`ldr wzr, [polling_page]` faults) and causing intermittent SIGBUS crashes under JIT execution.
  - The JVM backend creates a synthetic `cef-kmp-bundle.app` (`CFBundleIdentifier=cn.enaium.cef.kmp`)
    under the user application-data directory when not running inside a real `.app` bundle. CEF
    130+ derives its Mach port rendezvous service name from the bundle identifier; bare `java`
    would otherwise fail with `.MachPortRendezvousServer.<pid>` lookup errors.
  - Compose Desktop: do **not** pass `-XstartOnFirstThread` (it hangs Compose/AWT); use
    `startDedicatedMessageLoop`. The JVM backend initializes AWT's AppKit main thread and pumps
    CEF from the main run loop, so CEF's UI thread is the process main thread as required.
  - Compencil/SDL JVM samples pass `-XstartOnFirstThread` (required by SDL on macOS), making the
    Java main thread the process main thread. CEF initializes on that main thread and is pumped
    by the main-run-loop timer; Native Compencil calls the same API from the SDL main thread.
- **Windows**
  - `cef_helper.exe` and `libcef_loader.a` require a mingw-w64 toolchain (`x86_64-w64-mingw32-gcc`,
    `x86_64-w64-mingw32-ar`).
  - The loader and helper use `LoadLibraryEx(..., LOAD_WITH_ALTERED_SEARCH_PATH)` so
    `libcef.dll`'s dependencies (`chrome_elf.dll`, Direct3D/SwiftShader DLLs) resolve from
    `Release/` even when the application executable lives elsewhere.
  - `prepareCefWindows64` stages `Resources/*` into `Release/`; `cef-kmp` reports a clear error if
    `Release/icudtl.dat` is missing instead of letting CEF trap on ICU initialization.
- **Linux**
  - Sandbox is disabled by default (`noSandbox = true`) so no setuid `chrome-sandbox` setup is
    needed. `prepareCefLinux64` / `prepareCefLinuxarm64` stage `Resources/*` beside `libcef.so` in
    `Release/` for the same reason as Windows.

## Samples

All sample `run` tasks depend on `:cef-kmp:prepareCefHost`. At startup every sample automatically
places the CEF runtime under `build/cef-runtime/<platform>-<version>` (relative to the sample's
working directory, ignored by Git) and loads it, so `CEF_DIST` is not required. Resolution order:
`CEF_DIST` / `-Dcef.dist.dir` override, an already placed runtime, a CEF distribution found near
the working directory (`cef-kmp/build/cef/<platform>/dist`, `cef`, ...), or a matching
`cef-kmp-*-<platform>.7z` Maven attachment (extracted with the 7-Zip CLI). Set
`CEF_SAMPLE_RUNTIME_DIR` (or `-Dcef.sample.runtime.dir` on the JVM) to choose another runtime
directory.

### cef-kmp smoke checks

```bash
./gradlew :cef-kmp:jvmCefSmoke                    # manual pump on the JVM main thread
CEF_SMOKE_THREAD=1 ./gradlew :cef-kmp:jvmCefSmoke # CEF on a worker thread
CEF_SMOKE_DEDICATED=1 ./gradlew :cef-kmp:jvmCefSmoke  # startDedicatedMessageLoop integration
./gradlew :cef-kmp:macosArm64Test                 # Kotlin/Native OSR integration test (host target)
```

### Compose samples

```bash
./gradlew :compose:samples:pure:jvmRun                        # headless CEF, prints title/URL, writes PPM
CEF_SAMPLE_SMOKE=1 ./gradlew :compose:samples:visual:jvmRun   # Compose Desktop window, auto-exits after first frame
```

### Compencil samples

```bash
./gradlew :compencil:samples:pure:jvmRun                      # headless CEF on the JVM
./gradlew :compencil:samples:pure:runDebugExecutableMacosArm64 # built-in KMP native run (use host target)
CEF_SAMPLE_SMOKE=1 ./gradlew :compencil:samples:visual:jvmRun       # SDL/Compencil window on the JVM
CEF_SAMPLE_SMOKE=1 ./gradlew :compencil:samples:visual:runDebugExecutableMacosArm64 # native window
```

The visual samples contain a Material toolbar (Back/Forward/Stop or Reload/Home/address/Go),
quick-link buttons (Google, WebGL 1/2, WebGL Report, WebGPU, Chart.js, WASM, HTML5test), a page
info panel (title, URL, ready/loading/frames, zoom slider with -/100%/+ buttons, mute checkbox)
and a bottom status bar around the embedded CEF view.

`CEF_SAMPLE_SMOKE=1` waits for the page to finish loading, prints the painted title/URL and exits.
Optional environment variables for visual page tests:

| Variable | Effect |
| --- | --- |
| `CEF_SAMPLE_URL` | Initial URL (defaults to the built-in data page). |
| `CEF_SAMPLE_WAIT_MS` | Extra time to wait after load before probing/screenshotting (default 1200). |
| `CEF_SAMPLE_TIMEOUT_MS` | Watchdog timeout for smoke runs (default 45000). |
| `CEF_SAMPLE_PROBE` | Execute the built-in Web API probe and print compiled JSON (`canvas2d`, `webgl1/2`, `webgpu`, `webassembly`, `audio`, `storage`, `webrtc`, `websocket`, `fetch`, `css`). Compose and Compencil visual samples. |
| `CEF_SAMPLE_SCREENSHOT` | Save the latest CEF view frame: Compose visual sample writes PNG; Compencil visual sample writes PPM. |
| `CEF_SAMPLE_WINDOW_SCREENSHOT` | Save the full window (toolbar, CEF view, side panel and status bar): Compose writes PNG; Compencil (JVM and Native) writes PPM. |

Without `CEF_SAMPLE_SMOKE=1` the windows stay open.

## Verification status

- Verified on macOS arm64: JVM smoke (default/worker/`startDedicatedMessageLoop`), Native `macosArm64Test`,
  Compose pure + visual samples, Compencil pure + visual samples (JVM and `macosArm64`).
- Cross-compiled and linked: `macosX64` and `mingwX64` Compencil pure/visual executables (plus
  helper/loader), with CEF distributions extracted for all five platforms.
- Windows 10 (19045, AMD Radeon 780M D3D11 ANGLE) `mingwX64` executables tested over SSH:
  `pure.exe`, native `test.exe`, and `visual.exe` page tests (WebGL 1/2, WebGL Report, WebGPU
  Report, Chart.js, Wasm Feature Detect, MDN Web Audio, HTML5test; Google homepage excluded).
  Probes report WebGL 1/2 via ANGLE D3D11, WebGPU adapter available, Canvas2D/WebAssembly/Audio/
  Storage/WebRTC/WebSocket/Fetch/CSS working; full-window screenshots (toolbar, CEF view, side
  panel and status bar) verified visually.
- Sample runtime auto-placement verified without `CEF_DIST`: macOS JVM/native samples copy the
  host distribution into `build/cef-runtime` (and a standalone native executable extracted a
  `cef-kmp-*-macosarm64.7z` attachment via 7-Zip); Windows `mingwX64` `pure.exe`/`visual.exe`
  placed the runtime from a prepared distribution and reused the placed directory on subsequent
  runs.
- Kotlin compilation verified for `linuxX64` and `linuxArm64` (`cef-kmp`, `compencil`, and both
  Compencil samples). Linking Linux executables requires a Linux-target C toolchain on the build
  host (or building on Linux).

See module READMEs for API details: [`cef-kmp/README.md`](cef-kmp/README.md),
[`compose/README.md`](compose/README.md), [`compencil/README.md`](compencil/README.md).
