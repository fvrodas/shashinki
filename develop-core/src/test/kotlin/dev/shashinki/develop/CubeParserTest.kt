package dev.shashinki.develop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class CubeParserTest {
    private fun cube(size: Int, header: String = "", f: (Int, Int, Int) -> String = { r, g, b ->
        val s = size - 1f
        "${r / s} ${g / s} ${b / s}"
    }) = buildString {
        append(header)
        append("LUT_3D_SIZE $size\n")
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) append(f(r, g, b)).append('\n')
    }

    @Test
    fun `a 3D cube with title, domain, comments and CRLF`() {
        val text = cube(
            2,
            header = "# made by hand\r\nTITLE \"Hand made\"\r\n\r\nDOMAIN_MIN 0 0 0\r\nDOMAIN_MAX 1 1 1\r\n",
        ).replace("\n", "\r\n")
        val lut = assertIs<Lut.Lut3D>(CubeParser.parse(text))
        assertEquals("Hand made", lut.title)
        assertEquals(2, lut.size)
        // Red changes fastest: the second entry is (1, 0, 0).
        assertContentEquals(floatArrayOf(1f, 0f, 0f), lut.data.copyOfRange(3, 6))
        assertContentEquals(floatArrayOf(1f, 1f, 1f), lut.data.copyOfRange(21, 24))
    }

    @Test
    fun `a 33 cube with a non-unit domain`() {
        val lut = CubeParser.parse(cube(33, header = "DOMAIN_MIN 0 0 0\nDOMAIN_MAX 2 2 2\n# comment\n"))
        assertEquals(33, lut.size)
        assertNull(lut.title)
        assertContentEquals(floatArrayOf(2f, 2f, 2f), lut.domainMax)
    }

    @Test
    fun `a 1D cube`() {
        val text = "LUT_1D_SIZE 3\n0 0 0\n0.25 0.5 0.75\n1 1 1\n"
        val lut = assertIs<Lut.Lut1D>(CubeParser.parse(text))
        assertEquals(3, lut.size)
        assertContentEquals(floatArrayOf(0.25f, 0.5f, 0.75f), lut.data.copyOfRange(3, 6))
    }

    @Test
    fun `inline comments and extra whitespace are tolerated`() {
        val lut = CubeParser.parse("LUT_1D_SIZE 2  # two\n 0\t0 0 # black\n1  1   1\n")
        assertEquals(2, lut.size)
    }

    @Test
    fun `errors are typed`() {
        assertIs<CubeException.MissingSize>(assertFailsWith<CubeException> { CubeParser.parse("0 0 0\n") })
        assertIs<CubeException.MissingSize>(assertFailsWith<CubeException> { CubeParser.parse("TITLE \"x\"\n") })
        assertIs<CubeException.SizeOutOfRange>(assertFailsWith<CubeException> { CubeParser.parse("LUT_3D_SIZE 1\n") })
        assertIs<CubeException.SizeOutOfRange>(assertFailsWith<CubeException> { CubeParser.parse("LUT_3D_SIZE 300\n") })
        assertIs<CubeException.Both1DAnd3D>(assertFailsWith<CubeException> { CubeParser.parse("LUT_1D_SIZE 2\nLUT_3D_SIZE 2\n0 0 0\n") })
        val short = assertIs<CubeException.WrongEntryCount>(assertFailsWith<CubeException> { CubeParser.parse(cube(2).lines().dropLast(2).joinToString("\n")) })
        assertEquals(8, short.expected)
        assertEquals(7, short.got)
        assertIs<CubeException.WrongEntryCount>(assertFailsWith<CubeException> { CubeParser.parse(cube(2) + "0 0 0\n") })
        val bad = assertIs<CubeException.BadNumber>(assertFailsWith<CubeException> { CubeParser.parse("LUT_1D_SIZE 2\n0 0 0\n1 x 1\n") })
        assertEquals(3, bad.line)
        assertIs<CubeException.BadNumber>(assertFailsWith<CubeException> { CubeParser.parse("LUT_1D_SIZE 2\n0 0\n1 1 1\n") })
        assertIs<CubeException.BadDomain>(assertFailsWith<CubeException> { CubeParser.parse("DOMAIN_MIN 1 0 0\nDOMAIN_MAX 1 1 1\n" + cube(2)) })
        assertIs<CubeException.TooLarge>(assertFailsWith<CubeException> { CubeParser.parse(ByteArray((CubeParser.MAX_BYTES + 1).toInt())) })
    }
}
