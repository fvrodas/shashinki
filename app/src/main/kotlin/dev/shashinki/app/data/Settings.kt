package dev.shashinki.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.shashinki.app.data.develop.DateStamp
import dev.shashinki.app.data.develop.StampFormat
import dev.shashinki.app.data.develop.StampPosition
import dev.shashinki.app.ui.shoot.legacyToClockDigits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The text of the three interval fields; also the saved default plan. [every] and [delay] are
 * minutes:seconds digits filled from the right (`30` = 0:30, `1500` = 15:00).
 */
data class PlanFields(val every: String = "10", val count: String = "10", val delay: String = "0")

/** How the Develop tab develops NEFs. */
enum class DevelopMethod {
    /** The full-size JPEG preview inside the NEF (stage A, D47): fast, the camera's own rendering. */
    PREVIEW,

    /** The raw sensor data (stage B, D48): the whole NEF is downloaded and decoded; adds exposure, warmth, highlights. */
    RAW,
}

/** Which single shots open in the Dark Room's LUT picker as soon as they are on the card. Interval shots never do. */
enum class OpenAfterShot {
    OFF,

    /** Shots taken with the app's shutter button. */
    APP,

    /** Also shots taken with the camera body's shutter button (D49). */
    APP_AND_CAMERA,
}

data class Settings(
    /** Keep the display on while the Shoot screen is visible. */
    val keepScreenOn: Boolean = true,
    /** A short vibration after every shot. */
    val vibrateOnShot: Boolean = false,
    /** The plan last started; the default for the next run. */
    val lastPlan: PlanFields = PlanFields(),
    /** How NEFs are developed. */
    val developMethod: DevelopMethod = DevelopMethod.PREVIEW,
    /** The capture date printed on developed photos. */
    val dateStamp: DateStamp = DateStamp(),
    /** Open each new single shot in the LUT picker, for a quick export. */
    val openAfterShot: OpenAfterShot = OpenAfterShot.OFF,
)

interface SettingsStore {
    val settings: StateFlow<Settings>

    suspend fun setKeepScreenOn(on: Boolean)

    suspend fun setVibrateOnShot(on: Boolean)

    suspend fun saveLastPlan(plan: PlanFields)

    suspend fun setDevelopMethod(method: DevelopMethod)

    suspend fun setDateStamp(stamp: DateStamp)

    suspend fun setOpenAfterShot(value: OpenAfterShot)
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Singleton
class DataStoreSettings @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope scope: CoroutineScope,
) : SettingsStore {
    private val store = context.settingsDataStore

    override val settings: StateFlow<Settings> = store.data
        .map { p ->
            val defaults = Settings()
            Settings(
                keepScreenOn = p[KEEP_SCREEN_ON] ?: defaults.keepScreenOn,
                vibrateOnShot = p[VIBRATE] ?: defaults.vibrateOnShot,
                lastPlan = PlanFields(
                    // Plans saved before the MM:SS fields were free text (`130` meant 130 s): convert those once.
                    every = p[PLAN_EVERY_CLOCK] ?: p[PLAN_EVERY]?.let(::legacyToClockDigits) ?: defaults.lastPlan.every,
                    count = p[PLAN_COUNT] ?: defaults.lastPlan.count,
                    delay = p[PLAN_DELAY_CLOCK] ?: p[PLAN_DELAY]?.let(::legacyToClockDigits) ?: defaults.lastPlan.delay,
                ),
                developMethod = p[DEVELOP_METHOD]?.let { name -> DevelopMethod.entries.firstOrNull { it.name == name } } ?: defaults.developMethod,
                dateStamp = DateStamp(
                    enabled = p[STAMP_ON] ?: defaults.dateStamp.enabled,
                    position = p[STAMP_POSITION]?.let { n -> StampPosition.entries.firstOrNull { it.name == n } } ?: defaults.dateStamp.position,
                    format = p[STAMP_FORMAT]?.let(StampFormat::named) ?: defaults.dateStamp.format,
                ),
                openAfterShot = p[OPEN_AFTER_SHOT]?.let { n -> OpenAfterShot.entries.firstOrNull { it.name == n } } ?: defaults.openAfterShot,
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, Settings())

    override suspend fun setKeepScreenOn(on: Boolean) {
        store.edit { it[KEEP_SCREEN_ON] = on }
    }

    override suspend fun setVibrateOnShot(on: Boolean) {
        store.edit { it[VIBRATE] = on }
    }

    override suspend fun saveLastPlan(plan: PlanFields) {
        store.edit {
            it[PLAN_EVERY_CLOCK] = plan.every
            it[PLAN_COUNT] = plan.count
            it[PLAN_DELAY_CLOCK] = plan.delay
        }
    }

    override suspend fun setDevelopMethod(method: DevelopMethod) {
        store.edit { it[DEVELOP_METHOD] = method.name }
    }

    override suspend fun setDateStamp(stamp: DateStamp) {
        store.edit {
            it[STAMP_ON] = stamp.enabled
            it[STAMP_POSITION] = stamp.position.name
            it[STAMP_FORMAT] = stamp.format.name
        }
    }

    override suspend fun setOpenAfterShot(value: OpenAfterShot) {
        store.edit { it[OPEN_AFTER_SHOT] = value.name }
    }

    private companion object {
        val OPEN_AFTER_SHOT = stringPreferencesKey("open_after_shot")
        val STAMP_ON = booleanPreferencesKey("date_stamp")
        val STAMP_POSITION = stringPreferencesKey("date_stamp_position")
        val STAMP_FORMAT = stringPreferencesKey("date_stamp_format")
        val DEVELOP_METHOD = stringPreferencesKey("develop_method")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val VIBRATE = booleanPreferencesKey("vibrate_on_shot")
        val PLAN_EVERY = stringPreferencesKey("plan_every")
        val PLAN_COUNT = stringPreferencesKey("plan_count")
        val PLAN_DELAY = stringPreferencesKey("plan_delay")
        val PLAN_EVERY_CLOCK = stringPreferencesKey("plan_every_mmss")
        val PLAN_DELAY_CLOCK = stringPreferencesKey("plan_delay_mmss")
    }
}
