package dev.shashinki.app.data.develop

import dev.shashinki.develop.DecodedNef
import dev.shashinki.develop.Lut
import dev.shashinki.develop.RawDeveloper
import dev.shashinki.develop.RawSettings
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

/** This image turned upright from an EXIF [orientation] (1..8); 1 returns it unchanged. */
fun PixelImage.oriented(orientation: Int): PixelImage {
    if (orientation !in 2..8) return this
    val w = width
    val h = height
    val swap = orientation >= 5
    val ow = if (swap) h else w
    val oh = if (swap) w else h
    val out = IntArray(ow * oh)
    for (y in 0 until oh) for (x in 0 until ow) {
        val (sx, sy) = when (orientation) {
            2 -> (w - 1 - x) to y
            3 -> (w - 1 - x) to (h - 1 - y)
            4 -> x to (h - 1 - y)
            5 -> y to x
            6 -> y to (h - 1 - x)
            7 -> (w - 1 - y) to (h - 1 - x)
            else -> (w - 1 - y) to x // 8
        }
        out[y * ow + x] = pixels[sy * w + sx]
    }
    return PixelImage(ow, oh, out)
}

/** Develops raw data (stage B) on [Dispatchers.Default], one band of rows per core. */
object RawRendering {
    private val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)

    /** Half size (one pixel per 2×2 block): for previews. */
    suspend fun half(decoded: DecodedNef, settings: RawSettings): PixelImage = withContext(Dispatchers.Default) {
        val dev = RawDeveloper(decoded.raw, decoded.meta, settings)
        val out = IntArray(dev.halfWidth * dev.halfHeight)
        bands(dev.halfHeight) { from, to -> dev.renderHalf(out, from, to) }
        PixelImage(dev.halfWidth, dev.halfHeight, out)
    }

    /** Full size, demosaiced: for export. [onProgress] gets 0..1. */
    suspend fun full(decoded: DecodedNef, settings: RawSettings, onProgress: (Float) -> Unit = {}): PixelImage = withContext(Dispatchers.Default) {
        val dev = RawDeveloper(decoded.raw, decoded.meta, settings)
        val out = IntArray(dev.fullWidth * dev.fullHeight)
        val done = java.util.concurrent.atomic.AtomicInteger()
        bands(dev.fullHeight, pieces = cores * 4) { from, to ->
            dev.renderFull(out, from, to)
            onProgress(done.addAndGet(to - from).toFloat() / dev.fullHeight)
        }
        PixelImage(dev.fullWidth, dev.fullHeight, out)
    }

    private suspend fun bands(rows: Int, pieces: Int = cores, block: (Int, Int) -> Unit) = coroutineScope {
        val n = pieces.coerceAtMost(rows).coerceAtLeast(1)
        for (b in 0 until n) {
            val from = rows * b / n
            val to = rows * (b + 1) / n
            launch(Dispatchers.Default) { block(from, to) }
        }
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
