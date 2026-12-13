package dev.shashinki.develop

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
private fun ch(p: Int, shift: Int) = (p shr shift) and 0xFF

/** 8×8-pixel patches of a few colours, 64 × 48. */
private val PATCHES = intArrayOf(
    argb(115, 82, 68), argb(194, 150, 130), argb(98, 122, 157), argb(87, 108, 67),
    argb(214, 126, 44), argb(80, 91, 166), argb(193, 90, 99), argb(160, 160, 160),
)

private fun patchImage(w: Int = 64, h: Int = 48) = IntArray(w * h) { i -> PATCHES[((i / w) / 8 * (w / 8) + (i % w) / 8) % PATCHES.size] }

private fun near(want: Int, got: Int, tolerance: Int): Boolean =
    intArrayOf(16, 8, 0).all { abs(ch(want, it) - ch(got, it)) <= tolerance }

class RawDeveloperTest {
    private val nef = TestNef.withRaw(patchImage(), 64, 48)

    @Test
    fun `a raw NEF decodes and develops back to its colours`() {
        val decoded = NefRaw.decode(nef)
        assertEquals("NIKON D70", decoded.meta.model)
        assertTrue(decoded.meta.wbFromFile)
        assertEquals(1.8f, decoded.meta.wb[0], 0.01f)
        assertEquals(1.4f, decoded.meta.wb[2], 0.01f)
        assertContentEquals(intArrayOf(2, 2, 64, 48), decoded.meta.crop)

        val dev = RawDeveloper(decoded.raw, decoded.meta)
        val full = IntArray(dev.fullWidth * dev.fullHeight).also { dev.renderFull(it) }
        val half = IntArray(dev.halfWidth * dev.halfHeight).also { dev.renderHalf(it) }
        val src = patchImage()
        // Patch centres (away from edges, where bilinear demosaicing blends neighbours).
        for (py in 0 until 6) for (px in 0 until 8) {
            val x = px * 8 + 4
            val y = py * 8 + 4
            val want = src[y * 64 + x]
            assertTrue(near(want, full[y * 64 + x], 3), "full ($x,$y): want %06X got %06X".format(want and 0xFFFFFF, full[y * 64 + x] and 0xFFFFFF))
            assertTrue(near(want, half[(y / 2) * 32 + x / 2], 3), "half ($x,$y)")
        }
    }

    @Test
    fun `exposure, warmth and highlights move the picture the right way`() {
        val d = NefRaw.decode(nef)
        fun render(s: RawSettings) = RawDeveloper(d.raw, d.meta, s).let { dev -> IntArray(dev.halfWidth * dev.halfHeight).also(dev::renderHalf) }
        val base = render(RawSettings())
        val brighter = render(RawSettings(exposure = 1f))
        assertTrue(base.indices.all { i -> intArrayOf(16, 8, 0).all { ch(brighter[i], it) >= ch(base[i], it) } })
        val grey = base.indices.first { near(base[it], argb(160, 160, 160), 3) }
        val warm = render(RawSettings(warmth = 1f))[grey]
        val cool = render(RawSettings(warmth = -1f))[grey]
        assertTrue(ch(warm, 16) > ch(warm, 0), "warm grey %06X".format(warm and 0xFFFFFF))
        assertTrue(ch(cool, 0) > ch(cool, 16), "cool grey %06X".format(cool and 0xFFFFFF))
        // At +2 EV the light patches clip hard; the shoulder brings them back below white.
        val clipped = render(RawSettings(exposure = 2f))
        val soft = render(RawSettings(exposure = 2f, highlights = 1f))
        assertTrue(clipped.count { it == argb(255, 255, 255) } > soft.count { it == argb(255, 255, 255) })
    }

    @Test
    fun `the colour matrix keeps white white and the daylight balance is green-normalised`() {
        val (m, daylight) = CameraColour.forModel("NIKON D70")
        for (r in 0 until 3) assertEquals(1f, m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2], 1e-4f)
        assertEquals(1f, daylight[1])
        assertTrue(daylight[0] > 1f && daylight[2] > 1f, daylight.toList().toString())
        assertTrue(CameraColour.knows("NIKON D70"))
        assertFalse(CameraColour.knows("NIKON D2X"))
    }

    @Test
    fun `ColorBalance versions`() {
        val b0103 = assertNotNull(ColorBalance.parse(TestNef.colorBalance0103(460, 256, 360), bigEndian = true))
        assertEquals(460f / 256, b0103[0], 1e-4f)
        assertEquals(360f / 256, b0103[2], 1e-4f)
        val b0102 = "0102".encodeToByteArray() + ByteArray(6) + byteArrayOf(1, 0, 0, 0x80.toByte(), 0, 0x80.toByte(), 0, 0xC0.toByte())
        assertEquals(listOf(2f, 1f, 1.5f), assertNotNull(ColorBalance.parse(b0102, true)).toList())
        assertNull(ColorBalance.parse("0204".encodeToByteArray() + ByteArray(40), true)) // encrypted
        assertNull(ColorBalance.parse(ByteArray(2), true))
    }

    @Test
    fun `the D70 crop and unreadable files`() {
        assertContentEquals(intArrayOf(16, 6, 3008, 2000), RawDeveloper.centredCrop(3040, 2014, 3008, 2000))
        assertFailsWith<RawException> { NefRaw.decode(TestNef.build()) } // filler raw strip
        assertFailsWith<RawException> { NefRaw.decode(ByteArray(100)) }
    }
}
