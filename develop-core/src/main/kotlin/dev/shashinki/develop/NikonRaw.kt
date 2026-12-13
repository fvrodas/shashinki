package dev.shashinki.develop

/** Why raw data couldn't be decoded. */
public class RawException(message: String) : Exception(message)

/**
 * Sensor data as read from the file: one value per photosite, row by row, [width] × [height],
 * before any colour processing. [errors] counts samples that fell outside the curve, a sign of a
 * misread file.
 */
public class RawImage(public val width: Int, public val height: Int, public val data: ShortArray, public val errors: Int = 0) {
    init {
        require(data.size == width * height) { "raw ${width}x$height needs ${width * height} samples, got ${data.size}" }
    }

    /** The value at [x], [y] (0..65535). */
    public operator fun get(x: Int, y: Int): Int = data[y * width + x].toInt() and 0xFFFF
}

/**
 * The decoding parameters in a NEF's linearization table (MakerNote 0x0096): the starting
 * predictors, the curve from coded values to sensor values, and the Huffman tree.
 */
public class NikonCurve(
    /** Starting predictors: [row parity][column parity], as `[r0c0, r0c1, r1c0, r1c1]`. */
    public val predictors: IntArray,
    /** Coded value → sensor value. */
    public val curve: IntArray,
    /** Coded values must stay below this; later ones count as errors. */
    public val max: Int,
    /** Row where the second Huffman tree takes over, 0 for none. */
    public val split: Int,
    /** Index into the Huffman trees (0 lossy, 2 lossless). */
    public val tree: Int,
) {
    /** The largest sensor value the curve gives (the white level). */
    public val white: Int get() = curve.take(max.coerceAtMost(curve.size)).maxOrNull() ?: 4095
}

/**
 * Nikon's compressed NEF raw data (TIFF compression 34713), written from the public description
 * of the format; no converter's code is copied (AGENTS rule 8). Values are Huffman-coded
 * differences from a predictor per column parity; the first two columns of each row predict
 * from the same columns two rows up. The decoded values go through the linearization curve.
 */
