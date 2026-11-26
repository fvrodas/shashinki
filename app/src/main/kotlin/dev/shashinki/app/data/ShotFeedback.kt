package dev.shashinki.app.data

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Feedback after each shot (single or interval). */
fun interface ShotFeedback {
    fun onShot()
}

/** Vibrates briefly when the "vibrate on each shot" setting is on. */
@Singleton
class VibratingShotFeedback @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsStore,
) : ShotFeedback {
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
    }

    override fun onShot() {
        if (!settings.settings.value.vibrateOnShot) return
        vibrator?.takeIf { it.hasVibrator() }?.vibrate(VibrationEffect.createOneShot(PULSE_MS, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private companion object {
        const val PULSE_MS = 40L
    }
}
