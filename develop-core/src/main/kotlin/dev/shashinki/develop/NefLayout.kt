package dev.shashinki.develop

/** What an image inside a NEF is for. */
public enum class NefImageKind {
    /** A small preview (in IFD0 on Nikon bodies, often uncompressed RGB). */
    THUMBNAIL,

    /** The largest embedded JPEG: what stage A develops. */
    PREVIEW,

    /** The sensor data. */
    RAW,
}

/** One image inside a NEF: where its data is and what it is. */
public data class NefImage(
    val kind: NefImageKind,
    /** Absolute offset of the IFD describing it. */
    val ifdOffset: Long,
    /** Absolute offset and length of its data in the file. */
    val dataOffset: Long,
    val dataLength: Long,
    /** Pixels; for JPEGs read from the JPEG's frame header, 0 if unknown. */
    val width: Int,
    val height: Int,
    /** TIFF Compression: 1 none, 6/7 JPEG, 34713 Nikon NEF compressed. */
    val compression: Int,
    val bitsPerSample: List<Int> = emptyList(),
    /** CFA pattern (0 R, 1 G, 2 B), row by row, with its repeat size, for raw data. */
    val cfaPattern: List<Int> = emptyList(),
    val cfaRepeat: Pair<Int, Int>? = null,
) {
    /** Whether the data is a JPEG stream. */
    val isJpeg: Boolean get() = compression == 6 || compression == 7 || compression == 99
}

/** The parts of Nikon's MakerNote the raw path needs (stage B). Offsets are absolute. */
public data class NikonMakerNote(
    /** Absolute offset of the MakerNote in the file. */
    val offset: Long,
    /** MakerNote version from its first two binary bytes, e.g. "0210". */
    val version: String,
    /** NEFCompression (0x0093): 1 lossy type 1, 2 uncompressed, 3 lossless, 4 lossy type 2. */
    val nefCompression: Int? = null,
    /** WB_RBLevels (0x000C): red and blue multipliers (and more on some bodies). */
    val wbLevels: List<Rational> = emptyList(),
    /** NEFLinearizationTable (0x0096): where it is; decoded in stage B. */
    val linearizationOffset: Long? = null,
    val linearizationLength: Int? = null,
    /** Byte order of the MakerNote's own TIFF (its values, e.g. the linearization table, use it). */
    val bigEndian: Boolean = true,
    /** ColorBalance (0x0097): white balance on bodies without WB_RBLevels, e.g. the D70 (expected version 0103). */
    val colorBalanceOffset: Long? = null,
    val colorBalanceLength: Int? = null,
)

/** The structure of a NEF file. */
public data class NefLayout(
    val bigEndian: Boolean,
    val make: String?,
    val model: String?,
    val images: List<NefImage>,
    val makerNote: NikonMakerNote?,
) {
    val preview: NefImage? get() = images.firstOrNull { it.kind == NefImageKind.PREVIEW }
    val raw: NefImage? get() = images.firstOrNull { it.kind == NefImageKind.RAW }
    val thumbnail: NefImage? get() = images.firstOrNull { it.kind == NefImageKind.THUMBNAIL }

    /** A plain-text summary for diagnostics (Camera details). */
    public fun describe(): String = buildString {
        appendLine("Byte order: ${if (bigEndian) "MM (big-endian)" else "II (little-endian)"}; ${listOfNotNull(make, model).joinToString(" ")}")
        images.forEach { i ->
            append("${i.kind}: ${i.width}x${i.height}, ${i.dataLength} B at ${i.dataOffset}, compression ${i.compression}")
            if (i.bitsPerSample.isNotEmpty()) append(", ${i.bitsPerSample.joinToString("/")} bit")
            if (i.cfaPattern.isNotEmpty()) append(", CFA ${i.cfaRepeat?.let { "${it.first}x${it.second} " } ?: ""}${i.cfaPattern.joinToString("") { "RGB"[it.coerceIn(0, 2)].toString() }}")
            appendLine()
        }
        makerNote?.let { m ->
            append("MakerNote v${m.version} at ${m.offset}: NEFCompression ${m.nefCompression ?: "?"}")
            if (m.wbLevels.isNotEmpty()) append(", WB ${m.wbLevels.joinToString("/") { "%.3f".format(java.util.Locale.ROOT, it.toDouble()) }}")
            m.linearizationOffset?.let { append(", linearization ${m.linearizationLength} B at $it") }
            m.colorBalanceOffset?.let { append(", ColorBalance ${m.colorBalanceLength} B at $it") }
            appendLine()
        } ?: appendLine("MakerNote: not found")
    }.trimEnd()

    public companion object {
        /** TIFF compression for Nikon's compressed NEF raw data. */
        public const val COMPRESSION_NIKON: Int = 34713

        /** A file of [size] bytes of which only [head] (its first bytes) is loaded. */
        public fun parse(head: ByteArray, size: Long): NefParse =
            parse(SparseBytes(size).also { it.add(0, head) })

        /**
         * Parses as much of the NEF as is loaded in [source]. When it needs more, it returns
         * [NefParse.NeedMore]; load that range into [source] and call again.
         */
        public fun parse(source: SparseBytes): NefParse = try {
            NefParser(source).parse()
        } catch (e: TiffException.Missing) {
            NefParse.NeedMore(e.offset, e.length)
        } catch (e: TiffException.Malformed) {
            NefParse.Invalid(e.message ?: "malformed TIFF")
        }
    }
}