public object NikonDecoder {
    /**
     * Huffman trees as (code count per length 1..16, symbols). The low four bits of a symbol are
     * the difference's bit length; the high bits a left shift (only the post-split tree uses it).
     * The 12-bit lossy tree has one symbol fewer than codes; the last code means 0.
     */
    private val TREES = arrayOf(
        intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 2, 0, 0, 0, 0, 0, 0) to intArrayOf(5, 4, 3, 6, 2, 7, 1, 0, 8, 9, 11, 10, 12, 0),
        intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 2, 0, 0, 0, 0, 0, 0) to intArrayOf(0x39, 0x5A, 0x38, 0x27, 0x16, 5, 4, 3, 2, 1, 0, 11, 12, 12),
        intArrayOf(0, 1, 4, 2, 3, 1, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0) to intArrayOf(5, 4, 6, 3, 7, 2, 8, 1, 9, 0, 10, 11, 12),
    )

    /** Tree index for 12-bit lossy data (the D70's). */
    public const val TREE_LOSSY: Int = 0

    /** Tree index for 12-bit lossless data. */
    public const val TREE_LOSSLESS: Int = 2

    /**
     * Parses a linearization table. [bigEndian] is the MakerNote's byte order.
     *
     * @throws RawException for an unsupported layout (e.g. 14-bit data).
     */
    public fun parseCurve(table: ByteArray, bigEndian: Boolean, bitsPerSample: Int = 12): NikonCurve {
        if (bitsPerSample != 12) throw RawException("$bitsPerSample-bit NEFs are not supported yet")
        if (table.size < 12) throw RawException("linearization table too short (${table.size} B)")
        fun u16(at: Int): Int {
            if (at + 2 > table.size) throw RawException("linearization table ends at $at")
            val a = table[at].toInt() and 0xFF
            val b = table[at + 1].toInt() and 0xFF
            return if (bigEndian) (a shl 8) or b else a or (b shl 8)
        }
        val ver0 = table[0].toInt() and 0xFF
        val ver1 = table[1].toInt() and 0xFF
        // Newer bodies put 2110 bytes before the predictors.
        val base = if (ver0 == 0x49 || ver1 == 0x58) 2 + 2110 else 2
        val predictors = IntArray(4) { u16(base + it * 2) }
        val tree = if (ver0 == 0x46) TREE_LOSSLESS else TREE_LOSSY
        var max = 1 shl bitsPerSample
        val csize = u16(base + 8)
        val step = if (csize > 1) max / (csize - 1) else 0
        var curve = IntArray(0x10000) { it }
        var split = 0
        if (ver0 == 0x44 && ver1 == 0x20 && step > 0) {
            // Sparse curve points, linearly interpolated, and a row where the tree changes.
            val sparse = IntArray(max + step + 1)
            for (i in 0 until csize) sparse[i * step] = u16(base + 10 + i * 2)
            curve = IntArray(max) { i ->
                val r = i % step
                (sparse[i - r] * (step - r) + sparse[i - r + step] * r) / step
            }
            split = u16(562)
        } else if (ver0 != 0x46 && csize in 1..0x4001) {
            curve = IntArray(csize) { u16(base + 10 + it * 2) }
            max = csize
        }
        while (max > 2 && curve[max - 2] == curve[max - 1]) max--
        return NikonCurve(predictors, curve, max, split, tree)
    }

    /**
     * Decodes [height] rows of [width] samples from [data] starting at [offset].
     *
     * @throws RawException if the data ends early.
     */
    public fun decode(data: ByteArray, offset: Int, width: Int, height: Int, curve: NikonCurve): RawImage {
        val out = ShortArray(width * height)
        val bits = BitReader(data, offset)
        var huff = Huffman.of(TREES[curve.tree])
        val vpred = curve.predictors.copyOf() // [r0c0, r0c1, r1c0, r1c1]
        val hpred = IntArray(2)
        var max = curve.max
        var min = 0
        var errors = 0
        val lastCurve = curve.curve.size - 1
        for (row in 0 until height) {
            if (curve.split > 0 && row == curve.split) {
                huff = Huffman.of(TREES[curve.tree + 1])
                min = 16
                max += min shl 1
            }
            for (col in 0 until width) {
                val sym = huff.decode(bits)
                val len = sym and 15
                val shl = sym ushr 4
                val diff = if (len == 0) {
                    0
                } else {
                    var d = (((bits.read(len - shl) shl 1) + 1) shl shl) ushr 1
                    if (d and (1 shl (len - 1)) == 0) d -= (1 shl len) - (if (shl == 0) 1 else 0)
                    d
                }
                val p = col and 1
                if (col < 2) {
                    val v = (row and 1) * 2 + col
                    vpred[v] += diff
                    hpred[col] = vpred[v]
                } else {
                    hpred[p] += diff
                }
                val coded = hpred[p]
                if (coded + min !in 0 until max) errors++
                out[row * width + col] = curve.curve[coded.coerceIn(0, minOf(0x3FFF, lastCurve))].toShort()
            }
            if (bits.overrun) throw RawException("raw data ends at row $row of $height")
        }
        return RawImage(width, height, out, errors)
    }

    /** Canonical Huffman decoding through a 16-bit lookup table. */
    private class Huffman(private val table: IntArray) {
        fun decode(bits: BitReader): Int {
            val e = table[bits.peek16()]
            if (e < 0) throw RawException("invalid Huffman code")
            bits.skip(e ushr 8)
            return e and 0xFF
        }

        companion object {
            private val cache = HashMap<Int, Huffman>()

            @Synchronized
            fun of(tree: Pair<IntArray, IntArray>): Huffman = cache.getOrPut(System.identityHashCode(tree)) { build(tree) }

            private fun build(tree: Pair<IntArray, IntArray>): Huffman {
                val (counts, symbols) = tree
                val table = IntArray(1 shl 16) { -1 }
                var code = 0
                var k = 0
                for (len in 1..16) {
                    repeat(counts[len - 1]) {
                        val sym = symbols.getOrElse(k++) { 0 }
                        val from = code shl (16 - len)
                        val to = (code + 1) shl (16 - len)
                        for (i in from until to) table[i] = (len shl 8) or sym
                        code++
                    }
                    code = code shl 1
                }
                return Huffman(table)
            }
        }
    }

    /** Most-significant-bit-first reader; past the end it reads zeros and sets [overrun]. */
    private class BitReader(private val data: ByteArray, private val start: Int) {
        private var pos = start
        private var buf = 0L
        private var count = 0

        /** More bits consumed than the data holds (prefetched zeros don't count until used). */
        val overrun: Boolean get() = (pos - start).toLong() * 8 - count > (data.size - start).toLong() * 8

        private fun fill() {
            while (count <= 56) {
                val byte = if (pos < data.size) data[pos].toInt() and 0xFF else 0
                pos++
                buf = buf or (byte.toLong() shl (56 - count))
                count += 8
            }
        }

        fun peek16(): Int {
            if (count < 16) fill()
            return (buf ushr 48).toInt() and 0xFFFF
        }

        fun skip(n: Int) {
            if (count < n) fill()
            buf = buf shl n
            count -= n
        }

        fun read(n: Int): Int {
            if (n == 0) return 0
            if (count < n) fill()
            val v = (buf ushr (64 - n)).toInt() and ((1 shl n) - 1)
            skip(n)
            return v
        }
    }
}

