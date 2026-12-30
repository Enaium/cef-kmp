package cn.enaium.cef.samples.runtime

import cn.enaium.cef.CefVersionInfo

/** Platform classifier used by the CEF release attachments (for example `windows64`). */
expect fun sampleCefPlatform(): String

/**
 * Resolves the CEF runtime for the current sample, places it under
 * `build/cef-runtime/<platform>-<version>` when needed, loads libcef and
 * returns the runtime directory.
 *
 * Resolution order:
 * 1. Existing `cef.dist.dir` / `CEF_DIST` override.
 * 2. Already placed runtime under `build/cef-runtime` (or `CEF_SAMPLE_RUNTIME_DIR`).
 * 3. A CEF distribution found near the working directory/repository
 *    (`cef-kmp/build/cef/<platform>/dist`, `cef`, ...).
 * 4. A matching `cef-kmp-*-<platform>.7z` Maven attachment (extracted with 7z).
 */
expect fun sampleEnsureCefRuntime(): String

/** Creates the parent directory of [path] when it does not exist (used by sample output writers). */
expect fun sampleEnsureParentDirectory(path: String)

internal fun sampleCefRuntimeVersion(): String =
    CefVersionInfo.CEF_VERSION.substringBefore('+')
