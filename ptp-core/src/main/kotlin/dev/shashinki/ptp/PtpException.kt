package dev.shashinki.ptp

/**
 * Base class of every error raised by the PTP layer and the camera logic built on it.
 *
 * Errors are typed so callers can react without parsing messages: the intervalometer classifies
 * them as fatal or not, and the app maps them to localized text. Messages are for logs only.
 */
public abstract class PtpException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The USB link failed: an I/O error, a closed connection, or the device was detached. */
public open class PtpTransportException(message: String, cause: Throwable? = null) :
    PtpException(message, cause)

/** A read or write did not complete in time. */
public class PtpTimeoutException(message: String, cause: Throwable? = null) :
    PtpTransportException(message, cause)

/** The device sent bytes that are not a valid container or dataset. */
public class PtpProtocolException(message: String) : PtpException(message)

/** The device answered an operation with a response code other than OK. */
public class PtpResponseException(
    /** Operation code that failed. */
    public val op: Int,
    /** Response code returned by the device. */
    public val code: Int,
) : PtpException("op ${op.hex()} failed: ${Ptp.responseName(code)}")

/** Formats a 16-bit code as `0x1234`. */
internal fun Int.hex(): String = "0x%04X".format(this)