/** The result of [NefLayout.parse]. */
public sealed interface NefParse {
    public data class Parsed(val layout: NefLayout) : NefParse

    /** Load `[offset, offset + length)` and parse again. */
    public data class NeedMore(val offset: Long, val length: Int) : NefParse

    /** Not a NEF (or a damaged one). */
    public data class Invalid(val reason: String) : NefParse
}

private class NefParser(private val source: SparseBytes) {
    fun parse(): NefParse {
        val t = Tiff.of(source) ?: return NefParse.Invalid("no TIFF header")
        val ifd0 = t.ifd(t.firstIfd)
        val found = mutableListOf<Candidate>()
        // IFD0, its chain, and the SubIFDs of each (Nikon keeps the preview and the raw data there).
        var ifd: Ifd? = ifd0
        var hops = 0
        val seen = HashSet<Long>()
        while (ifd != null && hops++ < MAX_CHAIN && seen.add(ifd.offset)) {
            classify(t, ifd)?.let(found::add)
            ifd[TAG_SUB_IFDS]?.let { e ->
                t.ints(e).take(MAX_SUB_IFDS).forEach { sub -> if (seen.add(t.absolute(sub))) classify(t, t.ifd(sub))?.let(found::add) }
            }
            ifd = ifd.next.takeIf { it != 0L }?.let { t.ifd(it) }
        }
        val images = assignKinds(found)
        val makerNote = ifd0[TAG_EXIF_IFD]?.let(t::int)?.let { t.ifd(it) }?.get(TAG_MAKER_NOTE)?.let { nikonMakerNote(it) }
        val layout = NefLayout(
            bigEndian = t.bigEndian,
            make = ifd0[TAG_MAKE]?.let(t::ascii),
            model = ifd0[TAG_MODEL]?.let(t::ascii),
            images = images,
            makerNote = makerNote,
        )
        return NefParse.Parsed(layout)
    }

    private class Candidate(val image: NefImage, val subfileType: Long?)

    private fun classify(t: Tiff, ifd: Ifd): Candidate? {
        val subfile = ifd[TAG_NEW_SUBFILE_TYPE]?.let(t::int)
        val compression = ifd[TAG_COMPRESSION]?.let(t::int)?.toInt() ?: 1
        val bits = ifd[TAG_BITS_PER_SAMPLE]?.let { t.ints(it).map(Long::toInt) } ?: emptyList()
        var width = ifd[TAG_WIDTH]?.let(t::int)?.toInt() ?: 0
        var height = ifd[TAG_HEIGHT]?.let(t::int)?.toInt() ?: 0
        val jpegOffset = ifd[TAG_JPEG_OFFSET]?.let(t::int)
        val jpegLength = ifd[TAG_JPEG_LENGTH]?.let(t::int)
        val (offset, length) = if (jpegOffset != null && jpegLength != null && jpegLength > 0) {
            t.absolute(jpegOffset) to jpegLength
        } else {
            val offsets = ifd[TAG_STRIP_OFFSETS]?.let { t.ints(it) } ?: return null
            val counts = ifd[TAG_STRIP_BYTE_COUNTS]?.let { t.ints(it) } ?: return null
            if (offsets.isEmpty() || offsets.size != counts.size) return null
            // Strips are stored one after another; the image spans from the first to the end of the last.
            t.absolute(offsets.first()) to (offsets.last() + counts.last() - offsets.first())
        }
        if (offset < 0 || length <= 0 || offset + length > source.size) return null
        val isJpeg = jpegOffset != null || compression == 6 || compression == 7
        if (isJpeg) jpegSize(offset, length)?.let { (w, h) -> width = w; height = h }
        val cfaRepeat = ifd[TAG_CFA_REPEAT]?.let { t.ints(it) }?.takeIf { it.size == 2 }?.let { it[0].toInt() to it[1].toInt() }
        val cfa = ifd[TAG_CFA_PATTERN]?.let { e -> t.ints(e).map(Long::toInt) } ?: emptyList()
        val image = NefImage(
            kind = NefImageKind.THUMBNAIL,
            ifdOffset = ifd.offset,
            dataOffset = offset,
            dataLength = length,
            width = width,
            height = height,
            compression = if (isJpeg && compression == 1) 6 else compression,
            bitsPerSample = bits,
            cfaPattern = cfa,
            cfaRepeat = cfaRepeat,
        )
        return Candidate(image, subfile)
    }

