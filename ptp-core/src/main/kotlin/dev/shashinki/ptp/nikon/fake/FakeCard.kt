package dev.shashinki.ptp.nikon.fake

import dev.shashinki.ptp.ObjectInfo
import dev.shashinki.ptp.Ptp

/** A file (or folder) on a [FakeCard]. */
public class FakeObject(
    public val filename: String,
    public val format: Int,
    /** The file's bytes. PTP doesn't look inside them, so tests can use any pattern. */
    public val data: ByteArray = ByteArray(0),
    /** Thumbnail bytes, or `null` for none (GetThumb answers NoThumbnailPresent). */
    public val thumb: ByteArray? = null,
    /** PTP DateTime text, e.g. `20260101T120000`. */
    public val captureDate: String = "",
    public val width: Long = 0,
    public val height: Long = 0,
    public val thumbWidth: Long = 160,
    public val thumbHeight: Long = 120,
) {
    /** The ObjectInfo the fake reports for this object. */
    public fun info(storageId: Long, parent: Long, sequence: Long): ObjectInfo = ObjectInfo(
        storageId = storageId,
        format = format,
        compressedSize = data.size.toLong(),
        thumbFormat = if (thumb != null) Ptp.OFC_EXIF_JPEG else 0,
        thumbSize = thumb?.size?.toLong() ?: 0,
        thumbWidth = if (thumb != null) thumbWidth else 0,
        thumbHeight = if (thumb != null) thumbHeight else 0,
        imageWidth = width,
        imageHeight = height,
        bitDepth = if (width > 0) 24 else 0,
        parent = parent,
        associationType = if (format == Ptp.OFC_ASSOCIATION) 0x0001 else 0, // generic folder
        sequence = sequence,
        filename = filename,
        captureDate = captureDate,
        modificationDate = captureDate,
    )

    public companion object {
        /** A folder (PTP association). */
        public fun folder(name: String): FakeObject = FakeObject(name, Ptp.OFC_ASSOCIATION)

        /**
         * A small JPEG-like object: its bytes are a deterministic pattern of [size] bytes, so a
         * download can be checked byte for byte.
         */
        public fun jpeg(name: String, captureDate: String, size: Int = 4_000, thumb: Boolean = true): FakeObject =
            FakeObject(
                filename = name,
                format = Ptp.OFC_EXIF_JPEG,
                data = pattern(size, name.hashCode()),
                thumb = if (thumb) pattern(256, name.hashCode() + 1) else null,
                captureDate = captureDate,
                width = 3008,
                height = 2000,
            )

        /** A NEF as the D70 may report it: format 0x3000 (Undefined), recognisable by its extension. */
        public fun nef(name: String, captureDate: String, size: Int = 6_000): FakeObject = FakeObject(
            filename = name,
            format = Ptp.OFC_UNDEFINED,
            data = pattern(size, name.hashCode()),
            thumb = pattern(256, name.hashCode() + 1),
            captureDate = captureDate,
            width = 3008,
            height = 2000,
        )

        /** `20260101T120000` plus [seconds]. */
        public fun date(seconds: Int): String {
            val s = seconds.coerceIn(0, 86_399)
            return "20260101T%02d%02d%02d".format(s / 3600, s / 60 % 60, s % 60)
        }

        /** Deterministic bytes for tests. */
        public fun pattern(size: Int, seed: Int): ByteArray = ByteArray(size) { ((it * 31 + seed) and 0xFF).toByte() }
    }
}

/**
 * The fake camera's memory card: a folder holding files, read through the PTP object operations.
 * Captures add files made by [shotFactory]. All access is synchronized, so tests may add files
 * while a session is open.
 */
public class FakeCard(
    initial: List<FakeObject> = emptyList(),
    /**
     * Makes the file a capture writes. It gets the new file's number (files on the card + 1)
     * and returns the object; the default is a small JPEG named `DSC_nnnn.JPG`.
     */
    public var shotFactory: (number: Int) -> FakeObject = { n -> FakeObject.jpeg("DSC_%04d.JPG".format(n), FakeObject.date(3600 + n)) },
) {
    /** Advertises GetObjectHandles, GetObjectInfo and GetObject. */
    @Volatile public var objectOps: Boolean = true

    /** Advertises GetPartialObject (0x101B). */
    @Volatile public var partialObjects: Boolean = true

    /** Advertises GetThumb (0x100A). */
    @Volatile public var thumbnails: Boolean = true

    private val objects = LinkedHashMap<Long, FakeObject>()
    private val parents = HashMap<Long, Long>()
    private var nextPreloaded = PRELOADED_BASE

    init {
        objects[FOLDER] = FakeObject.folder("100NCD70")
        initial.forEach(::add)
    }

    /** Adds a file to the folder and returns its handle. */
    @Synchronized
    public fun add(obj: FakeObject): Long = add(nextPreloaded++, obj)

    /** Adds a file under a given [handle] (captures use `0x10000 + shot`). */
    @Synchronized
    public fun add(handle: Long, obj: FakeObject): Long {
        objects[handle] = obj
        parents[handle] = FOLDER
        return handle
    }

    /** Removes an object, as if deleted on the camera. */
    @Synchronized
    public fun remove(handle: Long) {
        objects.remove(handle)
    }

    /** Files (not folders) on the card. */
    @get:Synchronized
    public val fileCount: Int get() = objects.values.count { it.format != Ptp.OFC_ASSOCIATION }

    @Synchronized
    internal fun handles(format: Int): List<Long> =
        objects.filter { format == 0 || it.value.format == format }.keys.toList()

    @Synchronized
    internal operator fun get(handle: Long): FakeObject? = objects[handle]

    @Synchronized
    internal fun info(handle: Long, storageId: Long): ObjectInfo? {
        val obj = objects[handle] ?: return null
        return obj.info(storageId, parents[handle] ?: 0, sequence = 0)
    }

    public companion object {
        /** The DCIM folder's handle. */
        public const val FOLDER: Long = 0x0000_0100L

        /** Handles given to files added with [add] (captures use `0x10000 + shot`). */
        public const val PRELOADED_BASE: Long = 0x0000_1001L
    }
}
