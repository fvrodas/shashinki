package dev.shashinki.develop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NefExifTest {
    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int =
        (0..haystack.size - needle.size).firstOrNull { i -> needle.indices.all { haystack[i + it] == needle[it] } } ?: -1

    @Test
    fun `the NEF's camera tags are carried into a JPEG's EXIF, in both byte orders`() {
        for (big in listOf(true, false)) {
            val segment = assertNotNull(NefExif.app1(SparseBytes.of(TestNef.build(big))))
            val exif = assertNotNull(JpegMetadata.readExifSegment(segment))
            assertEquals("NIKON CORPORATION", exif.make)
            assertEquals("NIKON D70", exif.model)
            assertEquals(8, exif.orientation)
            assertEquals("2026:12:07 23:05:38", exif.dateTime)
            assertEquals("2026:12:07 23:05:38", exif.dateTimeOriginal)
            assertEquals(Rational(1, 250), exif.exposureTime)
            assertEquals(Rational(56, 10), exif.fNumber)
            assertEquals(400, exif.iso)
            assertTrue(exif.hasMakerNote)
            assertFalse(exif.hasThumbnail)
            // The MakerNote is copied byte for byte (its offsets are relative to itself).
            assertTrue(indexOf(segment, TestNef.makerNote()) > 0, "big=$big")
        }
    }

    @Test
    fun `the NEF's own image tags are left out`() {
        val segment = assertNotNull(NefExif.app1(SparseBytes.of(TestNef.build())))
        val t = assertNotNull(Tiff.of(SparseBytes.of(segment), base = 10))
        val ifd0 = t.ifd(t.firstIfd)
        for (tag in listOf(0x0100, 0x0101, 0x0103, 0x0111, 0x0117, 0x014A, 0x00FE)) assertNull(ifd0[tag], "tag 0x%04X".format(tag))
        assertNotNull(ifd0[0x8769])
    }

    @Test
    fun `missing values are reported as ranges to load, and non-TIFFs give null`() {
        val nef = TestNef.build()
        val source = SparseBytes(nef.size.toLong()).also { it.add(0, nef.copyOf(64)) }
        assertFailsWith<TiffException.Missing> { NefExif.app1(source) }
        var rounds = 0
        var segment: ByteArray? = null
        while (segment == null) {
            assertTrue(++rounds < 30)
            try {
                segment = NefExif.app1(source)
            } catch (e: TiffException.Missing) {
                val end = minOf(nef.size.toLong(), e.offset + maxOf(e.length, 1_024))
                source.add(e.offset, nef.copyOfRange(e.offset.toInt(), end.toInt()))
            }
        }
        assertTrue(source.loaded < 30_000, "loaded ${source.loaded}")
        assertNull(NefExif.app1(SparseBytes.of(ByteArray(32))))
    }

    @Test
    fun `an oversized MakerNote is dropped rather than overflowing the segment`() {
        val w = TiffWriter(big = true)
        val exif = w.ifd(listOf(w.undefined(0x927C, ByteArray(70_000)), w.short(0x8827, 200)))
        val tiff = w.finish(w.ifd(listOf(w.ascii(0x0110, "NIKON D70"), w.long(0x8769, exif))))
        val segment = assertNotNull(NefExif.app1(SparseBytes.of(tiff)))
        assertTrue(segment.size <= 0xFFFF)
        val read = assertNotNull(JpegMetadata.readExifSegment(segment))
        assertFalse(read.hasMakerNote)
        assertEquals(200, read.iso)
    }
}
