package dev.shashinki.app.data.develop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Turns JPEG bytes held in memory into bitmaps for the screen. A seam so ViewModel tests run on the
 * JVM without Android's decoder.
 */
interface ImageDecoder {
    /**
     * A thumbnail as sent by the camera, turned upright from its photo's EXIF [orientation]
     * (1..8). `null` if it isn't an image.
     */
    suspend fun thumbnail(bytes: ByteArray, orientation: Int = 1): ImageBitmap?

    /**
     * A preview of an original, downsampled so its long edge is at most [maxEdge] and turned
     * upright from the EXIF [orientation] (1..8). `null` if it isn't an image.
     */
    suspend fun preview(bytes: ByteArray, maxEdge: Int, orientation: Int): ImageBitmap?

    /** Like [preview], as plain pixels for LUT work. */
    suspend fun pixels(bytes: ByteArray, maxEdge: Int, orientation: Int): PixelImage?

    /** Wraps pixels for drawing. */
    fun image(pixels: PixelImage): ImageBitmap?
}

/** [ImageDecoder] over [BitmapFactory]; decoding runs on [Dispatchers.Default]. */
class AndroidImageDecoder @Inject constructor() : ImageDecoder {
    override suspend fun thumbnail(bytes: ByteArray, orientation: Int): ImageBitmap? = withContext(Dispatchers.Default) {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { upright(it, orientation) }?.asImageBitmap()
    }

    override suspend fun preview(bytes: ByteArray, maxEdge: Int, orientation: Int): ImageBitmap? =
        withContext(Dispatchers.Default) { decodePreview(bytes, maxEdge, orientation)?.asImageBitmap() }

    override suspend fun pixels(bytes: ByteArray, maxEdge: Int, orientation: Int): PixelImage? = withContext(Dispatchers.Default) {
        val bitmap = decodePreview(bytes, maxEdge, orientation) ?: return@withContext null
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        PixelImage(bitmap.width, bitmap.height, px).also { bitmap.recycle() }
    }

    override fun image(pixels: PixelImage): ImageBitmap? =
        Bitmap.createBitmap(pixels.pixels, pixels.width, pixels.height, Bitmap.Config.ARGB_8888).asImageBitmap()

    companion object {
        /** Decodes [bytes] with the largest power-of-two subsampling that keeps the long edge ≥ [maxEdge]. */
        fun decodePreview(bytes: ByteArray, maxEdge: Int, orientation: Int = 1): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val long = maxOf(decoded.width, decoded.height)
            val scaled = if (long > maxEdge) {
                val f = maxEdge.toFloat() / long
                decoded.scale((decoded.width * f).toInt().coerceAtLeast(1), (decoded.height * f).toInt().coerceAtLeast(1))
                    .also { if (it !== decoded) decoded.recycle() }
            } else {
                decoded
            }
            return upright(scaled, orientation)
        }

        /** Applies an EXIF orientation (1..8) to a bitmap; 1 returns it unchanged. */
        fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
            val m = Matrix()
            when (orientation) {
                2 -> m.setScale(-1f, 1f)
                3 -> m.setRotate(180f)
                4 -> m.setScale(1f, -1f)
                5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
                6 -> m.setRotate(90f)
                7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
                8 -> m.setRotate(-90f)
                else -> return bitmap
            }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        }
    }
}
