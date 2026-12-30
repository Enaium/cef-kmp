@file:OptIn(ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package cn.enaium.cef

import kotlinx.cinterop.*

import cn.enaium.cef.capi.cef_string_t
import cn.enaium.cef.capi.cef_kmp_mkdir
import cn.enaium.cef.capi.cef_kmp_string_userfree_free
import platform.posix.F_OK
import platform.posix.access
import platform.posix.closedir
import platform.posix.getenv
import platform.posix.opendir
import kotlin.native.OsFamily
import kotlin.native.Platform

internal enum class NativeOs { Mac, Linux, Windows }

internal val nativeOs: NativeOs = when (Platform.osFamily) {
    OsFamily.MACOSX -> NativeOs.Mac
    OsFamily.WINDOWS -> NativeOs.Windows
    else -> NativeOs.Linux
}

actual fun cefDefaultDistDir(): String? =
    getenv("CEF_DIST")?.toKString()?.takeIf { it.isNotBlank() }

internal fun nativeNormalizePath(path: String): String =
    if (nativeOs == NativeOs.Windows) path.replace('/', '\\') else path

internal fun nativeFileExists(path: String): Boolean = access(nativeNormalizePath(path), F_OK) == 0

internal fun nativeIsDirectory(path: String): Boolean {
    // opendir is the simplest portable check; unavailable entries return null.
    val dir = platform.posix.opendir(nativeNormalizePath(path)) ?: return false
    platform.posix.closedir(dir)
    return true
}

internal fun nativeMkdirs(path: String) {
    val normalized = nativeNormalizePath(path).trimEnd('/', '\\')
    if (normalized.isEmpty() || nativeIsDirectory(normalized)) return
    val separatorIndex = maxOf(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'))
    if (separatorIndex > 1) {
        val parent = normalized.substring(0, separatorIndex)
        if (!parent.endsWith(":")) nativeMkdirs(parent)
    }
    cef_kmp_mkdir(normalized)
}

internal fun nativeReleaseDir(distDir: String): String {
    val release = "$distDir/Release"
    return if (nativeIsDirectory(release)) release else distDir
}

internal fun nativeLibraryPath(distDir: String): String {
    val release = nativeReleaseDir(distDir)
    val candidates = when (nativeOs) {
        NativeOs.Mac -> listOf(
            "$release/Chromium Embedded Framework.framework/Chromium Embedded Framework",
            "$distDir/Chromium Embedded Framework.framework/Chromium Embedded Framework",
        )
        NativeOs.Linux -> listOf("$release/libcef.so", "$distDir/libcef.so")
        NativeOs.Windows -> listOf("$release/libcef.dll", "$distDir/libcef.dll")
    }.map(::nativeNormalizePath)
    return candidates.firstOrNull(::nativeFileExists)
        ?: error(
            "No CEF library found under $distDir (expected ${candidates.first()})",
        )
}

internal fun nativeDefaultHelperPath(distDir: String): String =
    nativeNormalizePath("$distDir/cef_helper" + if (nativeOs == NativeOs.Windows) ".exe" else "")

internal fun nativeDefaultCacheDir(): String {
    val home = getenv("HOME")?.toKString() ?: "."
    val base = when (nativeOs) {
        NativeOs.Mac -> "$home/Library/Application Support/cef-kmp"
        NativeOs.Windows -> (getenv("LOCALAPPDATA")?.toKString() ?: home) + "/cef-kmp"
        NativeOs.Linux -> (getenv("XDG_CACHE_HOME")?.toKString() ?: "$home/.cache") + "/cef-kmp"
    }
    val data = nativeNormalizePath("$base/data")
    nativeMkdirs(data)
    return data
}

/** Writes [value] into an allocated `cef_string_t` inside a [MemScope]. The UTF-16 buffer lives until the scope exits. */
internal fun MemScope.writeCefString(target: CPointer<cef_string_t>, value: String) {
    if (value.isEmpty()) {
        target.pointed.str = null
        target.pointed.length = 0u
        target.pointed.dtor = null
        return
    }
    val buffer = allocArray<UShortVar>(value.length + 1)
    for (index in value.indices) buffer[index] = value[index].code.toUShort()
    buffer[value.length] = 0u
    target.pointed.str = buffer
    target.pointed.length = value.length.convert()
    target.pointed.dtor = null
}

internal fun readCefString(ptr: CPointer<cef_string_t>?): String {
    if (ptr == null) return ""
    val string = ptr.pointed
    val chars = string.str ?: return ""
    val length = string.length.toInt()
    if (length <= 0) return ""
    return buildString(length) {
        for (index in 0 until length) append(chars[index].toInt().toChar())
    }
}

internal fun readCefUserfreeString(ptr: CPointer<cef_string_t>?): String {
    if (ptr == null) return ""
    val value = readCefString(ptr)
    runCatching { cef_kmp_string_userfree_free(ptr) }
    return value
}

internal class NativePaintBuffer(
    private val buffer: COpaquePointer,
    override val width: Int,
    override val height: Int,
) : CefPaintBuffer {
    override val sizeBytes: Long get() = width.toLong() * height.toLong() * 4L

    override fun copyPixelsToArgb(destination: IntArray) {
        copyPixelsToArgb(destination, 0, width * height, 0)
    }

    override fun copyPixelsToArgb(
        destination: IntArray,
        pixelOffset: Int,
        pixelCount: Int,
        destinationOffset: Int,
    ) {
        require(pixelOffset >= 0 && pixelCount >= 0 && destinationOffset >= 0)
        require(destinationOffset + pixelCount <= destination.size) {
            "destination too small: ${destination.size} < ${destinationOffset + pixelCount}"
        }
        require(pixelOffset + pixelCount <= width * height) {
            "pixel range out of bounds: $pixelOffset + $pixelCount > ${width * height}"
        }
        if (pixelCount == 0) return
        val source = buffer.reinterpret<IntVar>()
        for (index in 0 until pixelCount) {
            destination[destinationOffset + index] = source[pixelOffset + index]
        }
    }
}
