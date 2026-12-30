package cn.enaium.cef.samples.compencil.pure

import java.io.File

internal actual fun sampleSleepMs(milliseconds: Long) {
    Thread.sleep(milliseconds)
}

internal actual fun sampleWriteBytes(path: String, bytes: ByteArray) {
    val file = File(path)
    file.parentFile?.mkdirs()
    file.writeBytes(bytes)
}