    /** Raw: Nikon compression or full-resolution subfile type 0 with CFA data. Preview: the largest JPEG. */
    private fun assignKinds(found: List<Candidate>): List<NefImage> {
        val raw = found.firstOrNull { it.image.compression == NefLayout.COMPRESSION_NIKON } ?: found.firstOrNull {
            it.subfileType == 0L && !it.image.isJpeg && it.image.cfaPattern.isNotEmpty()
        }
        val preview = found.filter { it !== raw && it.image.isJpeg }.maxByOrNull { it.image.width.toLong() * it.image.height + it.image.dataLength }
        return found.map { c ->
            when {
                c === raw -> c.image.copy(kind = NefImageKind.RAW)
                c === preview -> c.image.copy(kind = NefImageKind.PREVIEW)
                else -> c.image
            }
        }
    }

    /** Width and height from a JPEG's SOF segment. */
    private fun jpegSize(offset: Long, length: Long): Pair<Int, Int>? {
        source.ensure(offset, minOf(length, JPEG_HEAD).toInt())
        if (source.u8(offset) != 0xFF || source.u8(offset + 1) != 0xD8) return null
        var at = offset + 2
        val end = offset + length
        while (at + 4 <= end) {
            if (source.u8(at) != 0xFF) return null
            val marker = source.u8(at + 1)
            if (marker == 0xFF) {
                at++
                continue
            }
            if (marker == 0xD9 || marker == 0xDA) return null
            val segLength = (source.u8(at + 2) shl 8) or source.u8(at + 3)
            if (marker in SOF_MARKERS) {
                val h = (source.u8(at + 5) shl 8) or source.u8(at + 6)
                val w = (source.u8(at + 7) shl 8) or source.u8(at + 8)
                return w to h
            }
            at += 2 + segLength
        }
        return null
    }

    /** Nikon type-3 MakerNote: "Nikon\0", a version, two bytes, then a TIFF whose offsets count from there. */
    private fun nikonMakerNote(e: TiffEntry): NikonMakerNote? {
        val at = e.valueOffset
        if (e.byteLength < 18) return null
        source.ensure(at, 18)
        val sig = ByteArray(6) { source.u8(at + it).toByte() }
        if (!sig.contentEquals(NIKON)) return null
        // Binary, e.g. 02 10 00 00 for version 2.10.
        val version = "%02x%02x".format(source.u8(at + 6), source.u8(at + 7))
        val mt = Tiff.of(source, base = at + 10) ?: return null
        val ifd = mt.ifd(mt.firstIfd)
        val lin = ifd[TAG_NIKON_LINEARIZATION]
        val balance = ifd[TAG_NIKON_COLOR_BALANCE]
        return NikonMakerNote(
            offset = at,
            version = version,
            nefCompression = ifd[TAG_NIKON_NEF_COMPRESSION]?.let(mt::int)?.toInt(),
            wbLevels = ifd[TAG_NIKON_WB_LEVELS]?.let(mt::rationals) ?: emptyList(),
            linearizationOffset = lin?.valueOffset,
            linearizationLength = lin?.byteLength?.toInt(),
            bigEndian = mt.bigEndian,
            colorBalanceOffset = balance?.valueOffset,
            colorBalanceLength = balance?.byteLength?.toInt(),
        )
    }

    private companion object {
        const val TAG_NEW_SUBFILE_TYPE = 0x00FE
        const val TAG_WIDTH = 0x0100
        const val TAG_HEIGHT = 0x0101
        const val TAG_BITS_PER_SAMPLE = 0x0102
        const val TAG_COMPRESSION = 0x0103
        const val TAG_MAKE = 0x010F
        const val TAG_MODEL = 0x0110
        const val TAG_STRIP_OFFSETS = 0x0111
        const val TAG_STRIP_BYTE_COUNTS = 0x0117
        const val TAG_SUB_IFDS = 0x014A
        const val TAG_JPEG_OFFSET = 0x0201
        const val TAG_JPEG_LENGTH = 0x0202
        const val TAG_CFA_REPEAT = 0x828D
        const val TAG_CFA_PATTERN = 0x828E
        const val TAG_EXIF_IFD = 0x8769
        const val TAG_MAKER_NOTE = 0x927C
        const val TAG_NIKON_WB_LEVELS = 0x000C
        const val TAG_NIKON_NEF_COMPRESSION = 0x0093
        const val TAG_NIKON_LINEARIZATION = 0x0096
        const val TAG_NIKON_COLOR_BALANCE = 0x0097

        const val MAX_CHAIN = 4
        const val MAX_SUB_IFDS = 8

        /** Bytes of a JPEG to load to find its frame header. */
        const val JPEG_HEAD = 4096L
        val SOF_MARKERS = setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)
        val NIKON = byteArrayOf('N'.code.toByte(), 'i'.code.toByte(), 'k'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 0)
    }
}
