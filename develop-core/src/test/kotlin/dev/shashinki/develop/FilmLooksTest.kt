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
        assertEquals(listOf("Golden 200", "Emerald 400", "Cine 800T", "Silver 400"), FilmLook.entries.map { it.title })
        assertEquals(listOf("film:golden_200", "film:emerald_400", "film:cine_800t", "film:silver_400"), FilmLook.entries.map { it.id })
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
    fun `Silver 400 is neutral and panchromatic`() {
        for ((r, g, b) in listOf(Triple(0.9f, 0.1f, 0.1f), Triple(0.2f, 0.6f, 0.9f), Triple(0.5f, 0.5f, 0.5f))) {
            val c = look(FilmLook.SILVER_400, r, g, b)
            assertTrue(abs(c[0] - c[1]) < 1e-4f && abs(c[1] - c[2]) < 1e-4f, c.toList().toString())
        }
        // Panchromatic: pure red renders lighter than pure blue.
        assertTrue(look(FilmLook.SILVER_400, 1f, 0f, 0f)[0] > look(FilmLook.SILVER_400, 0f, 0f, 1f)[0])
    }

    @Test
    fun `looks move reference colours the way their films do`() {
        val skin = floatArrayOf(0.85f, 0.65f, 0.55f)
        val lightGrey = floatArrayOf(0.85f, 0.85f, 0.85f)
        val darkGrey = floatArrayOf(0.15f, 0.15f, 0.15f)

        // Golden 200: gold highlights (red and green above blue), warmer skin.
        val goldHigh = look(FilmLook.GOLDEN_200, lightGrey[0], lightGrey[1], lightGrey[2])
        assertTrue(goldHigh[0] > goldHigh[2] && goldHigh[1] > goldHigh[2], "Golden: gold highlights ${goldHigh.toList()}")
        val goldSkin = look(FilmLook.GOLDEN_200, skin[0], skin[1], skin[2])
        assertTrue(goldSkin[0] - goldSkin[2] > skin[0] - skin[2], "Golden warms skin")

        // Emerald 400: green-cyan shadows, more contrast than the input around mid-grey.
        val emeraldShadow = look(FilmLook.EMERALD_400, darkGrey[0], darkGrey[1], darkGrey[2])
        assertTrue(emeraldShadow[1] > emeraldShadow[0] && emeraldShadow[2] > emeraldShadow[0], "Emerald: green shadows ${emeraldShadow.toList()}")
        val lo = luma(look(FilmLook.EMERALD_400, 0.4f, 0.4f, 0.4f))
        val hi = luma(look(FilmLook.EMERALD_400, 0.6f, 0.6f, 0.6f))
        assertTrue(hi - lo > 0.25f, "Emerald: punchy contrast (${hi - lo})")

        // Cine 800T: cyan-blue shadows, warm highlights, deep blacks.
        val cineShadow = look(FilmLook.CINE_800T, darkGrey[0], darkGrey[1], darkGrey[2])
        assertTrue(cineShadow[2] > cineShadow[0], "Cine: blue shadows ${cineShadow.toList()}")
        val cineHigh = look(FilmLook.CINE_800T, lightGrey[0], lightGrey[1], lightGrey[2])
        assertTrue(cineHigh[0] > cineHigh[2], "Cine: warm highlights ${cineHigh.toList()}")
        assertTrue(luma(look(FilmLook.CINE_800T, 0.1f, 0.1f, 0.1f)) < 0.1f, "Cine: deep shadows")
        val nearWhite = look(FilmLook.CINE_800T, 0.95f, 0.95f, 0.95f)
        assertTrue(nearWhite[0] - nearWhite[2] > cineHigh[0] - cineHigh[2] - 0.02f, "Cine: red push near white")
    }
}
