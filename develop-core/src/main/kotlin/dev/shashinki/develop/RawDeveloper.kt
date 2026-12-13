package dev.shashinki.develop

import kotlin.math.pow
import kotlin.math.roundToInt

/** The user's raw adjustments (stage B, R6). */
public data class RawSettings(
    /** Exposure in EV, −2..+2. */
    val exposure: Float = 0f,
    /** Warmth, −1 (cooler) .. +1 (warmer), on top of the camera's white balance. */
    val warmth: Float = 0f,
    /** Highlight roll-off, 0 (hard clip) .. 1 (soft shoulder that keeps about 2 stops above white). */
    val highlights: Float = 0f,
)

/** What colour processing needs to know about a raw file. */
public class RawMeta(
    public val model: String?,
    /** The 2×2 colour filter pattern `[r0c0, r0c1, r1c0, r1c1]`, 0 red, 1 green, 2 blue. */
    public val cfa: IntArray,
    public val black: Int,
    public val white: Int,
    /** As-shot white-balance multipliers (R, G, B; G = 1), from the MakerNote, or daylight if absent. */
    public val wb: FloatArray,
    /** Whether [wb] came from the file (otherwise it is the matrix's daylight balance). */
    public val wbFromFile: Boolean,
    /** Camera RGB → linear sRGB, row-major 3×3; each row sums to 1, so white stays white. */
    public val camToSrgb: FloatArray,
    /** The visible area in sensor coordinates: left, top, width, height. Left and top are even. */
    public val crop: IntArray,
)

/** Camera colour data from public sources: colour matrices (camera → XYZ D65, × 10 000) per model. */
public object CameraColour {
    private val MATRICES = mapOf(
        "NIKON D70" to intArrayOf(7732, -2422, -789, -8238, 15884, 2498, -859, 783, 7330),
        "NIKON D70s" to intArrayOf(7732, -2422, -789, -8238, 15884, 2498, -859, 783, 7330),
    )

    /** linear sRGB → XYZ (D65). */
    private val XYZ_RGB = doubleArrayOf(
        0.412453, 0.357580, 0.180423,
        0.212671, 0.715160, 0.072169,
        0.019334, 0.119193, 0.950227,
    )

    /** Whether the model has a known matrix (others use the D70's as an approximation). */
    public fun knows(model: String?): Boolean = model?.trim() in MATRICES

    /**
     * The camera → sRGB matrix (rows summing to 1) and the daylight white balance it implies
     * (R, G, B with G = 1), for [model].
     */
    public fun forModel(model: String?): Pair<FloatArray, FloatArray> {
        val m = (MATRICES[model?.trim()] ?: MATRICES.getValue("NIKON D70")).map { it / 10_000.0 }
        // cam_rgb = cam_xyz × xyz_rgb
        val camRgb = DoubleArray(9) { i ->
            val r = i / 3
            val c = i % 3
            (0 until 3).sumOf { k -> m[r * 3 + k] * XYZ_RGB[k * 3 + c] }
        }
        val sums = DoubleArray(3) { r -> camRgb[r * 3] + camRgb[r * 3 + 1] + camRgb[r * 3 + 2] }
        for (i in 0 until 9) camRgb[i] /= sums[i / 3]
        val inv = invert3(camRgb)
        // A neutral (daylight) grey gives camera values proportional to the row sums.
        val daylight = FloatArray(3) { (sums[1] / sums[it]).toFloat() }
        return FloatArray(9) { inv[it].toFloat() } to daylight
    }

