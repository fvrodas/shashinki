package dev.shashinki.app.data.develop

import dev.shashinki.develop.Lut
import dev.shashinki.develop.LutApplier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ARGB pixels (`0xAARRGGBB`, row by row) with their size. Plain data, so LUT work is testable on the JVM. */
class PixelImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "bad image ${width}x$height (${pixels.size} px)" }
    }

    /** A copy whose long edge is at most [maxEdge], by averaging boxes of pixels. Returns this if already small enough. */
    fun scaledTo(maxEdge: Int): PixelImage {
        val long = maxOf(width, height)
        if (long <= maxEdge) return this
        val w = (width.toLong() * maxEdge / long).toInt().coerceAtLeast(1)
        val h = (height.toLong() * maxEdge / long).toInt().coerceAtLeast(1)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = y * height / h
            val y1 = maxOf(y0 + 1, (y + 1) * height / h)
            for (x in 0 until w) {
                val x0 = x * width / w
                val x1 = maxOf(x0 + 1, (x + 1) * width / w)
                var a = 0L
                var r = 0L
                var g = 0L
                var b = 0L
                for (sy in y0 until y1) for (sx in x0 until x1) {
                    val p = pixels[sy * width + sx]
                    a += (p ushr 24) and 0xFF
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                }
                val n = ((y1 - y0) * (x1 - x0)).toLong()
                out[y * w + x] = ((a / n).toInt() shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        }
        return PixelImage(w, h, out)
    }
}

/** Applies LUTs to [PixelImage]s on [Dispatchers.Default], one band of rows per core. */
object LutRendering {
    private val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)

    /** A new image: [src] through [lut] at [strength] (0..1). */
    suspend fun render(src: PixelImage, lut: Lut, strength: Float = 1f): PixelImage = withContext(Dispatchers.Default) {
        val out = src.pixels.copyOf()
        applyInPlace(out, LutApplier(lut), strength)
        PixelImage(src.width, src.height, out)
    }

    /** Applies [applier] to all of [pixels] in parallel bands. */
    suspend fun applyInPlace(pixels: IntArray, applier: LutApplier, strength: Float, from: Int = 0, to: Int = pixels.size) {
        val n = to - from
        val bands = if (n < 64 * 1024) 1 else cores
        coroutineScope {
            for (b in 0 until bands) {
                val start = from + (n.toLong() * b / bands).toInt()
                val end = from + (n.toLong() * (b + 1) / bands).toInt()
                launch(Dispatchers.Default) { applier.apply(pixels, strength, start, end) }
            }
        }
    }
}
