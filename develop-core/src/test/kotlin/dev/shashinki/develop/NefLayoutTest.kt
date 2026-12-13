package dev.shashinki.develop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NefLayoutTest {
    private fun parsed(bytes: ByteArray) = assertIs<NefParse.Parsed>(NefLayout.parse(SparseBytes.of(bytes))).layout

    @Test
    fun `a D70-shaped NEF is parsed in both byte orders`() {
        for (big in listOf(true, false)) {
            val nef = TestNef.build(big)
            val layout = parsed(nef)
            assertEquals(big, layout.bigEndian)
            assertEquals("NIKON D70", layout.model)

            val thumb = assertNotNull(layout.thumbnail)
            assertEquals(160 to 120, thumb.width to thumb.height)
            assertEquals(1, thumb.compression)

            val preview = assertNotNull(layout.preview)
            assertEquals(3_008 to 2_000, preview.width to preview.height)
            assertEquals(TestNef.PREVIEW_SIZE.toLong(), preview.dataLength)
            assertContentEquals(fakeJpeg(3_008, 2_000, TestNef.PREVIEW_SIZE), nef.copyOfRange(preview.dataOffset.toInt(), (preview.dataOffset + preview.dataLength).toInt()))

            val raw = assertNotNull(layout.raw)
            assertEquals(3_008 to 2_000, raw.width to raw.height)
            assertEquals(NefLayout.COMPRESSION_NIKON, raw.compression)
            assertEquals(listOf(12), raw.bitsPerSample)
            assertEquals(2 to 2, raw.cfaRepeat)
            assertEquals(listOf(2, 1, 1, 0), raw.cfaPattern)
            assertEquals(TestNef.RAW_SIZE.toLong(), raw.dataLength)
            assertEquals(nef.size.toLong(), raw.dataOffset + raw.dataLength)

            val mn = assertNotNull(layout.makerNote)
            assertEquals("0210", mn.version)
            assertEquals(1, mn.nefCompression)
            assertEquals(TestNef.wb, mn.wbLevels)
            val lin = assertNotNull(mn.linearizationOffset)
            assertContentEquals(TestNef.linearization, nef.copyOfRange(lin.toInt(), lin.toInt() + mn.linearizationLength!!))
        }
    }

    @Test
    fun `parsing from the head asks only for the ranges it needs`() {
        val nef = TestNef.build()
        val source = SparseBytes(nef.size.toLong())
        source.add(0, nef.copyOf(1_024))
        var rounds = 0
        var result = NefLayout.parse(source)
        while (result is NefParse.NeedMore) {
            assertTrue(++rounds < 20, "too many rounds")
            val end = minOf(nef.size.toLong(), result.offset + maxOf(result.length, 1_024))
            source.add(result.offset, nef.copyOfRange(result.offset.toInt(), end.toInt()))
            result = NefLayout.parse(source)
        }
        val layout = assertIs<NefParse.Parsed>(result).layout
        assertEquals(parsed(nef), layout)
        // The raw strip and almost all of the preview were never read.
        assertTrue(source.loaded < 20_000, "loaded ${source.loaded} of ${nef.size}")
    }

    @Test
    fun `NeedMore names the missing range`() {
        val nef = TestNef.build()
        val more = assertIs<NefParse.NeedMore>(NefLayout.parse(nef.copyOf(8), nef.size.toLong()))
        assertTrue(more.offset >= 8, "$more")
        assertTrue(more.length > 0)
    }

    @Test
    fun `non-NEFs and damaged files are reported`() {
        assertIs<NefParse.Invalid>(NefLayout.parse(SparseBytes.of(ByteArray(64) { 0x41 })))
        // A TIFF whose IFD0 offset points past the end.
        val bad = TiffWriter(big = true).finish(ifd0 = 9_999).copyOf(16)
        assertIs<NefParse.Invalid>(NefLayout.parse(SparseBytes.of(bad)))
        // A plain TIFF with no images, no MakerNote.
        val w = TiffWriter(big = false)
        val plain = w.finish(w.ifd(listOf(w.ascii(0x010F, "X"))))
        val layout = parsed(plain)
        assertTrue(layout.images.isEmpty())
        assertNull(layout.makerNote)
    }

    @Test
    fun `describe lists the parts`() {
        val text = parsed(TestNef.build()).describe()
        assertTrue("PREVIEW: 3008x2000, 300000 B" in text, text)
        assertTrue("RAW: 3008x2000, 2000000 B" in text && "compression 34713, 12 bit, CFA 2x2 BGGR" in text, text)
        assertTrue("MakerNote v0210" in text && "NEFCompression 1" in text && "WB 1.789/1.421" in text, text)
    }

    @Test
    fun `sparse bytes`() {
        val s = SparseBytes(100)
        s.add(10, ByteArray(10) { it.toByte() })
        s.add(15, ByteArray(10) { (it + 5).toByte() })
        assertTrue(s.has(10, 15))
        assertEquals(9, s.u8(19))
        assertEquals(14, s.u8(24))
        val missing = assertFailsWith<TiffException.Missing> { s.bytes(20, 10) }
        assertEquals(20L to 10, missing.offset to missing.length)
        assertFailsWith<TiffException.Malformed> { s.bytes(95, 10) }
        assertFailsWith<IllegalArgumentException> { s.add(95, ByteArray(10)) }
    }
}
