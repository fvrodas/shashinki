package dev.shashinki.develop

import java.util.TreeMap

/** Why a TIFF structure couldn't be read. */
public sealed class TiffException(message: String) : Exception(message) {
    /**
     * The bytes `[offset, offset + length)` of the file aren't loaded. The caller may fetch them
     * (e.g. with GetPartialObject) and try again.
     */
    public class Missing(public val offset: Long, public val length: Int) :
        TiffException("bytes $offset..${offset + length} are not loaded")

    /** The structure is invalid (bad header, absurd counts, offsets past the end of the file). */
    public class Malformed(message: String) : TiffException(message)
}

/**
 * Some byte ranges of a file of [size] bytes, so a large file (a 5 MB NEF on the camera) can be
 * parsed while only the parts its structure points at are downloaded.
 */
public class SparseBytes(public val size: Long) {
    private val chunks = TreeMap<Long, ByteArray>()

    /** Adds the bytes at [offset]. Overlapping ranges are fine. */
    public fun add(offset: Long, bytes: ByteArray) {
        require(offset >= 0 && offset + bytes.size <= size) { "range $offset+${bytes.size} is outside a $size-byte file" }
        if (bytes.isNotEmpty()) chunks[offset] = maxOf(chunks[offset] ?: bytes, bytes, compareBy { it.size })
    }

    /** Bytes held, counting overlaps once per chunk. */
    public val loaded: Long get() = chunks.values.sumOf { it.size.toLong() }

    /** Whether all of `[offset, offset + length)` is loaded. */
    public fun has(offset: Long, length: Int): Boolean {
        var at = offset
        val end = offset + length
        while (at < end) {
            val (start, bytes) = covering(at) ?: return false
            at = start + bytes.size
        }
        return true
    }

    /** The byte at [at]. @throws TiffException.Missing */
    public fun u8(at: Long): Int {
        val (start, bytes) = covering(at) ?: throw TiffException.Missing(at, 1)
        return bytes[(at - start).toInt()].toInt() and 0xFF
    }

    /** `[offset, offset + length)` as an array. @throws TiffException.Missing if any of it isn't loaded */
    public fun bytes(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > size) throw TiffException.Malformed("range $offset+$length is outside the file")
        ensure(offset, length)
        return ByteArray(length) { u8(offset + it).toByte() }
    }

    /** @throws TiffException.Missing naming the whole range when any of it isn't loaded */
    public fun ensure(offset: Long, length: Int) {
        if (offset < 0 || offset + length > size) throw TiffException.Malformed("range $offset+$length is outside the file")
        if (!has(offset, length)) throw TiffException.Missing(offset, length)
    }

    private fun covering(at: Long): Pair<Long, ByteArray>? {
        for ((start, bytes) in chunks.headMap(at, true).descendingMap()) {
            if (at < start + bytes.size) return start to bytes
        }
        return null
    }

    public companion object {
        /** A fully loaded file. */
        public fun of(bytes: ByteArray): SparseBytes = SparseBytes(bytes.size.toLong()).also { it.add(0, bytes) }
    }
}

/** One IFD entry. [valueOffset] is absolute in the file: inline values point into the entry itself. */
public data class TiffEntry(val tag: Int, val type: Int, val count: Long, val valueOffset: Long) {
    /** Bytes the value takes. */
    val byteLength: Long get() = Tiff.typeSize(type) * count
}

/** An image file directory: its entries by tag and the next IFD's offset (relative to the TIFF base, 0 = none). */
public class Ifd(
    /** Absolute offset of the IFD in the file. */
    public val offset: Long,
    public val entries: Map<Int, TiffEntry>,
    public val next: Long,
) {
    public operator fun get(tag: Int): TiffEntry? = entries[tag]
}

/**
 * Reads TIFF structures (both byte orders) from a [SparseBytes]. Offsets inside the TIFF are
 * relative to [base], where its header starts: 0 for a NEF file, 10 inside an EXIF APP1 segment or
 * a Nikon MakerNote. Methods throw [TiffException.Missing] when the bytes they need aren't loaded.
 */
