package dev.shashinki.develop

/** Why a `.cube` file couldn't be read. */
public sealed class CubeException(message: String) : Exception(message) {
    /** Neither `LUT_3D_SIZE` nor `LUT_1D_SIZE` appears before the data. */
    public class MissingSize : CubeException("no LUT_3D_SIZE or LUT_1D_SIZE")

    /** The size is outside 2..256 (3D) or 2..65536 (1D). */
    public class SizeOutOfRange(public val size: Int) : CubeException("LUT size $size is out of range")

    /** Both a 1D and a 3D size: the spec allows it (a shaper + cube), this parser doesn't. */
    public class Both1DAnd3D : CubeException("files with both a 1D and a 3D table are not supported")

    /** The number of data lines doesn't match the declared size. */
    public class WrongEntryCount(public val expected: Int, public val got: Int) :
        CubeException("expected $expected entries, got $got")

    /** A line that should hold numbers doesn't. [line] is 1-based. */
    public class BadNumber(public val line: Int) : CubeException("bad number on line $line")

    /** A DOMAIN_MIN value isn't below its DOMAIN_MAX value. */
    public class BadDomain : CubeException("DOMAIN_MIN must be below DOMAIN_MAX")

    /** The file is larger than [CubeParser.MAX_BYTES]. */
    public class TooLarge(public val bytes: Long) : CubeException("file of $bytes bytes is too large")
}

/**
 * Reads `.cube` LUT files, written from Adobe's public *Cube LUT Specification 1.0*: `TITLE`,
 * `LUT_3D_SIZE` / `LUT_1D_SIZE`, `DOMAIN_MIN` / `DOMAIN_MAX`, `#` comments, blank lines, CRLF line
 * endings, and data lines of three numbers with red changing fastest.
 */
public object CubeParser {
    /** The largest file accepted: a 256³ table is about 16.7 M entries; this cap keeps imports bounded. */
    public const val MAX_BYTES: Long = 32L * 1024 * 1024

    /** Parses a file's bytes (UTF-8 or ASCII). @throws CubeException */
    public fun parse(bytes: ByteArray): Lut {
        if (bytes.size > MAX_BYTES) throw CubeException.TooLarge(bytes.size.toLong())
        return parse(bytes.decodeToString().lineSequence())
    }

    /** Parses a file's text. @throws CubeException */
    public fun parse(text: String): Lut = parse(text.lineSequence())

    /** Parses a file's lines. @throws CubeException */
    public fun parse(lines: Sequence<String>): Lut {
        var title: String? = null
        var size3 = 0
        var size1 = 0
        val min = floatArrayOf(0f, 0f, 0f)
        val max = floatArrayOf(1f, 1f, 1f)
        var data: FloatArray? = null
        var count = 0
        var expected = 0

        lines.forEachIndexed { index, raw ->
            val lineNo = index + 1
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val first = line[0]
            if (first.isDigit() || first == '-' || first == '+' || first == '.') {
                // A data line: the size must be known by now.
                val buf = data ?: run {
                    if (size1 > 0 && size3 > 0) throw CubeException.Both1DAnd3D()
                    expected = when {
                        size3 > 0 -> size3 * size3 * size3
                        size1 > 0 -> size1
                        else -> throw CubeException.MissingSize()
                    }
                    FloatArray(expected * 3).also { data = it }
                }
                if (count >= expected) throw CubeException.WrongEntryCount(expected, count + 1)
                val parts = line.split(WHITESPACE)
                if (parts.size != 3) throw CubeException.BadNumber(lineNo)
                for (c in 0 until 3) {
                    val v = parts[c].toFloatOrNull()
                    if (v == null || !v.isFinite()) throw CubeException.BadNumber(lineNo)
                    buf[count * 3 + c] = v
                }
                count++
                return@forEachIndexed
            }
            val keyword = line.substringBefore(' ').substringBefore('\t').uppercase()
            val rest = line.substring(keyword.length).trim()
            when (keyword) {
                "TITLE" -> title = rest.removeSurrounding("\"").ifEmpty { null }
                "LUT_3D_SIZE" -> {
                    size3 = rest.toIntOrNull() ?: throw CubeException.BadNumber(lineNo)
                    if (size3 !in 2..256) throw CubeException.SizeOutOfRange(size3)
                }
                "LUT_1D_SIZE" -> {
                    size1 = rest.toIntOrNull() ?: throw CubeException.BadNumber(lineNo)
                    if (size1 !in 2..65_536) throw CubeException.SizeOutOfRange(size1)
                }
                "DOMAIN_MIN", "DOMAIN_MAX" -> {
                    val parts = rest.split(WHITESPACE)
                    if (parts.size != 3) throw CubeException.BadNumber(lineNo)
                    val target = if (keyword == "DOMAIN_MIN") min else max
                    for (c in 0 until 3) target[c] = parts[c].toFloatOrNull() ?: throw CubeException.BadNumber(lineNo)
                }
                // Other keywords (e.g. LUT_3D_INPUT_RANGE from older tools) are ignored.
                else -> Unit
            }
        }

        if (size1 > 0 && size3 > 0) throw CubeException.Both1DAnd3D()
        if (size1 == 0 && size3 == 0) throw CubeException.MissingSize()
        if (expected == 0) expected = if (size3 > 0) size3 * size3 * size3 else size1
        if (count != expected) throw CubeException.WrongEntryCount(expected, count)
        for (c in 0 until 3) if (min[c] >= max[c]) throw CubeException.BadDomain()
        val values = data!!
        return if (size3 > 0) Lut.Lut3D(size3, values, title, min, max) else Lut.Lut1D(size1, values, title, min, max)
    }

    private val WHITESPACE = Regex("\\s+")
}
