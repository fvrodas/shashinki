package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.PtpException
import dev.shashinki.ptp.PtpResponseException

/** Why an exposure setting couldn't be read, matched or changed. */
public sealed class ExposureException(message: String, cause: Throwable? = null) : PtpException(message, cause) {
    public abstract val kind: Kind

    /** The body has no property for this setting. */
    public class NotSupported(override val kind: Kind) : ExposureException("$kind is not supported by this camera")

    /** The setting can't change now (read-only property). Mode-dial locks are reported by [Setting.lock]. */
    public class Locked(override val kind: Kind, public val lock: Lock) :
        ExposureException("$kind is locked: ${lock.describe()}")

    /** The value is not in the list the camera offers. */
    public class NotOffered(override val kind: Kind, public val value: Long, public val offered: List<Long>) :
        ExposureException("$kind value $value is not offered by the camera")

    /**
     * The camera refused the change (0xA004 InvalidStatus or 0x200F AccessDenied): usually the
     * mode dial, or for aperture a lens ring that isn't locked at its minimum aperture.
     */
    public class Refused(override val kind: Kind, cause: PtpResponseException) :
        ExposureException("$kind: camera refused the change (mode dial / aperture ring)", cause) {
        public val code: Int get() = (cause as PtpResponseException).code
    }

    /** No offered value is close to the requested text. [offered] lists them, formatted. */
    public class NoMatch(override val kind: Kind, public val text: String, public val offered: List<String>) :
        ExposureException("$kind \"$text\": no matching value; camera offers ${offered.joinToString()}")

    /** The text isn't a value of this kind. */
    public class Unparseable(override val kind: Kind, public val text: String) :
        ExposureException("$kind: cannot parse \"$text\"")
}

/** Why a capture failed. */
public sealed class CaptureException(message: String, cause: Throwable? = null) : PtpException(message, cause) {
    /** The memory card is full (response 0x200C or event 0x400A). Fatal. */
    public class StoreFull(cause: Throwable? = null) : CaptureException("memory card is full", cause)

    /** No card, or the card isn't ready (0x2013). Fatal. */
    public class NoCard(cause: Throwable? = null) : CaptureException("no memory card (or card not ready)", cause)

    /** The body offers no remote capture operation. Fatal. */
    public class NoCapture : CaptureException("camera does not support remote capture")

    /** AF didn't lock (0xA002). Not fatal. */
    public class OutOfFocus(cause: Throwable? = null) : CaptureException("could not focus (AF did not lock)", cause)
}

/** Stops an interval run after [failures] non-fatal errors in a row; [cause] is the last one. */
public class TooManyFailuresException(public val failures: Int, cause: Throwable?) :
    Exception("$failures shots failed in a row; last: ${cause?.message}", cause)
