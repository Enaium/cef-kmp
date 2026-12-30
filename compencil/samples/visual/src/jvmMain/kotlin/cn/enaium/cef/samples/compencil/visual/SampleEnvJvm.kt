package cn.enaium.cef.samples.compencil.visual

import java.io.File

internal actual fun sampleEnv(name: String): String? = System.getenv(name)

internal actual fun sampleWriteBytes(path: String, bytes: ByteArray) {
    val file = File(path)
    file.parentFile?.mkdirs()
    file.writeBytes(bytes)
}
