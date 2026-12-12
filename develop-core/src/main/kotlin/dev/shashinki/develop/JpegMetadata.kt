package dev.shashinki.develop

import java.io.ByteArrayOutputStream

/** A TIFF RATIONAL: [num] / [den]. */
public data class Rational(val num: Long, val den: Long) {
    /** The value as a double, or 0 when [den] is 0. */
    public fun toDouble(): Double = if (den == 0L) 0.0 else num.toDouble() / den
}

/**
 * The EXIF fields the app reads or writes. Everything else in a camera's EXIF is carried over
 * byte for byte by [JpegMetadata.splice] (D45) and never needs decoding.
 */
public data class ExifData(
    val make: String? = null,
    val model: String? = null,
    /** EXIF Orientation, 1..8 (1 = upright). */
    val orientation: Int = 1,
    val software: String? = null,
    /** `YYYY:MM:DD HH:MM:SS`. */
    val dateTime: String? = null,
    /** `YYYY:MM:DD HH:MM:SS`, when the photo was taken. */
    val dateTimeOriginal: String? = null,
    val exposureTime: Rational? = null,
    val fNumber: Rational? = null,
    val iso: Int? = null,
    /** Whether a MakerNote (0x927C) is present. */
    val hasMakerNote: Boolean = false,
    /** Whether IFD1 (the embedded thumbnail) is linked. */
    val hasThumbnail: Boolean = false,
)

/**
 * JPEG segment handling for export, entirely in memory (D44, D45): find the camera's EXIF APP1
 * segment, read a few tags, unlink its embedded thumbnail, build EXIF and XMP segments, and splice
 * them into a freshly encoded JPEG.
 */
public object JpegMetadata {
    private const val SOI = 0xD8
    private const val SOS = 0xDA
    private const val EOI = 0xD9
    private const val APP0 = 0xE0
    private const val APP1 = 0xE1
    private val EXIF_HEADER = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
    private const val XMP_NS = "http://ns.adobe.com/xap/1.0/\u0000"

    /** A marker segment: `bytes[start]` is 0xFF, `bytes[end - 1]` its last byte. */
    private class Segment(val marker: Int, val start: Int, val end: Int)

    /** The marker segments before the scan data, or `null` if [jpeg] isn't a JPEG. */
    private fun segments(jpeg: ByteArray): Pair<List<Segment>, Int>? {
        if (jpeg.size < 4 || u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != SOI) return null
        val out = mutableListOf<Segment>()
        var pos = 2
        while (pos + 4 <= jpeg.size) {
            if (u8(jpeg, pos) != 0xFF) return null
            var markerPos = pos + 1
            while (markerPos < jpeg.size && u8(jpeg, markerPos) == 0xFF) markerPos++ // fill bytes
            if (markerPos >= jpeg.size) return null
            val marker = u8(jpeg, markerPos)
            if (marker == SOS || marker == EOI) return out to pos
            if (marker in 0xD0..0xD7 || marker == 0x01) { // standalone markers
                pos = markerPos + 1
                continue
            }
            if (markerPos + 3 > jpeg.size) return null
            val length = (u8(jpeg, markerPos + 1) shl 8) or u8(jpeg, markerPos + 2)
            val end = markerPos + 1 + length
            if (length < 2 || end > jpeg.size) return null
            out += Segment(marker, pos, end)
            pos = end
        }
        return null
    }

    /** The EXIF APP1 segment (marker, length and payload), or `null` if there is none. */
    public fun exifSegment(jpeg: ByteArray): ByteArray? {
        val (segs, _) = segments(jpeg) ?: return null
        val seg = segs.firstOrNull { it.marker == APP1 && isExif(jpeg, it.start + 4) } ?: return null
        return jpeg.copyOfRange(seg.start, seg.end)
    }

    /** Reads [ExifData] from a JPEG, or `null` if it has no readable EXIF. */
    public fun readExif(jpeg: ByteArray): ExifData? = exifSegment(jpeg)?.let(::readExifSegment)

