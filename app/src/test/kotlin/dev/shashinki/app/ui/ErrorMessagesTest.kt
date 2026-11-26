package dev.shashinki.app.ui

import dev.shashinki.app.R
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpResponseException
import dev.shashinki.ptp.PtpTimeoutException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.android.ConnectException
import dev.shashinki.ptp.nikon.CaptureException
import dev.shashinki.ptp.nikon.ExposureException
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Lock
import dev.shashinki.ptp.nikon.TooManyFailuresException
import org.junit.Test
import kotlin.test.assertEquals

class ErrorMessagesTest {
    @Test
    fun `plan errors map to their messages`() {
        val refused = ExposureException.Refused(Kind.APERTURE, PtpResponseException(Ptp.OC_SET_DEVICE_PROP_VALUE, 0xA004))
        val cases = mapOf(
            CaptureException.StoreFull() to R.string.error_store_full,
            CaptureException.NoCard() to R.string.error_no_card,
            CaptureException.OutOfFocus() to R.string.error_out_of_focus,
            refused to R.string.error_refused,
            PtpTransportException("gone") to R.string.error_disconnected,
            PtpTimeoutException("slow") to R.string.error_disconnected,
            ConnectException.MassStorageMode() to R.string.error_mass_storage,
            ConnectException.ClaimFailed() to R.string.error_claim_failed,
            TooManyFailuresException(3, null) to R.plurals.error_too_many_failures,
            IllegalStateException("x") to R.string.error_generic,
        )
        cases.forEach { (e, res) -> assertEquals(res, describeError(e).res, e.toString()) }
        assertEquals(
            UiText(R.string.error_response, "DeviceBusy"),
            describeError(PtpResponseException(Ptp.OC_INITIATE_CAPTURE, Ptp.RC_DEVICE_BUSY)),
        )
    }

    @Test
    fun `mode-dial locks name the mode and the modes to use`() {
        assertEquals(
            UiText(R.string.lock_mode_dial, "A", UiText(R.string.lock_use_s_m)),
            describeLock(Lock.ModeDial(Kind.SHUTTER, ExposureMode.APERTURE)),
        )
        assertEquals(UiText(R.string.lock_read_only), describeError(ExposureException.Locked(Kind.ISO, Lock.ReadOnly)))
    }
}
