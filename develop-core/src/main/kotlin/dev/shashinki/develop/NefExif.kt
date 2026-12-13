package dev.shashinki.develop

/**
 * Rebuilds an EXIF APP1 segment for a NEF's embedded preview, which has no EXIF of its own (RAW
 * plan R2.3). The camera's tags are copied from the NEF's IFD0 and EXIF IFD with their values,
 * relocated into a new TIFF in the NEF's byte order.
 *
 * Left out: the tags that describe the NEF's own images and links (sizes, strips, SubIFDs, CFA,
 * the GPS/interop pointers, XMP). Kept: everything else, including Orientation and the Nikon
 * MakerNote, whose offsets count from its own header, so it stays valid when moved. Only if the
 * segment would exceed JPEG's 64 KB limit is the MakerNote dropped.
 */
public object NefExif {
    private val IFD0_STRUCTURE = setOf(
        0x00FE, 0x00FF, 0x0100, 0x0101, 0x0102, 0x0103, 0x0106, 0x0111, 0x0115, 0x0116, 0x0117, 0x011C,
        0x0140, 0x0153, 0x014A, 0x0201, 0x0202, 0x02BC, 0x828D, 0x828E, 0x8769, 0x8825,
    )
    private val EXIF_STRUCTURE = setOf(0xA005)
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_MAKER_NOTE = 0x927C
    private const val MAX_SEGMENT = 0xFFFF - 2

    /**
     * The APP1 segment, or `null` if [source] isn't a TIFF.
     *
     * @throws TiffException.Missing when a value isn't loaded yet; load it and call again.
     */
    public fun app1(source: SparseBytes): ByteArray? {
        val t = Tiff.of(source) ?: return null
        val ifd0 = t.ifd(t.firstIfd)
        val exif = ifd0[TAG_EXIF_IFD]?.let(t::int)?.let { t.ifd(it) }
        // Read every value first, so a Missing range is reported before anything is written.
        val ifd0Entries = copy(t, ifd0, IFD0_STRUCTURE)
        val exifEntries = exif?.let { copy(t, it, EXIF_STRUCTURE) }
        val full = build(t.bigEndian, ifd0Entries, exifEntries)
        if (full.size <= MAX_SEGMENT) return full
        return build(t.bigEndian, ifd0Entries, exifEntries?.filterNot { it.tag == TAG_MAKER_NOTE }).takeIf { it.size <= MAX_SEGMENT }
    }

    private fun copy(t: Tiff, ifd: Ifd, drop: Set<Int>): List<TiffWriterEntry> =
        ifd.entries.values.filter { it.tag !in drop }.map { e -> TiffWriterEntry(e.tag, e.type, e.count.toInt(), t.bytes(e)) }

    private fun build(big: Boolean, ifd0: List<TiffWriterEntry>, exif: List<TiffWriterEntry>?): ByteArray {
        val w = TiffWriter(big)
        val exifAt = exif?.takeIf { it.isNotEmpty() }?.let { w.ifd(it) }
        val root = ifd0 + listOfNotNull(exifAt?.let { w.long(TAG_EXIF_IFD, it) })
        val tiff = w.finish(w.ifd(root))
        val payload = "Exif".encodeToByteArray() + byteArrayOf(0, 0) + tiff
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }
}
