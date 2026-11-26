package dev.shashinki.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.shashinki.app.R
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Lock

/** User-facing text for an error. Completed in a later task with the full plan §9.3 map. */
@Composable
fun errorMessage(error: Throwable): String = stringResource(R.string.error_generic, error.message ?: error.javaClass.simpleName)

/** A non-composable error formatter, for callbacks such as snackbars. */
@Composable
fun errorText(): (Throwable) -> String {
    val generic = stringResource(R.string.error_generic, "%s")
    return { e -> generic.replace("%s", e.message ?: e.javaClass.simpleName) }
}

/** Why a setting is locked, in the user's language. */
@Composable
fun lockMessage(lock: Lock): String = when (lock) {
    Lock.ReadOnly -> stringResource(R.string.lock_read_only)
    Lock.Unreadable -> stringResource(R.string.lock_unreadable)
    is Lock.ModeDial -> stringResource(
        R.string.lock_mode_dial,
        ExposureMode.shortName(lock.mode),
        stringResource(
            when (lock.kind) {
                Kind.APERTURE -> R.string.lock_use_a_m
                Kind.SHUTTER -> R.string.lock_use_s_m
                Kind.ISO -> R.string.lock_use_psam
            },
        ),
    )
}
