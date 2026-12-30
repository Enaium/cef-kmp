@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.cef.samples.compencil.visual

import cn.enaium.cef.samples.runtime.sampleEnsureParentDirectory
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.getenv

internal actual fun sampleEnv(name: String): String? = getenv(name)?.toKString()

internal actual fun sampleWriteBytes(path: String, bytes: ByteArray) {
    sampleEnsureParentDirectory(path)
    val file = fopen(path, "wb") ?: error("Could not open $path for writing")
    try {
        if (bytes.isNotEmpty()) {
            bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1u, bytes.size.toULong(), file)
            }
        }
    } finally {
        fclose(file)
    }
}
