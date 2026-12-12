package dev.shashinki.develop

/**
 * A colour look-up table, as read from a `.cube` file (Adobe Cube LUT Specification 1.0).
 *
 * Values are RGB triplets of floats, nominally 0..1. Input colours are first mapped from
 * [domainMin]..[domainMax] to the table's index range.
 */
public sealed class Lut {
    /** The file's `TITLE`, or `null`. */
    public abstract val title: String?

    /** Lower input bound per channel (r, g, b). */
    public abstract val domainMin: FloatArray

    /** Upper input bound per channel (r, g, b). */
    public abstract val domainMax: FloatArray

    /** Entries per axis. */
    public abstract val size: Int

    /**
     * A 3D table of `size³` RGB entries, red changing fastest: entry (r, g, b) starts at
     * `((b * size + g) * size + r) * 3` in [data].
     */
    public class Lut3D(
        override val size: Int,
        public val data: FloatArray,
        override val title: String? = null,
        override val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
        override val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    ) : Lut() {
        init {
            require(size >= 2) { "3D LUT size $size < 2" }
            require(data.size == size * size * size * 3) { "3D LUT of size $size needs ${size * size * size * 3} floats, got ${data.size}" }
        }

        public companion object {
            /** Builds a [size]³ table by sampling [f] at each grid point (inputs and outputs 0..1). */
            public fun generate(size: Int, title: String? = null, f: (r: Float, g: Float, b: Float, out: FloatArray) -> Unit): Lut3D {
                val data = FloatArray(size * size * size * 3)
                val out = FloatArray(3)
                val step = 1f / (size - 1)
                var i = 0
                for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                    f(r * step, g * step, b * step, out)
                    data[i++] = out[0]
                    data[i++] = out[1]
                    data[i++] = out[2]
                }
                return Lut3D(size, data, title)
            }

            /** The identity table: every colour maps to itself. */
            public fun identity(size: Int): Lut3D = generate(size) { r, g, b, out ->
                out[0] = r
                out[1] = g
                out[2] = b
            }
        }
    }

    /** A 1D table: `size` RGB entries, one curve per channel. */
    public class Lut1D(
        override val size: Int,
        public val data: FloatArray,
        override val title: String? = null,
        override val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
        override val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    ) : Lut() {
        init {
            require(size >= 2) { "1D LUT size $size < 2" }
            require(data.size == size * 3) { "1D LUT of size $size needs ${size * 3} floats, got ${data.size}" }
        }
    }
}
