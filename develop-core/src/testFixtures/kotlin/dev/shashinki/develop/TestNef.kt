package dev.shashinki.develop

import java.io.ByteArrayOutputStream

/** One IFD entry to write; [value] is already encoded in the writer's byte order. */
public class Entry(public val tag: Int, public val type: Int, public val count: Int, public val value: ByteArray)

/** Writes a TIFF in either byte order, appending blobs and IFDs in call order and recording where they went. */
public class TiffWriter(private val big: Boolean) {
    private val out = ByteArrayOutputStream().apply {
        write(if (big) byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42) else byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0))
        write(ByteArray(4))
    }
    public val position: Long get() = out.size().toLong()

    public fun u16(v: Int): ByteArray = if (big) byteArrayOf((v shr 8).toByte(), v.toByte()) else byteArrayOf(v.toByte(), (v shr 8).toByte())
    public fun u32(v: Long): ByteArray = if (big) {
        byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    } else {
        byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    }

    public fun short(tag: Int, vararg v: Int): Entry = Entry(tag, Tiff.TYPE_SHORT, v.size, v.fold(ByteArray(0)) { a, x -> a + u16(x) })
    public fun long(tag: Int, vararg v: Long): Entry = Entry(tag, Tiff.TYPE_LONG, v.size, v.fold(ByteArray(0)) { a, x -> a + u32(x) })
    public fun byte(tag: Int, vararg v: Int): Entry = Entry(tag, Tiff.TYPE_BYTE, v.size, ByteArray(v.size) { v[it].toByte() })
    public fun ascii(tag: Int, s: String): Entry = (s.toByteArray(Charsets.ISO_8859_1) + 0).let { Entry(tag, Tiff.TYPE_ASCII, it.size, it) }
    public fun undefined(tag: Int, b: ByteArray): Entry = Entry(tag, Tiff.TYPE_UNDEFINED, b.size, b)
    public fun rational(tag: Int, vararg r: Rational): Entry = Entry(tag, Tiff.TYPE_RATIONAL, r.size, r.fold(ByteArray(0)) { a, x -> a + u32(x.num) + u32(x.den) })

    public fun blob(bytes: ByteArray): Long {
        if (out.size() % 2 == 1) out.write(0)
        val at = position
        out.write(bytes)
        return at
    }

    /** Writes out-of-line values, then the IFD; returns the IFD's offset. */
    public fun ifd(entries: List<Entry>, next: Long = 0): Long {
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

    public fun finish(ifd0: Long): ByteArray = out.toByteArray().also { u32(ifd0).copyInto(it, 4) }
}

/** A minimal JPEG whose frame header says [width]×[height], padded to about [size] bytes. */
public fun fakeJpeg(width: Int, height: Int, size: Int = 2_000): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    out.write(byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0, 67) + ByteArray(65) { 1 })
    out.write(
        byteArrayOf(
            0xFF.toByte(), 0xC0.toByte(), 0, 17, 8,
            (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(),
            3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
        ),
    )
    out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2))
    out.write(ByteArray(maxOf(0, size - out.size() - 2)) { 0x55 })
    out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
    return out.toByteArray()
}

/**
 * A NEF-shaped file laid out like a D70's: IFD0 (160×120 RGB thumbnail) with two SubIFDs (a JPEG
 * preview and the Nikon-compressed raw strip), an EXIF IFD with a Nikon type-3 MakerNote, then the
 * data. The raw strip is filler: only its position matters here.
 */
public object TestNef {
    public const val PREVIEW_SIZE: Int = 300_000
    public const val RAW_SIZE: Int = 2_000_000
    public val wb: List<Rational> = listOf(Rational(1_789, 1_000), Rational(1_421, 1_000), Rational(1, 1), Rational(1, 1))
    public val linearization: ByteArray = ByteArray(46) { it.toByte() }

    public fun build(big: Boolean = true): ByteArray {
        var offsets = mapOf("thumb" to 0L, "preview" to 0L, "raw" to 0L)
        repeat(2) { offsets = layout(big, offsets).second }
        return layout(big, offsets).first
    }

    private fun layout(big: Boolean, at: Map<String, Long>): Pair<ByteArray, Map<String, Long>> {
        val w = TiffWriter(big)
        val makerNote = TiffWriter(big = true).run {
            val ifd = ifd(listOf(short(0x0093, 1), rational(0x000C, *wb.toTypedArray()), undefined(0x0096, linearization)))
            byteArrayOf('N'.code.toByte(), 'i'.code.toByte(), 'k'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 0, 2, 0x10, 0, 0) + finish(ifd)
        }
        val exif = w.ifd(listOf(w.undefined(0x927C, makerNote), w.short(0x8827, 400)))
        val preview = w.ifd(listOf(w.long(0x00FE, 1), w.short(0x0103, 6), w.long(0x0201, at.getValue("preview")), w.long(0x0202, PREVIEW_SIZE.toLong())))
        val raw = w.ifd(
            listOf(
                w.long(0x00FE, 0), w.long(0x0100, 3_008), w.long(0x0101, 2_000), w.short(0x0102, 12), w.short(0x0103, 34_713),
                w.long(0x0111, at.getValue("raw")), w.long(0x0117, RAW_SIZE.toLong()), w.short(0x828D, 2, 2), w.byte(0x828E, 2, 1, 1, 0),
            ),
        )
        val ifd0 = w.ifd(
            listOf(
                w.long(0x00FE, 1), w.short(0x0100, 160), w.short(0x0101, 120), w.short(0x0102, 8, 8, 8), w.short(0x0103, 1),
                w.ascii(0x010F, "NIKON CORPORATION"), w.ascii(0x0110, "NIKON D70"),
                w.long(0x0111, at.getValue("thumb")), w.long(0x0117, 160L * 120 * 3),
                w.long(0x014A, preview, raw), w.long(0x8769, exif),
            ),
        )
        val thumb = w.blob(ByteArray(160 * 120 * 3) { 7 })
        val jpeg = w.blob(fakeJpeg(3_008, 2_000, PREVIEW_SIZE))
        val strip = w.blob(ByteArray(RAW_SIZE) { (it * 13).toByte() })
        return w.finish(ifd0) to mapOf("thumb" to thumb, "preview" to jpeg, "raw" to strip)
    }
}
