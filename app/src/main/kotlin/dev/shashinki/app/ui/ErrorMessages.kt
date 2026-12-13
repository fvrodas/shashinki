package dev.shashinki.app.ui

import dev.shashinki.app.R
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpProtocolException
import dev.shashinki.ptp.PtpResponseException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.android.ConnectException
import dev.shashinki.ptp.nikon.CaptureException
import dev.shashinki.app.data.develop.ExportException
import dev.shashinki.app.data.develop.RawException
import dev.shashinki.ptp.nikon.CardException
import dev.shashinki.ptp.nikon.ExposureException
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Lock
import dev.shashinki.ptp.nikon.TooManyFailuresException

/** The user-facing message for an error (plan §9.3). */
fun describeError(error: Throwable): UiText = when (error) {
    is CaptureException.StoreFull -> UiText(R.string.error_store_full)
    is CaptureException.NoCard -> UiText(R.string.error_no_card)
    is CaptureException.OutOfFocus -> UiText(R.string.error_out_of_focus)
    is CaptureException.NoCapture -> UiText(R.string.error_no_capture)
    is CardException.NoCard -> UiText(R.string.error_no_card)
    is CardException.NotSupported -> UiText(R.string.error_card_not_supported)
    is CardException.ObjectGone -> UiText(R.string.error_object_gone)
    is RawException -> UiText(R.string.error_nef_preview)
    is ExportException.OutOfMemory -> UiText(R.string.error_export_memory)
    is ExportException.NoSpace -> UiText(R.string.error_export_space)
    is ExportException.PermissionDenied -> UiText(R.string.error_export_permission)
    is ExportException.WriteFailed -> UiText(R.string.error_export_failed)
    is ExposureException.Locked -> describeLock(error.lock)
    is ExposureException.Refused -> UiText(R.string.error_refused)
    is ExposureException.NotOffered -> UiText(R.string.error_not_offered, kindName(error.kind))
    is ExposureException.NotSupported -> UiText(R.string.error_not_supported, kindName(error.kind))
    is ExposureException.NoMatch -> UiText(R.string.error_not_offered, kindName(error.kind))
    is ExposureException.Unparseable -> UiText(R.string.error_not_offered, kindName(error.kind))
    is ConnectException.MassStorageMode -> UiText(R.string.error_mass_storage)
    is ConnectException.NoPermission -> UiText(R.string.error_no_permission)
    is ConnectException.ClaimFailed -> UiText(R.string.error_claim_failed)
    is ConnectException.NoPtpInterface -> UiText(R.string.error_no_ptp)
    is ConnectException.OpenFailed -> UiText(R.string.error_open_failed)
    is PtpTransportException -> UiText(R.string.error_disconnected)
    is PtpProtocolException -> UiText(R.string.error_protocol)
    is PtpResponseException -> UiText(R.string.error_response, Ptp.responseName(error.code))
    is TooManyFailuresException -> UiText.plural(R.plurals.error_too_many_failures, error.failures, error.failures)
    else -> UiText(R.string.error_generic, error.message ?: error.javaClass.simpleName)
}

/** Why a setting is locked. */
fun describeLock(lock: Lock): UiText = when (lock) {
    Lock.ReadOnly -> UiText(R.string.lock_read_only)
    Lock.Unreadable -> UiText(R.string.lock_unreadable)
    is Lock.ModeDial -> UiText(
        R.string.lock_mode_dial,
        ExposureMode.shortName(lock.mode),
        UiText(
            when (lock.kind) {
                Kind.APERTURE -> R.string.lock_use_a_m
                Kind.SHUTTER -> R.string.lock_use_s_m
                Kind.ISO -> R.string.lock_use_psam
            },
        ),
    )
}

fun kindName(kind: Kind): UiText = UiText(
    when (kind) {
        Kind.APERTURE -> R.string.kind_aperture
        Kind.SHUTTER -> R.string.kind_shutter
        Kind.ISO -> R.string.kind_iso
    },
)
