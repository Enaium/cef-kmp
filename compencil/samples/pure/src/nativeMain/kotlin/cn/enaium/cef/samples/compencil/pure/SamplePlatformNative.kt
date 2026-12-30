@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.cef.samples.compencil.pure

import cn.enaium.cef.samples.runtime.sampleEnsureParentDirectory
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.usleep

internal actual fun sampleSleepMs(milliseconds: Long) {
    usleep((milliseconds * 1000L).toUInt())
}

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
