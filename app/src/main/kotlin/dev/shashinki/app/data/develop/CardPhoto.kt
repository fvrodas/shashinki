package dev.shashinki.app.data.develop

import dev.shashinki.ptp.PtpDateTime
import dev.shashinki.ptp.nikon.CardObject
import dev.shashinki.ptp.nikon.ObjectKind

/**
 * One tile in the Develop grid. A NEF+JPEG pair is one tile for the JPEG ([rawSibling] set); a NEF
 * on its own is developed from its embedded preview (D47). Other files (movies, sidecars) are left out.
 */
data class CardPhoto(
    /** The object shown and downloaded: the JPEG for a pair. */
    val handle: Long,
    val filename: String,
    /** PTP DateTime text, as the camera sent it. */
    val captureDate: String,
    val width: Long,
    val height: Long,
    /** Bytes. */
    val size: Long,
    /** [ObjectKind.JPEG] or [ObjectKind.RAW]. */
    val kind: ObjectKind,
    /** A JPEG shot together with a NEF of the same name. */
    val rawSibling: Boolean = false,
    /** `false` for a placeholder whose ObjectInfo hasn't been read yet (L1). */
    val loaded: Boolean = true,
    /** The NEF holding this photo's raw data (itself for a lone NEF, the sibling for a pair), or `null`. */
    val rawHandle: Long? = null,
    val rawSize: Long = 0,
) {
    /** Whether the raw data can be developed (stage B). */
    val hasRaw: Boolean get() = loaded && rawHandle != null

    val captured: PtpDateTime? get() = PtpDateTime.parse(captureDate)

    /** JPEGs, and lone NEFs through their embedded preview (D47). */
    val developable: Boolean get() = loaded && (kind == ObjectKind.JPEG || kind == ObjectKind.RAW)

    /** Developed from a NEF's embedded preview rather than a camera JPEG. */
    val fromPreview: Boolean get() = loaded && kind == ObjectKind.RAW

    /** Cache key: handles can be reused, so the size and date are part of it. */
    val key: String get() = if (loaded) "$handle:$size:$captureDate" else "$handle:pending"

    companion object {
        /** A tile for a file whose details are still being read. */
        fun pending(handle: Long) = CardPhoto(handle, "", "", 0, 0, 0, ObjectKind.OTHER, loaded = false)

        /**
         * Turns a card listing (newest first) into tiles, keeping its order. Pairs are matched by
         * folder and file stem, ignoring case (`DSC_0042.NEF` + `DSC_0042.JPG`).
         */
        fun from(objects: List<CardObject>): List<CardPhoto> {
            fun stem(o: CardObject) = o.info.parent to o.filename.substringBeforeLast('.').lowercase()
            val jpegStems = objects.filter { it.kind == ObjectKind.JPEG }.mapTo(HashSet(), ::stem)
            val raws = objects.filter { it.kind == ObjectKind.RAW }.associateBy(::stem)
            return objects.mapNotNull { o ->
                when (o.kind) {
                    ObjectKind.JPEG -> photo(o, raw = raws[stem(o)])
                    ObjectKind.RAW -> if (stem(o) in jpegStems) null else photo(o, raw = o)
                    ObjectKind.OTHER -> null
                }
            }
        }

        private fun photo(o: CardObject, raw: CardObject? = null) = CardPhoto(
            handle = o.handle,
            filename = o.filename,
            captureDate = o.info.captureDate,
            width = o.info.imageWidth,
            height = o.info.imageHeight,
            size = o.size,
            kind = o.kind,
            rawSibling = raw != null && raw !== o,
            rawHandle = raw?.handle,
            rawSize = raw?.size ?: 0,
        )
    }
}
