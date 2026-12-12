package dev.shashinki.develop

import kotlin.math.roundToInt

/**
 * Applies a [Lut] to ARGB pixels (`0xAARRGGBB` ints, as Android bitmaps store them).
 *
 * 3D tables use **tetrahedral** interpolation: as cheap as trilinear, and it keeps hue edges and
 * the grey axis cleaner. 1D tables are baked into a 256-entry table per channel, since inputs are
 * 8-bit. Strength blends in the same 8-bit sRGB space the pixels are in:
 * `out = in + (lut(in) − in) · strength`, rounded. Alpha is passed through.
 *
 * Instances are immutable and thread-safe, so callers can split an image into row bands and
 * apply them in parallel.
 */
public class LutApplier(public val lut: Lut) {
    private val size = lut.size
    private val data: FloatArray = (lut as? Lut.Lut3D)?.data ?: FloatArray(0)

    // Input value v (0..255) → table coordinate, per channel, with the domain mapping folded in.
    private val coord: Array<FloatArray> = Array(3) { c ->
        val lo = lut.domainMin[c]
        val hi = lut.domainMax[c]
        val scale = (size - 1) / (hi - lo)
        FloatArray(256) { v -> ((v / 255f - lo) * scale).coerceIn(0f, (size - 1).toFloat()) }
    }

    // For 1D tables: the whole curve evaluated at the 256 input levels, per channel (0..1 floats).
    private val curves: Array<FloatArray>? = (lut as? Lut.Lut1D)?.let { l1 ->
        Array(3) { c ->
            FloatArray(256) { v ->
                val x = coord[c][v]
                val i = x.toInt().coerceAtMost(size - 2)
                val f = x - i
                val a = l1.data[i * 3 + c]
                val b = l1.data[(i + 1) * 3 + c]
                a + (b - a) * f
            }
        }
    }

    /**
     * Applies the table to `pixels[from until to]` in place, at [strength] (0..1).
     * Several threads may call this on disjoint ranges of the same array.
     */
    public fun apply(pixels: IntArray, strength: Float = 1f, from: Int = 0, to: Int = pixels.size) {
        apply(pixels, pixels, strength, from, to)
    }

    /** Applies the table to `src[from until to]`, writing the same range of [dst] (which may be [src]). */
    public fun apply(src: IntArray, dst: IntArray, strength: Float, from: Int = 0, to: Int = src.size) {
        val s = strength.coerceIn(0f, 1f)
        val out = FloatArray(3)
        for (i in from until to) {
            val p = src[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            lookup(r, g, b, out)
            val nr = blend(r, out[0], s)
            val ng = blend(g, out[1], s)
            val nb = blend(b, out[2], s)
            dst[i] = (p and ALPHA) or (nr shl 16) or (ng shl 8) or nb
        }
    }

    /** The table's output for one 8-bit colour, as 0..1 floats (not clamped). */
    public fun lookup(r: Int, g: Int, b: Int, out: FloatArray) {
        val c = curves
        if (c != null) {
            out[0] = c[0][r]
            out[1] = c[1][g]
            out[2] = c[2][b]
            return
        }
        tetrahedral(coord[0][r], coord[1][g], coord[2][b], out)
    }

    private fun tetrahedral(x: Float, y: Float, z: Float, out: FloatArray) {
        val n = size
        val r0 = x.toInt().coerceAtMost(n - 2)
        val g0 = y.toInt().coerceAtMost(n - 2)
        val b0 = z.toInt().coerceAtMost(n - 2)
        val dr = x - r0
        val dg = y - g0
        val db = z - b0
        val sr = 3
        val sg = n * 3
        val sb = n * n * 3
        val c000 = (b0 * n * n + g0 * n + r0) * 3
        val c100 = c000 + sr
        val c010 = c000 + sg
        val c001 = c000 + sb
        val c110 = c000 + sr + sg
        val c101 = c000 + sr + sb
        val c011 = c000 + sg + sb
        val c111 = c000 + sr + sg + sb
        val d = data
        for (ch in 0 until 3) {
            val v000 = d[c000 + ch]
            val v111 = d[c111 + ch]
            out[ch] = if (dr > dg) {
                when {
                    dg > db -> v000 + dr * (d[c100 + ch] - v000) + dg * (d[c110 + ch] - d[c100 + ch]) + db * (v111 - d[c110 + ch])
                    dr > db -> v000 + dr * (d[c100 + ch] - v000) + db * (d[c101 + ch] - d[c100 + ch]) + dg * (v111 - d[c101 + ch])
                    else -> v000 + db * (d[c001 + ch] - v000) + dr * (d[c101 + ch] - d[c001 + ch]) + dg * (v111 - d[c101 + ch])
                }
            } else {
                when {
                    db > dg -> v000 + db * (d[c001 + ch] - v000) + dg * (d[c011 + ch] - d[c001 + ch]) + dr * (v111 - d[c011 + ch])
                    db > dr -> v000 + dg * (d[c010 + ch] - v000) + db * (d[c011 + ch] - d[c010 + ch]) + dr * (v111 - d[c011 + ch])
                    else -> v000 + dg * (d[c010 + ch] - v000) + dr * (d[c110 + ch] - d[c010 + ch]) + db * (v111 - d[c110 + ch])
                }
            }
        }
    }

    private fun blend(v: Int, lut: Float, s: Float): Int {
        val target = lut * 255f
        return (v + (target - v) * s).roundToInt().coerceIn(0, 255)
    }

    private companion object {
        const val ALPHA = 0xFF shl 24
    }
}