/**
 * Writes Nikon-compressed raw data: the inverse of [NikonDecoder] for the 12-bit lossy tree with
 * an identity curve, which makes it lossless. Used for tests and for the demo camera's NEFs.
 */
public object NikonEncoder {
    private val COUNTS = intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 2, 0, 0, 0, 0, 0, 0)
    private val SYMBOLS = intArrayOf(5, 4, 3, 6, 2, 7, 1, 0, 8, 9, 11, 10, 12)

    /** Starting predictor for every column parity. */
    public const val PREDICTOR: Int = 2048

    /** A linearization table (big-endian) with identity curve of 4096 entries and [PREDICTOR] start values. */
    public fun identityTable(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(0x44)
        out.write(0x10)
        repeat(4) { out.write(PREDICTOR shr 8); out.write(PREDICTOR and 0xFF) }
        out.write(4096 shr 8)
        out.write(4096 and 0xFF)
        for (i in 0 until 4096) { out.write(i shr 8); out.write(i and 0xFF) }
        return out.toByteArray()
    }

    /** Encodes 12-bit samples (0..4095), row by row. */
    public fun encode(samples: ShortArray, width: Int, height: Int): ByteArray {
        // Canonical codes per bit length (the first code for a symbol wins).
        val codes = IntArray(13) { -1 }
        val lengths = IntArray(13)
        var code = 0
        var k = 0
        for (len in 1..16) {
            repeat(COUNTS[len - 1]) {
                val sym = SYMBOLS.getOrElse(k++) { 0 }
                if (codes[sym] < 0) {
                    codes[sym] = code
                    lengths[sym] = len
                }
                code++
            }
            code = code shl 1
        }
        val w = BitWriter()
        val vpred = IntArray(4) { PREDICTOR }
        val hpred = IntArray(2)
        for (row in 0 until height) for (col in 0 until width) {
            val value = samples[row * width + col].toInt() and 0xFFFF
            val p = col and 1
            val pred = if (col < 2) vpred[(row and 1) * 2 + col] else hpred[p]
            val diff = value - pred
            val len = if (diff == 0) 0 else 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(diff))
            require(len <= 12) { "difference $diff too large" }
            w.write(codes[len], lengths[len])
            if (len > 0) w.write(if (diff >= 0) diff else diff + (1 shl len) - 1, len)
            if (col < 2) vpred[(row and 1) * 2 + col] = value
            hpred[p] = value
        }
        return w.toByteArray()
    }

    private class BitWriter {
        private val out = java.io.ByteArrayOutputStream()
        private var acc = 0
        private var n = 0

        fun write(value: Int, bits: Int) {
            for (i in bits - 1 downTo 0) {
                acc = (acc shl 1) or ((value ushr i) and 1)
                if (++n == 8) {
                    out.write(acc)
                    acc = 0
                    n = 0
                }
            }
        }

        fun toByteArray(): ByteArray {
            if (n > 0) out.write(acc shl (8 - n))
            return out.toByteArray()
        }
    }
}
