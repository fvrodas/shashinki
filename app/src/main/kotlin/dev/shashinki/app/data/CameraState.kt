package dev.shashinki.app.data

import dev.shashinki.ptp.nikon.CaptureMethod
import dev.shashinki.ptp.nikon.CompletionMethod
import dev.shashinki.ptp.nikon.Exposure

/** What the app knows about the camera connection. */
sealed interface CameraState {
    /** Nothing plugged in. */
    data object NoCamera : CameraState

    /** The connected camera was unplugged (or switched off). Reconnects when it comes back. */
    data object Lost : CameraState

    /** A camera is attached but the user hasn't granted USB access yet. */
    data class NeedsPermission(val camera: AttachedCamera, val denied: Boolean = false) : CameraState

    /** A camera is attached and accessible but not connected (after a manual disconnect). */
    data class Available(val camera: AttachedCamera) : CameraState

    /** A camera is attached in USB Mass Storage mode. */
    data class MassStorage(val camera: AttachedCamera) : CameraState

    data class Connecting(val name: String) : CameraState

    data class Connected(
        val info: CameraInfo,
        /** `null` until the first read completes. */
        val exposure: Exposure?,
        /** A single shot is in progress. */
        val busy: Boolean = false,
        /** Pictures that still fit on the card, or `null` if the camera doesn't say (or hasn't yet). */
        val framesLeft: Long? = null,
    ) : CameraState

    /** Opening or talking to the camera failed. [camera] is the device to retry, if any. */
    data class Failed(val error: Throwable, val camera: AttachedCamera?) : CameraState
}

data class CameraInfo(
    val model: String,
    /** The body is on the verified list (the D70). */
    val verified: Boolean,
    /** Emulated camera (demo mode). */
    val demo: Boolean,
    val captureMethod: CaptureMethod,
    val completionMethod: CompletionMethod,
)
