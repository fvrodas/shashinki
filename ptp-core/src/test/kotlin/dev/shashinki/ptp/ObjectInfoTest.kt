package dev.shashinki.ptp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ObjectInfoTest {
    /** Hand-built ObjectInfo as a D70 would send it (ISO 15740 §5.5.2), with an empty keywords string. */
    private fun vector(): ByteArray = DataWriter().apply {
        u32(0x00010001) // StorageID
        u16(0x3801) // ObjectFormat: EXIF/JPEG
        u16(0) // ProtectionStatus
        u32(2_874_112) // ObjectCompressedSize
        u16(0x3808) // ThumbFormat: JFIF
        u32(5_120) // ThumbCompressedSize
        u32(160) // ThumbPixWidth
        u32(120) // ThumbPixHeight
        u32(3008) // ImagePixWidth
        u32(2000) // ImagePixHeight
        u32(24) // ImageBitDepth
        u32(0x100) // ParentObject
        u16(0) // AssociationType
        u32(0) // AssociationDesc
        u32(42) // SequenceNumber
        string("DSC_0042.JPG")
        string("20261212T183005.7")
        string("")
        string("")
    }.toByteArray()

    @Test
    fun `ObjectInfo parses the ISO 15740 dataset`() {
        val info = ObjectInfo.parse(vector())
        assertEquals(0x00010001L, info.storageId)
        assertEquals(Ptp.OFC_EXIF_JPEG, info.format)
        assertEquals(2_874_112L, info.compressedSize)
        assertEquals(Ptp.OFC_JFIF, info.thumbFormat)
        assertEquals(5_120L, info.thumbSize)
        assertEquals(160L to 120L, info.thumbWidth to info.thumbHeight)
        assertEquals(3008L to 2000L, info.imageWidth to info.imageHeight)
        assertEquals(0x100L, info.parent)
        assertEquals(42L, info.sequence)
        assertEquals("DSC_0042.JPG", info.filename)
        assertEquals(PtpDateTime(2026, 12, 12, 18, 30, 5, 7), info.captured)
        assertEquals("", info.modificationDate)
        assertEquals("", info.keywords)
    }

    @Test
    fun `ObjectInfo round-trips`() {
        val info = ObjectInfo.parse(vector())
        assertEquals(info, ObjectInfo.parse(info.encode()))
    }

    @Test
    fun `ObjectInfo tolerates a dataset that ends before the keywords`() {
        val bytes = vector()
        // Drop the final empty keywords string (one zero byte).
        val info = ObjectInfo.parse(bytes.copyOf(bytes.size - 1))
        assertEquals("DSC_0042.JPG", info.filename)
        assertEquals("", info.keywords)
    }

    @Test
    fun `associations are folders`() {
        assertTrue(ObjectInfo(format = Ptp.OFC_ASSOCIATION).isAssociation)
    }

    @Test
    fun `PTP DateTime parsing`() {
        assertEquals(PtpDateTime(2026, 1, 2, 3, 4, 5), PtpDateTime.parse("20260102T030405"))
        assertEquals(PtpDateTime(2026, 1, 2, 3, 4, 5, 9), PtpDateTime.parse("20260102T030405.9"))
        // Zone suffixes are ignored.
        assertEquals(PtpDateTime(2026, 1, 2, 3, 4, 5), PtpDateTime.parse("20260102T030405Z"))
        assertEquals(PtpDateTime(2026, 1, 2, 3, 4, 5), PtpDateTime.parse("20260102T030405+0100"))
        assertNull(PtpDateTime.parse(""))
        assertNull(PtpDateTime.parse("2026-01-02 03:04:05"))
        assertEquals("20260102T030405", PtpDateTime(2026, 1, 2, 3, 4, 5).toString())
        assertTrue(PtpDateTime.parse("20260102T030405")!! < PtpDateTime.parse("20260102T030405.1")!!)
        assertTrue(PtpDateTime.parse("20251231T235959")!! < PtpDateTime.parse("20260101T000000")!!)
    }
}