    /** Reads [ExifData] from an EXIF APP1 segment, or `null` if it is malformed. */
    public fun readExifSegment(segment: ByteArray): ExifData? = try {
        val t = Tiff.of(segment) ?: return null
        val ifd0 = t.ifd(t.u32(t.base + 4).toInt()) ?: return null
        val exif = ifd0.entries[TAG_EXIF_IFD]?.let { t.ifd(t.long(it).toInt()) }
        val ifd1 = ifd0.next.takeIf { it != 0L }?.let { t.ifd(it.toInt()) }
        ExifData(
            make = ifd0.entries[TAG_MAKE]?.let(t::ascii),
            model = ifd0.entries[TAG_MODEL]?.let(t::ascii),
            orientation = ifd0.entries[TAG_ORIENTATION]?.let { t.short(it) }?.takeIf { it in 1..8 } ?: 1,
            software = ifd0.entries[TAG_SOFTWARE]?.let(t::ascii),
            dateTime = ifd0.entries[TAG_DATE_TIME]?.let(t::ascii),
            dateTimeOriginal = exif?.entries?.get(TAG_DATE_TIME_ORIGINAL)?.let(t::ascii),
            exposureTime = exif?.entries?.get(TAG_EXPOSURE_TIME)?.let(t::rational),
            fNumber = exif?.entries?.get(TAG_F_NUMBER)?.let(t::rational),
            iso = exif?.entries?.get(TAG_ISO)?.let { t.short(it) },
            hasMakerNote = exif?.entries?.containsKey(TAG_MAKER_NOTE) == true,
            hasThumbnail = ifd1 != null,
        )
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    /**
     * A copy of an EXIF APP1 segment with IFD1 (the embedded thumbnail) unlinked: IFD0's
     * next-IFD offset is set to 0. Nothing else moves, so every other tag, including a MakerNote
     * with internal offsets, stays valid. The old thumbnail bytes remain but are unreachable.
     */
    public fun withoutThumbnail(segment: ByteArray): ByteArray {
        val t = Tiff.of(segment) ?: return segment
        val out = segment.copyOf()
        try {
            val ifd0 = t.u32(t.base + 4).toInt()
            val count = t.u16(t.base + ifd0)
            val next = t.base + ifd0 + 2 + count * 12
            if (next + 4 <= out.size) for (i in 0 until 4) out[next + i] = 0
        } catch (_: IndexOutOfBoundsException) {
            return segment
        }
        return out
    }

    /**
     * An XMP APP1 segment recording how the photo was developed: `xmp:CreatorTool` and
     * `dc:description` (both XML-escaped).
     */
    public fun xmpSegment(description: String, creatorTool: String): ByteArray {
        val xml = """<?xpacket begin="${'﻿'}" id="W5M0MpCehiHzreSzNTczkc9d"?>""" +
            """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
            """<rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmlns:dc="http://purl.org/dc/elements/1.1/">""" +
            """<xmp:CreatorTool>${escape(creatorTool)}</xmp:CreatorTool>""" +
            """<dc:description><rdf:Alt><rdf:li xml:lang="x-default">${escape(description)}</rdf:li></rdf:Alt></dc:description>""" +
            """</rdf:Description></rdf:RDF></x:xmpmeta><?xpacket end="w"?>"""
        return app1(XMP_NS.encodeToByteArray() + xml.encodeToByteArray())
    }

    /** Reads the `dc:description` from a JPEG's XMP segment, or `null`. */
    public fun readXmpDescription(jpeg: ByteArray): String? {
        val (segs, _) = segments(jpeg) ?: return null
        val ns = XMP_NS.encodeToByteArray()
        val seg = segs.firstOrNull { it.marker == APP1 && startsWith(jpeg, it.start + 4, ns) } ?: return null
        val xml = jpeg.copyOfRange(seg.start + 4 + ns.size, seg.end).decodeToString()
        return Regex("""<rdf:li[^>]*>(.*?)</rdf:li>""").find(xml)?.groupValues?.get(1)?.let(::unescape)
    }

    /**
     * Returns [jpeg] with its APP0 (JFIF) and APP1 (EXIF/XMP) segments removed and [segments]
     * inserted right after SOI, in order. EXIF wants to be first, so pass it first.
     *
     * @throws IllegalArgumentException if [jpeg] isn't a JPEG.
     */
    public fun splice(jpeg: ByteArray, vararg segments: ByteArray): ByteArray {
        val (segs, scanStart) = segments(jpeg) ?: throw IllegalArgumentException("not a JPEG")
        val out = ByteArrayOutputStream(jpeg.size + segments.sumOf { it.size })
        out.write(jpeg, 0, 2) // SOI
        segments.forEach { out.write(it) }
        for (s in segs) {
            if (s.marker == APP0 || s.marker == APP1) continue
            out.write(jpeg, s.start, s.end - s.start)
        }
        out.write(jpeg, scanStart, jpeg.size - scanStart)
        return out.toByteArray()
    }

    /**
     * Builds a big-endian ("MM", as Nikon writes it) EXIF APP1 segment from [exif]. Used for the
     * demo camera's photos and for tests; [makerNote] and [thumbnail] add those blocks.
     */
    public fun exifSegment(exif: ExifData, makerNote: ByteArray? = null, thumbnail: ByteArray? = null): ByteArray {
        val ifd0 = buildList {
            exif.make?.let { add(Tag.ascii(TAG_MAKE, it)) }
            exif.model?.let { add(Tag.ascii(TAG_MODEL, it)) }
            add(Tag.short(TAG_ORIENTATION, exif.orientation))
            exif.software?.let { add(Tag.ascii(TAG_SOFTWARE, it)) }
            exif.dateTime?.let { add(Tag.ascii(TAG_DATE_TIME, it)) }
        }
        val exifIfd = buildList {
            exif.exposureTime?.let { add(Tag.rational(TAG_EXPOSURE_TIME, it)) }
            exif.fNumber?.let { add(Tag.rational(TAG_F_NUMBER, it)) }
            exif.iso?.let { add(Tag.short(TAG_ISO, it)) }
            exif.dateTimeOriginal?.let { add(Tag.ascii(TAG_DATE_TIME_ORIGINAL, it)) }
            makerNote?.let { add(Tag(TAG_MAKER_NOTE, TYPE_UNDEFINED, it.size, it)) }
        }
        // Layout: header (8) | IFD0 | Exif IFD | [IFD1 | thumbnail]
        val ifd0Size = Tag.ifdSize(ifd0 + Tag.long(TAG_EXIF_IFD, 0))
        val exifStart = 8 + ifd0Size
        val exifSize = Tag.ifdSize(exifIfd)
        val ifd1Start = exifStart + exifSize
        val ifd1Tags = thumbnail?.let {
            listOf(Tag.short(TAG_COMPRESSION, 6), Tag.long(TAG_JPEG_OFFSET, 0), Tag.long(TAG_JPEG_LENGTH, it.size.toLong()))
        }
        val ifd1Size = ifd1Tags?.let(Tag::ifdSize) ?: 0
        val thumbStart = ifd1Start + ifd1Size

        val tiff = ByteArrayOutputStream()
        tiff.write(byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8))
        tiff.write(Tag.ifd(ifd0 + Tag.long(TAG_EXIF_IFD, exifStart.toLong()), 8, next = if (thumbnail != null) ifd1Start else 0))
        tiff.write(Tag.ifd(exifIfd, exifStart, next = 0))
        if (thumbnail != null) {
            val tags = listOf(Tag.short(TAG_COMPRESSION, 6), Tag.long(TAG_JPEG_OFFSET, thumbStart.toLong()), Tag.long(TAG_JPEG_LENGTH, thumbnail.size.toLong()))
            tiff.write(Tag.ifd(tags, ifd1Start, next = 0))
            tiff.write(thumbnail)
        }
        return app1(EXIF_HEADER + tiff.toByteArray())
    }

    private fun app1(payload: ByteArray): ByteArray {
        val length = payload.size + 2
        require(length <= 0xFFFF) { "APP1 payload too large ($length bytes)" }
        return byteArrayOf(0xFF.toByte(), APP1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    private fun isExif(bytes: ByteArray, at: Int) = startsWith(bytes, at, EXIF_HEADER)

    private fun startsWith(bytes: ByteArray, at: Int, prefix: ByteArray): Boolean {
        if (at + prefix.size > bytes.size) return false
        for (i in prefix.indices) if (bytes[at + i] != prefix[i]) return false
        return true
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&")

    // ---- TIFF -----------------------------------------------------------------------------

    private const val TAG_COMPRESSION = 0x0103
    private const val TAG_MAKE = 0x010F
    private const val TAG_MODEL = 0x0110
    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_SOFTWARE = 0x0131
    private const val TAG_DATE_TIME = 0x0132
    private const val TAG_JPEG_OFFSET = 0x0201
    private const val TAG_JPEG_LENGTH = 0x0202
    private const val TAG_EXPOSURE_TIME = 0x829A
    private const val TAG_F_NUMBER = 0x829D
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_ISO = 0x8827
    private const val TAG_DATE_TIME_ORIGINAL = 0x9003
    private const val TAG_MAKER_NOTE = 0x927C

    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5
    private const val TYPE_UNDEFINED = 7

    private fun typeSize(type: Int) = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11 -> 4
        5, 10, 12 -> 8
        else -> 1
    }

    /** One IFD entry: where its value lives in the segment. */
    private class Entry(val type: Int, val count: Int, val valuePos: Int)

    private class Ifd(val entries: Map<Int, Entry>, val next: Long)

    /** A reader over the TIFF block inside an EXIF APP1 segment; offsets are relative to [base]. */
    private class Tiff(val b: ByteArray, val base: Int, val big: Boolean) {
        fun u16(i: Int): Int = if (big) {
            ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        } else {
            (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        }

        fun u32(i: Int): Long = if (big) {
            ((u16(i).toLong()) shl 16) or u16(i + 2).toLong()
        } else {
            u16(i).toLong() or (u16(i + 2).toLong() shl 16)
        }

        fun ifd(offset: Int): Ifd? {
            val at = base + offset
            if (offset <= 0 || at + 2 > b.size) return null
            val n = u16(at)
            val map = HashMap<Int, Entry>(n)
            for (k in 0 until n) {
                val e = at + 2 + k * 12
                val type = u16(e + 2)
                val count = u32(e + 4).toInt()
                val bytes = typeSize(type).toLong() * count
                val pos = if (bytes <= 4) e + 8 else base + u32(e + 8).toInt()
                map[u16(e)] = Entry(type, count, pos)
            }
            return Ifd(map, u32(at + 2 + n * 12))
        }

        fun ascii(e: Entry): String? {
            if (e.type != TYPE_ASCII || e.valuePos + e.count > b.size) return null
            return String(b, e.valuePos, e.count, Charsets.ISO_8859_1).trimEnd('\u0000', ' ').ifEmpty { null }
        }

        fun short(e: Entry): Int? = when (e.type) {
            TYPE_SHORT -> u16(e.valuePos)
            TYPE_LONG -> u32(e.valuePos).toInt()
            else -> null
        }

        fun long(e: Entry): Long = if (e.type == TYPE_SHORT) u16(e.valuePos).toLong() else u32(e.valuePos)

        fun rational(e: Entry): Rational? =
            if (e.type == TYPE_RATIONAL) Rational(u32(e.valuePos), u32(e.valuePos + 4)) else null

        companion object {
            fun of(segment: ByteArray): Tiff? {
                if (segment.size < 4 + 6 + 8 || !isExif(segment, 4)) return null
                val base = 10
                val big = when {
                    segment[base] == 'M'.code.toByte() && segment[base + 1] == 'M'.code.toByte() -> true
                    segment[base] == 'I'.code.toByte() && segment[base + 1] == 'I'.code.toByte() -> false
                    else -> return null
                }
                return Tiff(segment, base, big)
            }
        }
    }

    /** An IFD entry to write (big-endian). [value] is the encoded value. */
    private class Tag(val tag: Int, val type: Int, val count: Int, val value: ByteArray) {
        companion object {
            fun ascii(tag: Int, s: String): Tag {
                val bytes = s.toByteArray(Charsets.ISO_8859_1) + 0
                return Tag(tag, TYPE_ASCII, bytes.size, bytes)
            }

            fun short(tag: Int, v: Int) = Tag(tag, TYPE_SHORT, 1, byteArrayOf((v shr 8).toByte(), v.toByte()))

            fun long(tag: Int, v: Long) = Tag(tag, TYPE_LONG, 1, be32(v))

            fun rational(tag: Int, r: Rational) = Tag(tag, TYPE_RATIONAL, 1, be32(r.num) + be32(r.den))

            private fun be32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

            private fun padded(n: Int) = n + (n and 1)

            /** Size of an IFD with these tags, including the out-of-line values. */
            fun ifdSize(tags: List<Tag>): Int =
                2 + tags.size * 12 + 4 + tags.filter { it.value.size > 4 }.sumOf { padded(it.value.size) }

            /** Encodes an IFD that starts at TIFF offset [start]. */
            fun ifd(tags: List<Tag>, start: Int, next: Int): ByteArray {
                val sorted = tags.sortedBy { it.tag }
                val out = ByteArrayOutputStream()
                val data = ByteArrayOutputStream()
                var dataOffset = start + 2 + sorted.size * 12 + 4
                out.write(byteArrayOf((sorted.size shr 8).toByte(), sorted.size.toByte()))
                for (t in sorted) {
                    out.write(byteArrayOf((t.tag shr 8).toByte(), t.tag.toByte(), (t.type shr 8).toByte(), t.type.toByte()))
                    out.write(be32(t.count.toLong()))
                    if (t.value.size <= 4) {
                        out.write(t.value.copyOf(4))
                    } else {
                        out.write(be32(dataOffset.toLong()))
                        data.write(t.value)
                        if (t.value.size and 1 == 1) data.write(0)
                        dataOffset += padded(t.value.size)
                    }
                }
                out.write(be32(next.toLong()))
                out.write(data.toByteArray())
                return out.toByteArray()
            }
        }
    }
}
