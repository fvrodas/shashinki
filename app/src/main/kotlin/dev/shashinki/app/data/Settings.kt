package dev.shashinki.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/** The text of the three interval fields; also the saved default plan. */
data class PlanFields(val every: String = "10", val count: String = "10", val delay: String = "0")

data class Settings(
    /** Keep the display on while the Shoot screen is visible. */
    val keepScreenOn: Boolean = true,
    /** A short vibration after every shot. */
    val vibrateOnShot: Boolean = false,
    /** The plan last started; the default for the next run. */
    val lastPlan: PlanFields = PlanFields(),
)

interface SettingsStore {
    val settings: StateFlow<Settings>

    suspend fun setKeepScreenOn(on: Boolean)

    suspend fun setVibrateOnShot(on: Boolean)

    suspend fun saveLastPlan(plan: PlanFields)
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
                    every = p[PLAN_EVERY] ?: defaults.lastPlan.every,
                    count = p[PLAN_COUNT] ?: defaults.lastPlan.count,
                    delay = p[PLAN_DELAY] ?: defaults.lastPlan.delay,
                ),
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
            it[PLAN_EVERY] = plan.every
            it[PLAN_COUNT] = plan.count
            it[PLAN_DELAY] = plan.delay
        }
    }

    private companion object {
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val VIBRATE = booleanPreferencesKey("vibrate_on_shot")
        val PLAN_EVERY = stringPreferencesKey("plan_every")
        val PLAN_COUNT = stringPreferencesKey("plan_count")
        val PLAN_DELAY = stringPreferencesKey("plan_delay")
    }
}
