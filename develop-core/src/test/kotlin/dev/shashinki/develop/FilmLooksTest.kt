package dev.shashinki.develop

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FilmLooksTest {
    private fun look(look: FilmLook, r: Float, g: Float, b: Float): FloatArray {
        val out = FloatArray(3)
        LutApplier(look.lut).lookup((r * 255).toInt(), (g * 255).toInt(), (b * 255).toInt(), out)
        return out
    }

    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
    private fun sat(c: FloatArray) = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))

    @Test
    fun `tables are 33 cubed, finite and in range, with stable ids`() {
        for (look in FilmLook.entries) {
            val lut = look.lut
            assertEquals(33, lut.size)
            assertEquals(look.title, lut.title)
            assertTrue(lut.data.all { it.isFinite() && it in 0f..1f }, look.title)
            assertEquals(look, FilmLook.byId(look.id))
        }
        assertEquals(listOf("film:portrait_400", "film:slide_50", "film:cine_500t", "film:mono_400"), FilmLook.entries.map { it.id })
    }

    @Test
    fun `luminance rises along the grey axis`() {
        for (look in FilmLook.entries) {
            var last = -1f
            for (v in 0..255 step 5) {
                val y = luma(look(look, v / 255f, v / 255f, v / 255f))
                assertTrue(y >= last - 1e-4f, "${look.title} at $v: $y < $last")
                last = y
            }
            assertTrue(luma(look(look, 0f, 0f, 0f)) < 0.1f, look.title)
            assertTrue(luma(look(look, 1f, 1f, 1f)) > 0.9f, look.title)
        }
    }

    @Test
    fun `mono is neutral`() {
        for ((r, g, b) in listOf(Triple(0.9f, 0.1f, 0.1f), Triple(0.2f, 0.6f, 0.9f), Triple(0.5f, 0.5f, 0.5f))) {
            val c = look(FilmLook.MONO_400, r, g, b)
            assertTrue(abs(c[0] - c[1]) < 1e-4f && abs(c[1] - c[2]) < 1e-4f, c.toList().toString())
        }
        // Red bias: pure red is lighter than pure blue.
        assertTrue(look(FilmLook.MONO_400, 1f, 0f, 0f)[0] > look(FilmLook.MONO_400, 0f, 0f, 1f)[0])
    }

    @Test
    fun `looks move reference colours in the intended direction`() {
        val skin = floatArrayOf(0.85f, 0.65f, 0.55f)
        val sky = floatArrayOf(0.35f, 0.55f, 0.85f)
        val foliage = floatArrayOf(0.25f, 0.55f, 0.2f)

        val portraitSkin = look(FilmLook.PORTRAIT_400, skin[0], skin[1], skin[2])
        assertTrue(portraitSkin[0] - portraitSkin[2] > skin[0] - skin[2], "Portrait warms skin")
        val portraitFoliage = look(FilmLook.PORTRAIT_400, foliage[0], foliage[1], foliage[2])
        assertTrue(sat(portraitFoliage) < sat(foliage), "Portrait mutes greens")
        val portraitBlack = look(FilmLook.PORTRAIT_400, 0f, 0f, 0f)
        assertTrue(luma(portraitBlack) > 0.02f, "Portrait lifts the shadows")

        val slideSky = look(FilmLook.SLIDE_50, sky[0], sky[1], sky[2])
        assertTrue(sat(slideSky) > sat(sky), "Slide saturates the sky")
        assertTrue(luma(look(FilmLook.SLIDE_50, 0.15f, 0.15f, 0.15f)) < 0.15f, "Slide deepens the shadows")

        val cineShadow = look(FilmLook.CINE_500T, 0.15f, 0.15f, 0.15f)
        assertTrue(cineShadow[2] > cineShadow[0], "Cine: teal shadows")
        val cineHighlight = look(FilmLook.CINE_500T, 0.85f, 0.85f, 0.85f)
        assertTrue(cineHighlight[0] > cineHighlight[2], "Cine: warm highlights")
    }
}