    internal fun invert3(m: DoubleArray): DoubleArray {
        val (a, b, c) = Triple(m[0], m[1], m[2])
        val (d, e, f) = Triple(m[3], m[4], m[5])
        val (g, h, i) = Triple(m[6], m[7], m[8])
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        require(kotlin.math.abs(det) > 1e-12) { "singular colour matrix" }
        return doubleArrayOf(
            (e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det,
            (f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det,
            (d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det,
        )
    }
}

/**
 * Nikon ColorBalance (MakerNote 0x0097): four ASCII version digits, then version-specific data.
 * Versions 0100, 0102 and 0103 (the D70's, expected) hold plain white-balance levels; 02xx and
 * later are encrypted and not read.
 */
public object ColorBalance {
    /** R, G, B multipliers (G = 1), or `null` if the version isn't readable. */
    public fun parse(bytes: ByteArray, bigEndian: Boolean): FloatArray? {
        if (bytes.size < 4) return null
        val version = String(bytes, 0, 4, Charsets.ISO_8859_1)
        fun u16(at: Int): Int? {
            if (at + 2 > bytes.size) return null
            val a = bytes[at].toInt() and 0xFF
            val b = bytes[at + 1].toInt() and 0xFF
            return if (bigEndian) (a shl 8) or b else a or (b shl 8)
        }
        // Levels as R, G, B (a second green is ignored).
        val rgb: IntArray = when (version) {
            "0100" -> { // R, B, G, G
                val v = (0 until 4).map { u16(4 + 68 + it * 2) ?: return null }
                intArrayOf(v[0], v[2], v[1])
            }
            "0102" -> { // R, G, G, B
                val v = (0 until 4).map { u16(4 + 6 + it * 2) ?: return null }
                intArrayOf(v[0], v[1], v[3])
            }
            "0103" -> { // R, G, B, G
                val v = (0 until 4).map { u16(4 + 16 + it * 2) ?: return null }
                intArrayOf(v[0], v[1], v[2])
            }
            else -> return null
        }
        if (rgb.any { it <= 0 }) return null
        return FloatArray(3) { rgb[it].toFloat() / rgb[1] }
    }
}

/**
 * Turns sensor data into sRGB pixels: black/white normalisation, white balance (with warmth),
 * neutral clipping, exposure, camera → sRGB matrix, a highlight shoulder, the sRGB curve.
 *
 * [renderHalf] makes one pixel from each 2×2 block (fast, for previews); [renderFull] does a
 * bilinear demosaic at full resolution (for export). Both write ARGB ints for a range of rows, so
 * callers can render bands in parallel.
 */
public class RawDeveloper(private val raw: RawImage, private val meta: RawMeta, settings: RawSettings = RawSettings()) {
    public val fullWidth: Int = meta.crop[2]
    public val fullHeight: Int = meta.crop[3]
    public val halfWidth: Int = fullWidth / 2
    public val halfHeight: Int = fullHeight / 2

    private val left = meta.crop[0]
    private val top = meta.crop[1]

    /** Raw value → white-balanced, clipped, exposed linear value, per channel. */
    private val scale: Array<FloatArray>
    private val m = meta.camToSrgb
    private val shoulder = Shoulder(settings.highlights)
    private val oetf = IntArray(OETF_SIZE + 1) { i -> (srgb(i.toDouble() / OETF_SIZE) * 255).roundToInt().coerceIn(0, 255) }

    init {
        val warm = 2.0.pow(0.4 * settings.warmth.coerceIn(-1f, 1f)).toFloat()
        val wb = floatArrayOf(meta.wb[0] * warm, meta.wb[1], meta.wb[2] / warm)
        val minWb = wb.min()
        val gain = 2.0.pow(settings.exposure.coerceIn(-2f, 2f).toDouble()).toFloat()
        val range = (meta.white - meta.black).coerceAtLeast(1).toFloat()
        scale = Array(3) { ch ->
            FloatArray(65_536) { v ->
                val n = ((v - meta.black) / range).coerceAtLeast(0f)
                // Normalising to the smallest multiplier and clipping at 1 makes clipped highlights neutral.
                (n * wb[ch] / minWb).coerceAtMost(1f) * gain
            }
        }
    }

    private fun colour(x: Int, y: Int): Int = meta.cfa[((y and 1) shl 1) or (x and 1)]

    /** Writes rows [from] until [to] of the half-size image (width [halfWidth]) into [out]. */
    public fun renderHalf(out: IntArray, from: Int = 0, to: Int = halfHeight) {
        val rgb = FloatArray(3)
        for (y in from until to) {
            val sy = top + y * 2
            for (x in 0 until halfWidth) {
                val sx = left + x * 2
                rgb[0] = 0f; rgb[1] = 0f; rgb[2] = 0f
                for (dy in 0..1) for (dx in 0..1) {
                    val c = colour(sx + dx, sy + dy)
                    val v = scale[c][raw[sx + dx, sy + dy]]
                    if (c == 1) rgb[1] += v * 0.5f else rgb[c] = v
                }
                out[y * halfWidth + x] = toArgb(rgb)
            }
        }
    }

    /** Writes rows [from] until [to] of the full image (width [fullWidth]), demosaiced bilinearly. */
    public fun renderFull(out: IntArray, from: Int = 0, to: Int = fullHeight) {
        val sum = FloatArray(3)
        val n = IntArray(3)
        val rgb = FloatArray(3)
        val maxX = raw.width - 1
        val maxY = raw.height - 1
        for (y in from until to) {
            val sy = top + y
            for (x in 0 until fullWidth) {
                val sx = left + x
                sum[0] = 0f; sum[1] = 0f; sum[2] = 0f
                n[0] = 0; n[1] = 0; n[2] = 0
                // In a Bayer pattern, averaging each colour over the 3×3 neighbourhood is bilinear demosaicing.
                for (dy in -1..1) {
                    val yy = (sy + dy).coerceIn(0, maxY)
                    for (dx in -1..1) {
                        val xx = (sx + dx).coerceIn(0, maxX)
                        val c = colour(xx, yy)
                        sum[c] += scale[c][raw[xx, yy]]
                        n[c]++
                    }
                }
                for (c in 0 until 3) rgb[c] = if (n[c] > 0) sum[c] / n[c] else 0f
                out[y * fullWidth + x] = toArgb(rgb)
            }
        }
    }

    private fun toArgb(cam: FloatArray): Int {
        var r = m[0] * cam[0] + m[1] * cam[1] + m[2] * cam[2]
        var g = m[3] * cam[0] + m[4] * cam[1] + m[5] * cam[2]
        var b = m[6] * cam[0] + m[7] * cam[1] + m[8] * cam[2]
        r = r.coerceAtLeast(0f)
        g = g.coerceAtLeast(0f)
        b = b.coerceAtLeast(0f)
        // The shoulder scales by the brightest channel, which keeps hues.
        val peak = maxOf(r, g, b)
        if (peak > 0f) {
            val k = shoulder.map(peak) / peak
            r *= k; g *= k; b *= k
        }
        return (0xFF shl 24) or (oetf[(r * OETF_SIZE).toInt().coerceIn(0, OETF_SIZE)] shl 16) or
            (oetf[(g * OETF_SIZE).toInt().coerceIn(0, OETF_SIZE)] shl 8) or oetf[(b * OETF_SIZE).toInt().coerceIn(0, OETF_SIZE)]
    }

    /** Values above [KNEE] roll off smoothly so the white point maps to 1 (C¹ at the knee). */
    private class Shoulder(highlights: Float) {
        private val white = 1f + 3f * highlights.coerceIn(0f, 1f)
        private val a = (white - KNEE) / (1f - KNEE)

        fun map(x: Float): Float = when {
            white <= 1f || x <= KNEE -> x.coerceAtMost(1f)
            x >= white -> 1f
            else -> {
                val t = (x - KNEE) / (white - KNEE)
                KNEE + (1f - KNEE) * (t * a / (1f + (a - 1f) * t))
            }
        }
    }

    public companion object {
        private const val KNEE = 0.7f
        private const val OETF_SIZE = 4096

        /** The sRGB transfer curve, linear → encoded (0..1). */
        public fun srgb(x: Double): Double = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055

        /** Its inverse, encoded → linear. */
        public fun linear(x: Double): Double = if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)

        /** The visible area of a [width] × [height] sensor for a body whose JPEGs are [outW] × [outH], centred, even origin. */
        public fun centredCrop(width: Int, height: Int, outW: Int, outH: Int): IntArray {
            val w = minOf(outW, width) and 1.inv()
            val h = minOf(outH, height) and 1.inv()
            return intArrayOf(((width - w) / 2) and 1.inv(), ((height - h) / 2) and 1.inv(), w, h)
        }
    }
}

/**
 * The reverse of [RawDeveloper] at default settings: makes a sensor mosaic that develops back to
 * the given sRGB picture. For tests and the demo camera's NEFs.
 */
public object RawSynth {
    /** Mosaic samples (0..[RawMeta.white]) for [pixels] (ARGB, [width] × [height], filling the crop). */
    public fun mosaic(pixels: IntArray, width: Int, height: Int, meta: RawMeta, sensorW: Int, sensorH: Int): ShortArray {
        val inv = CameraColour.invert3(DoubleArray(9) { meta.camToSrgb[it].toDouble() })
        val minWb = meta.wb.min()
        val out = ShortArray(sensorW * sensorH)
        val range = meta.white - meta.black
        for (sy in 0 until sensorH) for (sx in 0 until sensorW) {
            val x = (sx - meta.crop[0]).coerceIn(0, width - 1)
            val y = (sy - meta.crop[1]).coerceIn(0, height - 1)
            val p = pixels[y * width + x]
            val lin = doubleArrayOf(
                RawDeveloper.linear(((p shr 16) and 0xFF) / 255.0),
                RawDeveloper.linear(((p shr 8) and 0xFF) / 255.0),
                RawDeveloper.linear((p and 0xFF) / 255.0),
            )
            val c = meta.cfa[((sy and 1) shl 1) or (sx and 1)]
            val cam = inv[c * 3] * lin[0] + inv[c * 3 + 1] * lin[1] + inv[c * 3 + 2] * lin[2]
            val n = (cam / (meta.wb[c] / minWb)).coerceIn(0.0, 1.0)
            out[sy * sensorW + sx] = (meta.black + n * range).roundToInt().toShort()
        }
        return out
    }
}
