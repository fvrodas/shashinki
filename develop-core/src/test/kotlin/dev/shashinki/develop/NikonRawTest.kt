package dev.shashinki.develop

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NikonRawTest {
    private fun table(vararg shorts: Int, ver0: Int = 0x44, ver1: Int = 0x10): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(ver0)
        out.write(ver1)
        shorts.forEach { out.write(it shr 8); out.write(it and 0xFF) }
        return out.toByteArray()
    }

    @Test
    fun `random 12-bit mosaics survive encode and decode exactly`() {
        val rnd = Random(7)
        for ((w, h) in listOf(2 to 2, 16 to 9, 64 to 33)) {
            val samples = ShortArray(w * h) { rnd.nextInt(4096).toShort() }
            val bytes = NikonEncoder.encode(samples, w, h)
            val curve = NikonDecoder.parseCurve(NikonEncoder.identityTable(), bigEndian = true)
            val raw = NikonDecoder.decode(bytes, 0, w, h, curve)
            assertContentEquals(samples, raw.data, "${w}x$h")
            assertEquals(0, raw.errors)
        }
    }

    @Test
    fun `a smooth Bayer gradient decodes from an offset inside a file`() {
        val w = 3_040 / 8
        val h = 2_014 / 8
        val samples = ShortArray(w * h) { i -> (((i % w) * 4 + (i / w) * 3 + if ((i % w) % 2 == 0) 300 else 0) % 4096).toShort() }
        val strip = NikonEncoder.encode(samples, w, h)
        val file = ByteArray(1_000) + strip + ByteArray(50)
        val raw = NikonDecoder.decode(file, 1_000, w, h, NikonDecoder.parseCurve(NikonEncoder.identityTable(), true))
        assertContentEquals(samples, raw.data)
    }

    @Test
    fun `a direct curve maps coded values and sets the white level`() {
        // csize 700, like the D70's 1 412-byte table: 12 + 700 × 2.
        val curve = IntArray(700) { (it * it / 120).coerceAtMost(4095) }
        val parsed = NikonDecoder.parseCurve(table(10, 20, 30, 40, 700, *curve), bigEndian = true)
        assertContentEquals(intArrayOf(10, 20, 30, 40), parsed.predictors)
        assertEquals(700, parsed.curve.size)
        assertEquals(curve[699], parsed.white)
        assertEquals(NikonDecoder.TREE_LOSSY, parsed.tree)
        assertEquals(0, parsed.split)
    }

    @Test
    fun `an interpolated curve fills between its points and reads the split row`() {
        // ver 0x44 0x20: csize points spaced max/(csize-1) apart; split at byte 562.
        val points = intArrayOf(0, 1_000, 2_000, 3_000, 4_000)
        val bytes = table(1, 2, 3, 4, points.size, *points, ver1 = 0x20).copyOf(600)
        bytes[562] = 0x01
        bytes[563] = 0x2C // 300
        val parsed = NikonDecoder.parseCurve(bytes, bigEndian = true)
        assertEquals(1_000, parsed.curve[1_024])
        assertEquals(500, parsed.curve[512])
        assertEquals(300, parsed.split)
    }

    @Test
    fun `little-endian tables and the lossless tree`() {
        val le = byteArrayOf(0x46, 0x30, 1, 0, 2, 0, 3, 0, 4, 0, 0, 0)
        val parsed = NikonDecoder.parseCurve(le, bigEndian = false)
        assertContentEquals(intArrayOf(1, 2, 3, 4), parsed.predictors)
        assertEquals(NikonDecoder.TREE_LOSSLESS, parsed.tree)
    }

    @Test
    fun `truncated data and unsupported layouts are errors`() {
        val samples = ShortArray(64 * 64) { (it * 37 % 4096).toShort() }
        val bytes = NikonEncoder.encode(samples, 64, 64)
        val curve = NikonDecoder.parseCurve(NikonEncoder.identityTable(), true)
        assertFailsWith<RawException> { NikonDecoder.decode(bytes.copyOf(bytes.size / 3), 0, 64, 64, curve) }
        assertFailsWith<RawException> { NikonDecoder.parseCurve(ByteArray(5), true) }
        assertFailsWith<RawException> { NikonDecoder.parseCurve(NikonEncoder.identityTable(), true, bitsPerSample = 14) }
    }

    @Test
    fun `values past the curve are counted as errors, not crashes`() {
        val samples = ShortArray(8 * 4) { 4_000 }
        val bytes = NikonEncoder.encode(samples, 8, 4)
        // A 700-entry curve can't hold coded values near 4000.
        val small = table(2048, 2048, 2048, 2048, 700, *IntArray(700) { it })
        val raw = NikonDecoder.decode(bytes, 0, 8, 4, NikonDecoder.parseCurve(small, true))
        assertEquals(32, raw.errors)
        assertTrue(raw.data.all { it.toInt() == 699 })
    }
}
