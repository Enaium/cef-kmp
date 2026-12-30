package cn.enaium.cef.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

internal fun argbImageBitmap(width: Int, height: Int, pixels: IntArray): ImageBitmap {
    val bytes = ByteArray(pixels.size * 4)
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val offset = index * 4
        bytes[offset] = (pixel and 0xFF).toByte()
        bytes[offset + 1] = ((pixel shr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((pixel shr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((pixel ushr 24) and 0xFF).toByte()
    }
    val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
    val image = Image.makeRaster(info, bytes, width * 4)
    return image.toComposeImageBitmap()
}
