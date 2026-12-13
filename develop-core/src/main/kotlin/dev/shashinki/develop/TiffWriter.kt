package dev.shashinki.develop

import java.io.ByteArrayOutputStream

/** One IFD entry to write; [value] is already encoded in the writer's byte order. */
public class TiffWriterEntry(public val tag: Int, public val type: Int, public val count: Int, public val value: ByteArray)

/**
 * Writes a TIFF in either byte order: blobs and IFDs are appended in call order, and each call
 * returns where it went (relative to the TIFF start), so an IFD can point at data written before it.
 * Used to rebuild a NEF's EXIF for an export (R2) and to make the demo camera's NEFs.
 */
public class TiffWriter(public val big: Boolean) {
    private val out = ByteArrayOutputStream().apply {
        write(if (big) byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42) else byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0))
        write(ByteArray(4))
    }
    /** Where the next write goes. */
    public val position: Long get() = out.size().toLong()

    /** An encoded u16 in this writer's byte order. */
    public fun u16(v: Int): ByteArray = if (big) byteArrayOf((v shr 8).toByte(), v.toByte()) else byteArrayOf(v.toByte(), (v shr 8).toByte())
    /** An encoded u32 in this writer's byte order. */
    public fun u32(v: Long): ByteArray = if (big) {
        byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    } else {
        byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    }

    public fun short(tag: Int, vararg v: Int): TiffWriterEntry = TiffWriterEntry(tag, Tiff.TYPE_SHORT, v.size, v.fold(ByteArray(0)) { a, x -> a + u16(x) })
    public fun long(tag: Int, vararg v: Long): TiffWriterEntry = TiffWriterEntry(tag, Tiff.TYPE_LONG, v.size, v.fold(ByteArray(0)) { a, x -> a + u32(x) })
    public fun byte(tag: Int, vararg v: Int): TiffWriterEntry = TiffWriterEntry(tag, Tiff.TYPE_BYTE, v.size, ByteArray(v.size) { v[it].toByte() })
    public fun ascii(tag: Int, s: String): TiffWriterEntry = (s.toByteArray(Charsets.ISO_8859_1) + 0).let { TiffWriterEntry(tag, Tiff.TYPE_ASCII, it.size, it) }
    public fun undefined(tag: Int, b: ByteArray): TiffWriterEntry = TiffWriterEntry(tag, Tiff.TYPE_UNDEFINED, b.size, b)
    public fun rational(tag: Int, vararg r: Rational): TiffWriterEntry = TiffWriterEntry(tag, Tiff.TYPE_RATIONAL, r.size, r.fold(ByteArray(0)) { a, x -> a + u32(x.num) + u32(x.den) })

    /** Appends [bytes] at an even offset and returns it. */
    public fun blob(bytes: ByteArray): Long {
        if (out.size() % 2 == 1) out.write(0)
        val at = position
        out.write(bytes)
        return at
    }

    /** Writes out-of-line values, then the IFD; returns the IFD's offset. */
    public fun ifd(entries: List<TiffWriterEntry>, next: Long = 0): Long {
        val sorted = entries.sortedBy { it.tag }
        val valueAt = sorted.associateWith { e -> if (e.value.size > 4) blob(e.value) else null }
        if (out.size() % 2 == 1) out.write(0)
        val at = position
        out.write(u16(sorted.size))
        for (e in sorted) {
            out.write(u16(e.tag))
            out.write(u16(e.type))
            out.write(u32(e.count.toLong()))
            out.write(valueAt[e]?.let(::u32) ?: e.value.copyOf(4))
        }
        out.write(u32(next))
        return at
    }

    /** The TIFF, with its header pointing at [ifd0]. */
    public fun finish(ifd0: Long): ByteArray = out.toByteArray().also { u32(ifd0).copyInto(it, 4) }
}
