package dev.shashinki.develop

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A minimal JPEG: SOI, an encoder's JFIF APP0, a DQT stand-in, SOS, "scan data", EOI. */
private fun fakeJpeg(vararg app: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    app.forEach { out.write(it) }
    out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16) + "JFIF".encodeToByteArray() + ByteArray(10))
    out.write(byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0, 4, 1, 2))
    out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2) + byteArrayOf(9, 8, 7, 0xFF.toByte(), 0, 6))
    out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
    return out.toByteArray()
}

private val d70 = ExifData(
    make = "NIKON CORPORATION",
    model = "NIKON D70",
    orientation = 6,
    software = "Ver.2.00",
    dateTime = "2026:12:12 18:30:05",
    dateTimeOriginal = "2026:12:12 18:30:05",
    exposureTime = Rational(1, 250),
    fNumber = Rational(56, 10),
    iso = 400,
)

class JpegMetadataTest {
    @Test
    fun `an EXIF segment round-trips through the writer and reader`() {
        val seg = JpegMetadata.exifSegment(d70, makerNote = ByteArray(300) { it.toByte() }, thumbnail = ByteArray(500) { 7 })
        val read = assertNotNull(JpegMetadata.readExifSegment(seg))
        assertEquals(d70.copy(hasMakerNote = true, hasThumbnail = true), read)
        val jpeg = fakeJpeg(seg)
        assertEquals(read, JpegMetadata.readExif(jpeg))
        assertContentEquals(seg, JpegMetadata.exifSegment(jpeg))
    }

    @Test
    fun `unlinking the thumbnail changes only IFD0's next offset`() {
        val seg = JpegMetadata.exifSegment(d70, makerNote = ByteArray(300) { it.toByte() }, thumbnail = ByteArray(500) { 7 })
        val unlinked = JpegMetadata.withoutThumbnail(seg)
        assertEquals(seg.size, unlinked.size)
        val diff = seg.indices.filter { seg[it] != unlinked[it] }
        assertTrue(diff.size in 1..4, "changed bytes: $diff")
        assertTrue(diff.last() - diff.first() < 4)
        val read = assertNotNull(JpegMetadata.readExifSegment(unlinked))
        assertFalse(read.hasThumbnail)
        assertEquals(d70.copy(hasMakerNote = true), read)
    }

    @Test
    fun `a little-endian EXIF is read too`() {
        // II*\0, IFD0 at 8 with one entry: Orientation (SHORT) = 3; next IFD 0.
        val tiff = byteArrayOf(
            'I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0,
            1, 0,
            0x12, 0x01, 3, 0, 1, 0, 0, 0, 3, 0, 0, 0,
            0, 0, 0, 0,
        )
        val payload = "Exif".encodeToByteArray() + byteArrayOf(0, 0) + tiff
        val len = payload.size + 2
        val seg = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + payload
        val read = assertNotNull(JpegMetadata.readExif(fakeJpeg(seg)))
        assertEquals(3, read.orientation)
        assertNull(read.make)
        // No IFD1: unlinking changes nothing.
        assertContentEquals(seg, JpegMetadata.withoutThumbnail(seg))
    }

    @Test
    fun `splice puts EXIF and XMP first and drops the encoder's APP0`() {
        val exif = JpegMetadata.withoutThumbnail(JpegMetadata.exifSegment(d70, thumbnail = ByteArray(64)))
        val xmp = JpegMetadata.xmpSegment("Golden 200 <70%> & more", "Shashinki")
        val encoded = fakeJpeg()
        val out = JpegMetadata.splice(encoded, exif, xmp)
        // SOI, then the EXIF segment byte for byte.
        assertContentEquals(exif, out.copyOfRange(2, 2 + exif.size))
        assertContentEquals(xmp, out.copyOfRange(2 + exif.size, 2 + exif.size + xmp.size))
        assertFalse(String(out, Charsets.ISO_8859_1).contains("JFIF"))
        // The scan data and EOI are untouched.
        assertContentEquals(encoded.copyOfRange(encoded.size - 12, encoded.size), out.copyOfRange(out.size - 12, out.size))
        assertEquals(d70, JpegMetadata.readExif(out))
        assertEquals("Golden 200 <70%> & more", JpegMetadata.readXmpDescription(out))
    }

    @Test
    fun `a JPEG without EXIF gets only XMP, and non-JPEGs are rejected`() {
        val plain = fakeJpeg()
        assertNull(JpegMetadata.readExif(plain))
        val out = JpegMetadata.splice(plain, JpegMetadata.xmpSegment("Silver 400 100%", "Shashinki"))
        assertNull(JpegMetadata.readExif(out))
        assertEquals("Silver 400 100%", JpegMetadata.readXmpDescription(out))
        assertFailsWith<IllegalArgumentException> { JpegMetadata.splice(byteArrayOf(1, 2, 3)) }
        assertNull(JpegMetadata.readExif(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `truncated EXIF is read as null rather than crashing`() {
        val seg = JpegMetadata.exifSegment(d70)
        val cut = seg.copyOf(30)
        // Fix the declared length so the segment parses as a segment.
        cut[2] = 0
        cut[3] = 28
        assertNull(JpegMetadata.readExifSegment(cut))
    }

    /** The first [n] bytes of [bytes], as the grid reads a file's head from the camera. */
    private fun head(bytes: ByteArray, n: Int) = SparseBytes(bytes.size.toLong()).also { it.add(0, bytes.copyOf(minOf(n, bytes.size))) }

    @Test
    fun `orientation is read from a JPEG's head, after other APP segments`() {
        val xmp = JpegMetadata.xmpSegment("note", "Shashinki")
        val jpeg = fakeJpeg(xmp, JpegMetadata.exifSegment(d70, makerNote = ByteArray(3_000)))
        assertEquals(6, JpegMetadata.orientation(head(jpeg, 1_024)))
        assertEquals(1, JpegMetadata.orientation(head(fakeJpeg(JpegMetadata.exifSegment(d70.copy(orientation = 1))), 1_024)))
    }

    @Test
    fun `orientation is unknown without EXIF or when the head is too short`() {
        val jpeg = fakeJpeg(JpegMetadata.exifSegment(d70))
        assertNull(JpegMetadata.orientation(head(jpeg, 20)))
        assertNull(JpegMetadata.orientation(SparseBytes.of(fakeJpeg())))
        assertNull(JpegMetadata.orientation(SparseBytes.of(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))))
    }

    @Test
    fun `orientation is read from a NEF's head, in both byte orders`() {
        for (big in listOf(true, false)) assertEquals(8, JpegMetadata.orientation(head(TestNef.build(big), 4_096)), "big=$big")
    }
}
