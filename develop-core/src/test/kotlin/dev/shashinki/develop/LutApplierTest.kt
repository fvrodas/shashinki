package dev.shashinki.develop

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.measureTime

private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

/** Every 8-bit level on each channel, plus random colours with varied alpha. */
private fun samplePixels(): IntArray {
    val rnd = Random(42)
    val levels = IntArray(256) { argb(0xFF, it, it, it) }
    val ramps = IntArray(256 * 3) { i ->
        val v = i % 256
        when (i / 256) {
            0 -> argb(0xFF, v, 0, 255 - v)
            1 -> argb(0x80, 0, v, 0)
            else -> argb(0x00, 255, 255 - v, v)
        }
    }
    val random = IntArray(5_000) { rnd.nextInt() }
    return levels + ramps + random
}

class LutApplierTest {
    @Test
    fun `identity tables return the input exactly`() {
        for (size in listOf(2, 17, 33)) {
            val src = samplePixels()
            val dst = src.copyOf()
            LutApplier(Lut.Lut3D.identity(size)).apply(dst)
            assertContentEquals(src, dst, "size $size")
        }
        val identity1d = Lut.Lut1D(2, floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f))
        val src = samplePixels()
        val dst = src.copyOf()
        LutApplier(identity1d).apply(dst)
        assertContentEquals(src, dst)
    }

    @Test
    fun `a red-blue swap table swaps the channels`() {
        val swap = Lut.Lut3D.generate(17) { r, g, b, out ->
            out[0] = b
            out[1] = g
            out[2] = r
        }
        val src = samplePixels()
        val dst = IntArray(src.size)
        LutApplier(swap).apply(src, dst, 1f)
        for (i in src.indices) {
            val p = src[i]
            val want = (p and 0xFF00FF00.toInt()) or ((p and 0xFF) shl 16) or ((p shr 16) and 0xFF)
            assertEquals(want, dst[i], "pixel $i")
        }
    }

    @Test
    fun `a 1D gamma curve`() {
        val size = 1024
        val data = FloatArray(size * 3) { i ->
            val x = (i / 3) / (size - 1f)
            x * x
        }
        val applier = LutApplier(Lut.Lut1D(size, data))
        val px = intArrayOf(argb(0xFF, 128, 255, 0))
        applier.apply(px)
        // 128/255 squared ≈ 0.2520 → 64.3
        assertEquals(argb(0xFF, 64, 255, 0), px[0])
    }

    @Test
    fun `strength blends towards the table output`() {
        val invert = Lut.Lut3D.generate(9) { r, g, b, out ->
            out[0] = 1 - r
            out[1] = 1 - g
            out[2] = 1 - b
        }
        val applier = LutApplier(invert)
        val src = intArrayOf(argb(0xFF, 0, 100, 255))
        val none = src.copyOf().also { applier.apply(it, 0f) }
        assertContentEquals(src, none)
        val full = src.copyOf().also { applier.apply(it, 1f) }
        assertEquals(argb(0xFF, 255, 155, 0), full[0])
        val half = src.copyOf().also { applier.apply(it, 0.5f) }
        // 0 → 127.5 rounds to 128; 100 → 127.5 → 128; 255 → 127.5 → 128
        assertEquals(argb(0xFF, 128, 128, 128), half[0])
    }

    @Test
    fun `outputs and out-of-domain inputs clamp`() {
        val hot = Lut.Lut3D.generate(5) { r, g, b, out ->
            out[0] = r * 2f
            out[1] = g - 1f
            out[2] = b
        }
        val px = intArrayOf(argb(0xFF, 200, 50, 10))
        LutApplier(hot).apply(px)
        assertEquals(argb(0xFF, 255, 0, 10), px[0])

        // A domain of 0..0.5: anything above 0.5 reads the last entry.
        val half = Lut.Lut3D(2, Lut.Lut3D.identity(2).data, domainMin = floatArrayOf(0f, 0f, 0f), domainMax = floatArrayOf(0.5f, 0.5f, 0.5f))
        val q = intArrayOf(argb(0xFF, 255, 64, 0))
        LutApplier(half).apply(q)
        assertEquals(argb(0xFF, 255, 128, 0), q[0])
    }

    @Test
    fun `ranges leave other pixels untouched`() {
        val invert = Lut.Lut3D.generate(2) { r, g, b, out ->
            out[0] = 1 - r
            out[1] = 1 - g
            out[2] = 1 - b
        }
        val px = IntArray(4) { argb(0xFF, 0, 0, 0) }
        LutApplier(invert).apply(px, 1f, from = 1, to = 3)
        assertEquals(listOf(argb(0xFF, 0, 0, 0), argb(0xFF, 255, 255, 255), argb(0xFF, 255, 255, 255), argb(0xFF, 0, 0, 0)), px.toList())
    }

    @Test
    fun `benchmark smoke test on 6 MP`() {
        val px = IntArray(3008 * 2000) { it * 2654435761L.toInt() }
        val applier = LutApplier(FilmLook.PORTRAIT_400.lut)
        val t = measureTime { applier.apply(px) }
        println("33³ tetrahedral on 6 MP, one thread: $t")
    }
}