public class Tiff private constructor(
    public val source: SparseBytes,
    /** Absolute offset of the TIFF header. */
    public val base: Long,
    public val bigEndian: Boolean,
) {
    /** Absolute offset of a TIFF-relative one. */
    public fun absolute(relative: Long): Long = base + relative

    public fun u16(at: Long): Int {
        val a = source.u8(at)
        val b = source.u8(at + 1)
        return if (bigEndian) (a shl 8) or b else a or (b shl 8)
    }

    public fun u32(at: Long): Long {
        val a = u16(at).toLong()
        val b = u16(at + 2).toLong()
        return if (bigEndian) (a shl 16) or b else a or (b shl 16)
    }

    /** IFD0's offset, relative to [base]. */
    public val firstIfd: Long get() = u32(base + 4)

    /** Reads the IFD at [relative] (to [base]). */
    public fun ifd(relative: Long): Ifd {
        val at = absolute(relative)
        if (relative < 8 || at + 2 > source.size) throw TiffException.Malformed("IFD offset $relative is outside the file")
        source.ensure(at, 2)
        val n = u16(at)
        if (n == 0 || n > MAX_ENTRIES) throw TiffException.Malformed("IFD at $at has $n entries")
        val length = 2 + n * 12 + 4
        if (at + length > source.size) throw TiffException.Malformed("IFD at $at runs past the end of the file")
        source.ensure(at, length)
        val entries = LinkedHashMap<Int, TiffEntry>(n)
        for (k in 0 until n) {
            val e = at + 2 + k * 12
            val type = u16(e + 2)
            val count = u32(e + 4)
            val bytes = typeSize(type) * count
            val valueOffset = if (bytes <= 4) e + 8 else absolute(u32(e + 8))
            if (bytes > 4 && valueOffset + bytes > source.size) continue // a broken entry; skip it
            val tag = u16(e)
            entries[tag] = TiffEntry(tag, type, count, valueOffset)
        }
        return Ifd(at, entries, u32(at + 2 + n * 12))
    }

    /** Integer values (BYTE, SHORT, LONG, SLONG, IFD) as longs. */
    public fun ints(e: TiffEntry): LongArray {
        val size = typeSize(e.type)
        if (e.count > MAX_VALUES) throw TiffException.Malformed("tag 0x%04X has ${e.count} values".format(e.tag))
        source.ensure(e.valueOffset, (size * e.count).toInt())
        return LongArray(e.count.toInt()) { i ->
            val at = e.valueOffset + i * size
            when (e.type) {
                TYPE_BYTE, TYPE_UNDEFINED -> source.u8(at).toLong()
                TYPE_SHORT -> u16(at).toLong()
                TYPE_LONG, TYPE_IFD -> u32(at)
                TYPE_SLONG -> u32(at).toInt().toLong()
                else -> throw TiffException.Malformed("tag 0x%04X is not an integer (type ${e.type})".format(e.tag))
            }
        }
    }

    /** The first integer value, or `null` if the entry isn't an integer. */
    public fun int(e: TiffEntry): Long? = try {
        ints(e).firstOrNull()
    } catch (_: TiffException.Malformed) {
        null
    }

    /** RATIONAL values. */
    public fun rationals(e: TiffEntry): List<Rational> {
        if (e.type != TYPE_RATIONAL) return emptyList()
        source.ensure(e.valueOffset, (8 * e.count).toInt())
        return List(e.count.toInt()) { i -> Rational(u32(e.valueOffset + 8L * i), u32(e.valueOffset + 8L * i + 4)) }
    }

    /** An ASCII value without its NUL and trailing spaces, or `null` if empty or not ASCII. */
    public fun ascii(e: TiffEntry): String? {
        if (e.type != TYPE_ASCII) return null
        val bytes = source.bytes(e.valueOffset, e.count.toInt())
        return String(bytes, Charsets.ISO_8859_1).trimEnd('\u0000', ' ').ifEmpty { null }
    }

    /** The raw bytes of a value. */
    public fun bytes(e: TiffEntry): ByteArray = source.bytes(e.valueOffset, e.byteLength.toInt())

    public companion object {
        public const val TYPE_BYTE: Int = 1
        public const val TYPE_ASCII: Int = 2
        public const val TYPE_SHORT: Int = 3
        public const val TYPE_LONG: Int = 4
        public const val TYPE_RATIONAL: Int = 5
        public const val TYPE_UNDEFINED: Int = 7
        public const val TYPE_SLONG: Int = 9
        public const val TYPE_IFD: Int = 13

        private const val MAX_ENTRIES = 1_000
        private const val MAX_VALUES = 1_000_000L

        /** Bytes per value of a TIFF type. */
        public fun typeSize(type: Int): Long = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11, 13 -> 4
            5, 10, 12 -> 8
            else -> 1
        }

        /**
         * A reader for the TIFF whose header starts at [base], or `null` if there is no valid
         * header there. @throws TiffException.Missing if the header isn't loaded
         */
        public fun of(source: SparseBytes, base: Long = 0): Tiff? {
            if (base + 8 > source.size) return null
            source.ensure(base, 8)
            val big = when {
                source.u8(base) == 'M'.code && source.u8(base + 1) == 'M'.code -> true
                source.u8(base) == 'I'.code && source.u8(base + 1) == 'I'.code -> false
                else -> return null
            }
            val t = Tiff(source, base, big)
            return t.takeIf { it.u16(base + 2) == 42 }
        }
    }
}
