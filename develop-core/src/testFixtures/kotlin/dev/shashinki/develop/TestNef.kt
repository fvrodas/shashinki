package dev.shashinki.develop

import java.io.ByteArrayOutputStream

/** A minimal JPEG whose frame header says [width]×[height], padded to about [size] bytes. */
public fun fakeJpeg(width: Int, height: Int, size: Int = 2_000): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
    out.write(byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0, 67) + ByteArray(65) { 1 })
    out.write(
        byteArrayOf(
            0xFF.toByte(), 0xC0.toByte(), 0, 17, 8,
            (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(),
            3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
        ),
    )
    out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2))
    out.write(ByteArray(maxOf(0, size - out.size() - 2)) { 0x55 })
    out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
    return out.toByteArray()
}

/**
 * A NEF-shaped file laid out like a D70's: IFD0 (160×120 RGB thumbnail) with two SubIFDs (a JPEG
 * preview and the Nikon-compressed raw strip), an EXIF IFD with a Nikon type-3 MakerNote, then the
 * data. The raw strip is filler: only its position matters here.
 */
public object TestNef {
    public const val PREVIEW_SIZE: Int = 300_000
    public const val RAW_SIZE: Int = 2_000_000
    public val wb: List<Rational> = listOf(Rational(1_789, 1_000), Rational(1_421, 1_000), Rational(1, 1), Rational(1, 1))
    public val linearization: ByteArray = ByteArray(46) { it.toByte() }

    /** The MakerNote block as written (signature, version, TIFF), to check it is carried over byte for byte. */
    public fun makerNote(big: Boolean = true): ByteArray = TiffWriter(big = true).run {
        val ifd = ifd(listOf(short(0x0093, 1), rational(0x000C, *wb.toTypedArray()), undefined(0x0096, linearization)))
        byteArrayOf('N'.code.toByte(), 'i'.code.toByte(), 'k'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 0, 2, 0x10, 0, 0) + finish(ifd)
    }

    public fun build(big: Boolean = true): ByteArray {
        var offsets = mapOf("thumb" to 0L, "preview" to 0L, "raw" to 0L)
        repeat(2) { offsets = layout(big, offsets).second }
        return layout(big, offsets).first
    }

    private fun layout(big: Boolean, at: Map<String, Long>): Pair<ByteArray, Map<String, Long>> {
        val w = TiffWriter(big)
        val makerNote = makerNote()
        val exif = w.ifd(
            listOf(
                w.undefined(0x927C, makerNote), w.short(0x8827, 400),
                w.rational(0x829A, Rational(1, 250)), w.rational(0x829D, Rational(56, 10)),
                w.ascii(0x9003, "2026:12:07 23:05:38"),
            ),
        )
        val preview = w.ifd(listOf(w.long(0x00FE, 1), w.short(0x0103, 6), w.long(0x0201, at.getValue("preview")), w.long(0x0202, PREVIEW_SIZE.toLong())))
        val raw = w.ifd(
            listOf(
                w.long(0x00FE, 0), w.long(0x0100, 3_008), w.long(0x0101, 2_000), w.short(0x0102, 12), w.short(0x0103, 34_713),
                w.long(0x0111, at.getValue("raw")), w.long(0x0117, RAW_SIZE.toLong()), w.short(0x828D, 2, 2), w.byte(0x828E, 2, 1, 1, 0),
            ),
        )
        val ifd0 = w.ifd(
            listOf(
                w.long(0x00FE, 1), w.short(0x0100, 160), w.short(0x0101, 120), w.short(0x0102, 8, 8, 8), w.short(0x0103, 1),
                w.ascii(0x010F, "NIKON CORPORATION"), w.ascii(0x0110, "NIKON D70"), w.short(0x0112, 8),
                w.ascii(0x0132, "2026:12:07 23:05:38"),
                w.long(0x0111, at.getValue("thumb")), w.long(0x0117, 160L * 120 * 3),
                w.long(0x014A, preview, raw), w.long(0x8769, exif),
            ),
        )
        val thumb = w.blob(ByteArray(160 * 120 * 3) { 7 })
        val jpeg = w.blob(fakeJpeg(3_008, 2_000, PREVIEW_SIZE))
        val strip = w.blob(ByteArray(RAW_SIZE) { (it * 13).toByte() })
        return w.finish(ifd0) to mapOf("thumb" to thumb, "preview" to jpeg, "raw" to strip)
    }

    /** A ColorBalance 0103 block (big-endian) with levels R, G, B, G. */
    public fun colorBalance0103(r: Int, g: Int, b: Int): ByteArray =
        "0103".encodeToByteArray() + ByteArray(16) + byteArrayOf(
            (r shr 8).toByte(), r.toByte(), (g shr 8).toByte(), g.toByte(), (b shr 8).toByte(), b.toByte(), (g shr 8).toByte(), g.toByte(),
        )

    /**
     * A NEF with real (losslessly encoded) raw data: [pixels] (sRGB, [width] × [height]) turned
     * into a BGGR mosaic for a D70 with as-shot white balance [wb], with a 2-pixel border.
     */
    public fun withRaw(pixels: IntArray, width: Int, height: Int, wb: FloatArray = floatArrayOf(1.8f, 1f, 1.4f)): ByteArray {
        val sensorW = width + 4
        val sensorH = height + 4
        val (matrix, _) = CameraColour.forModel("NIKON D70")
        val meta = RawMeta("NIKON D70", intArrayOf(2, 1, 1, 0), 0, 4095, wb, true, matrix, intArrayOf(2, 2, width, height))
        val strip = NikonEncoder.encode(RawSynth.mosaic(pixels, width, height, meta, sensorW, sensorH), sensorW, sensorH)
        val preview = fakeJpeg(width, height, 500)
        val levels = IntArray(3) { (wb[it] * 256).toInt() }
        var at = mapOf("preview" to 0L, "raw" to 0L)
        var bytes = ByteArray(0)
        repeat(2) {
            val w = TiffWriter(big = true)
            val makerNote = TiffWriter(big = true).run {
                val ifd = ifd(
                    listOf(
                        short(0x0093, 2), undefined(0x0096, NikonEncoder.identityTable()),
                        undefined(0x0097, colorBalance0103(levels[0], levels[1], levels[2])),
                    ),
                )
                byteArrayOf('N'.code.toByte(), 'i'.code.toByte(), 'k'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 0, 2, 0x10, 0, 0) + finish(ifd)
            }
            val exif = w.ifd(listOf(w.undefined(0x927C, makerNote)))
            val sub1 = w.ifd(listOf(w.long(0x00FE, 1), w.short(0x0103, 6), w.long(0x0201, at.getValue("preview")), w.long(0x0202, preview.size.toLong())))
            val sub2 = w.ifd(
                listOf(
                    w.long(0x00FE, 0), w.long(0x0100, sensorW.toLong()), w.long(0x0101, sensorH.toLong()), w.short(0x0102, 12),
                    w.short(0x0103, 34_713), w.long(0x0111, at.getValue("raw")), w.long(0x0117, strip.size.toLong()),
                    w.short(0x828D, 2, 2), w.byte(0x828E, 2, 1, 1, 0),
                ),
            )
            val ifd0 = w.ifd(listOf(w.ascii(0x010F, "NIKON CORPORATION"), w.ascii(0x0110, "NIKON D70"), w.long(0x014A, sub1, sub2), w.long(0x8769, exif)))
            at = mapOf("preview" to w.blob(preview), "raw" to w.blob(strip))
            bytes = w.finish(ifd0)
        }
        return bytes
    }
}
