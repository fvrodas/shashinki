package dev.shashinki.app.data.develop

import dev.shashinki.develop.Lut
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame

class LutRenderingTest {
    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun `rendering a red-blue swap swaps every pixel, in parallel bands`() = runBlocking<Unit> {
        val w = 640
        val h = 480 // large enough to use several bands
        val src = PixelImage(w, h, IntArray(w * h) { argb(it % 256, (it / 7) % 256, (it / 13) % 256) })
        val swap = Lut.Lut3D.generate(17) { r, g, b, out -> out[0] = b; out[1] = g; out[2] = r }
        val out = LutRendering.render(src, swap)
        for (i in src.pixels.indices step 97) {
            val p = src.pixels[i]
            assertEquals(argb(p and 0xFF, (p shr 8) and 0xFF, (p shr 16) and 0xFF), out.pixels[i], "pixel $i")
        }
        // The source is untouched.
        assertEquals(argb(1, 0, 0), src.pixels[1])
    }

    @Test
    fun `scaling averages boxes and keeps the aspect ratio`() {
        val img = PixelImage(4, 2, intArrayOf(argb(0, 0, 0), argb(255, 255, 255), argb(10, 10, 10), argb(10, 10, 10), argb(0, 0, 0), argb(255, 255, 255), argb(10, 10, 10), argb(30, 30, 30)))
        val small = img.scaledTo(2)
        assertEquals(2 to 1, small.width to small.height)
        assertContentEquals(intArrayOf(argb(127, 127, 127), argb(15, 15, 15)), small.pixels)
        assertSame(img, img.scaledTo(4))
    }

    /**
     * D42: the editor draws the full-strength render over the original at alpha = s; the export
     * applies the LUT at strength s. Both are the same linear blend in 8-bit sRGB, so they agree
     * within one level per channel.
     */
    @Test
    fun `the alpha composite preview matches the export blend`() = runBlocking<Unit> {
        val src = PixelImage(64, 64, IntArray(64 * 64) { i -> argb((i * 37) % 256, (i * 11) % 256, (i * 53) % 256) })
        val lut = dev.shashinki.develop.FilmLook.CINE_800T.lut
        val full = LutRendering.render(src, lut, 1f)
        for (s in listOf(0f, 0.15f, 0.5f, 0.7f, 1f)) {
            val exported = LutRendering.render(src, lut, s)
            for (i in src.pixels.indices) {
                for (shift in intArrayOf(16, 8, 0)) {
                    val o = (src.pixels[i] shr shift) and 0xFF
                    val g = (full.pixels[i] shr shift) and 0xFF
                    val composite = Math.round(g * s + o * (1 - s))
                    val e = (exported.pixels[i] shr shift) and 0xFF
                    kotlin.test.assertTrue(kotlin.math.abs(composite - e) <= 1, "strength $s pixel $i: composite $composite, export $e")
                }
            }
        }
    }
}
