package dev.shashinki.develop

/** A decoded NEF: its sensor data and what colour processing needs. */
public class DecodedNef(public val raw: RawImage, public val meta: RawMeta, public val layout: NefLayout)

/** Decodes the raw data of a whole NEF file (stage B). */
public object NefRaw {
    /** More out-of-curve samples than this share means the file was misread. */
    private const val MAX_ERROR_SHARE = 0.01

    /**
     * Decodes [nef] (the whole file).
     *
     * @throws RawException when the file has no readable raw data, an unsupported compression, or
     *   decodes with too many errors to trust.
     */
    public fun decode(nef: ByteArray): DecodedNef {
        val source = SparseBytes.of(nef)
        val layout = when (val r = NefLayout.parse(source)) {
            is NefParse.Parsed -> r.layout
            is NefParse.Invalid -> throw RawException("not a NEF: ${r.reason}")
            is NefParse.NeedMore -> throw RawException("NEF is truncated")
        }
        val image = layout.raw ?: throw RawException("no raw image in the NEF")
        if (image.compression != NefLayout.COMPRESSION_NIKON) throw RawException("raw compression ${image.compression} is not supported")
        val mn = layout.makerNote ?: throw RawException("no Nikon MakerNote")
        val linAt = mn.linearizationOffset ?: throw RawException("no linearization table")
        val table = source.bytes(linAt, mn.linearizationLength ?: 0)
        val bits = image.bitsPerSample.firstOrNull() ?: 12
        val curve = NikonDecoder.parseCurve(table, mn.bigEndian, bits)
        val raw = NikonDecoder.decode(nef, image.dataOffset.toInt(), image.width, image.height, curve)
        if (raw.errors > raw.data.size * MAX_ERROR_SHARE) throw RawException("raw data decoded with ${raw.errors} errors")

        val (matrix, daylight) = CameraColour.forModel(layout.model)
        val asShot = mn.colorBalanceOffset?.let { at ->
            ColorBalance.parse(source.bytes(at, mn.colorBalanceLength ?: 0), mn.bigEndian)
        }
        val cfa = image.cfaPattern.takeIf { it.size == 4 && image.cfaRepeat == (2 to 2) }?.toIntArray() ?: intArrayOf(2, 1, 1, 0)
        val preview = layout.preview
        val crop = if (preview != null && preview.width > 0) {
            RawDeveloper.centredCrop(image.width, image.height, preview.width, preview.height)
        } else {
            RawDeveloper.centredCrop(image.width, image.height, image.width, image.height)
        }
        val meta = RawMeta(
            model = layout.model,
            cfa = cfa,
            black = 0,
            white = curve.white,
            wb = asShot ?: daylight,
            wbFromFile = asShot != null,
            camToSrgb = matrix,
            crop = crop,
        )
        return DecodedNef(raw, meta, layout)
    }
}
