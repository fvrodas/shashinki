package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.ObjectInfo
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpException

/** How [NikonCamera.download] reads an object, chosen once from DeviceInfo at open. */
public enum class DownloadMethod {
    /** GetPartialObject (0x101B) in chunks: other transactions can run between them. */
    PARTIAL,

    /** One GetObject (0x1009): holds the session for the whole transfer. */
    WHOLE,

    /** The body can't send objects. */
    NONE,
}

/** What an object on the card is, as far as developing it goes. */
public enum class ObjectKind {
    /** A JPEG the phone can decode. */
    JPEG,

    /** A raw file (NEF/NRW), which the phone can't decode. */
    RAW,

    /** Anything else (e.g. a movie or a sidecar file). */
    OTHER;

    public companion object {
        private val JPEG_EXT = setOf("jpg", "jpeg")
        private val RAW_EXT = setOf("nef", "nrw")

        /**
         * Classifies an object by format code and file extension. Both are needed: bodies may
         * report a NEF as 0x3000 (Undefined) or a vendor code, so the extension is the tie-breaker.
         */
        public fun of(info: ObjectInfo): ObjectKind {
            val ext = info.filename.substringAfterLast('.', "").lowercase()
            return when {
                info.format == Ptp.OFC_EXIF_JPEG || info.format == Ptp.OFC_JFIF || ext in JPEG_EXT -> JPEG
                ext in RAW_EXT -> RAW
                else -> OTHER
            }
        }
    }
}

/** A file on the camera's card. */
public data class CardObject(
    /** The PTP object handle; valid for this session. */
    val handle: Long,
    val info: ObjectInfo,
    val kind: ObjectKind = ObjectKind.of(info),
) {
    val filename: String get() = info.filename

    /** Size in bytes. */
    val size: Long get() = info.compressedSize
}

/** A piece of an object being downloaded. [bytes] belong at [offset]; the object has [total] bytes. */
public class DownloadChunk(
    public val offset: Long,
    public val bytes: ByteArray,
    public val total: Long,
) {
    /** Bytes received so far, including this chunk. */
    public val received: Long get() = offset + bytes.size

    override fun toString(): String = "DownloadChunk(offset=$offset, ${bytes.size} B, total=$total)"
}

/** Why the card couldn't be read. */
public sealed class CardException(message: String, cause: Throwable? = null) : PtpException(message, cause) {
    /** The body doesn't offer the object operations needed. */
    public class NotSupported(cause: Throwable? = null) : CardException("camera cannot list or send pictures", cause)

    /** The object no longer exists (0x2009 InvalidObjectHandle), e.g. deleted on the camera. */
    public class ObjectGone(public val handle: Long, cause: Throwable? = null) :
        CardException("object 0x%08X is gone".format(handle), cause)

    /** No card in the camera, or the card isn't ready (0x2013). */
    public class NoCard(cause: Throwable? = null) : CardException("no memory card (or card not ready)", cause)
}
