package app.smallthingz.injector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.Icon
import java.io.File
import kotlin.math.roundToInt

internal fun PluginIconSpec.tileIcon(context: Context, directory: File?): Icon = when (this) {
    is PluginIconSpec.Builtin -> Icon.createWithResource(context, pluginIcon(this))
    is PluginIconSpec.LocalPng -> directory?.let { runCatching { readTilePng(it, path) }.getOrNull() }
        ?.let { Icon.createWithBitmap(it) } ?: PluginIconSpec.Builtin.PLUGIN.tileIcon(context, null)
}

internal const val TILE_ICON_MAX_BYTES = 256 * 1024

internal fun validTilePngBounds(mime: String?, width: Int, height: Int): Boolean =
    mime == "image/png" && width in 1..512 && height in 1..512

private fun readTilePng(directory: File, path: String): Bitmap {
    val root = directory.canonicalFile.toPath()
    val file = File(directory, path).canonicalFile
    require(file.toPath().startsWith(root) && file.isFile)
    val data = file.inputStream().use { input ->
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= TILE_ICON_MAX_BYTES) { "Quick Settings icon is too large" }
            bytes.write(buffer, 0, count)
        }
        bytes.toByteArray()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    require(validTilePngBounds(bounds.outMimeType, bounds.outWidth, bounds.outHeight))
    val image = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
    try {
        val size = 48
        val scale = size.toFloat() / maxOf(image.width, image.height)
        val width = (image.width * scale).roundToInt().coerceAtLeast(1)
        val height = (image.height * scale).roundToInt().coerceAtLeast(1)
        val left = (size - width) / 2
        val top = (size - height) / 2
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(android.graphics.Color.WHITE, PorterDuff.Mode.SRC_IN)
        }
        Canvas(mask).drawBitmap(image, null, Rect(left, top, left + width, top + height), paint)
        return mask
    } finally {
        image.recycle()
    }
}
