package dev.shashinki.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

/** The user's saved presets, newest first. Built-ins are not stored. */
interface PresetStore {
    val presets: StateFlow<List<Preset>>

    /** Adds [preset] at the top of the list. */
    suspend fun add(preset: Preset)

    suspend fun delete(id: String)
}

private val Context.presetDataStore: DataStore<Preferences> by preferencesDataStore(name = "presets")

/** Saved presets as one JSON string in a Preferences DataStore (D35). */
@Singleton
class DataStorePresets @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope scope: CoroutineScope,
) : PresetStore {
    private val store = context.presetDataStore

    override val presets: StateFlow<List<Preset>> = store.data
        .map { PresetCodec.decode(it[PRESETS]) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override suspend fun add(preset: Preset) {
        store.edit { it[PRESETS] = PresetCodec.encode(listOf(preset) + PresetCodec.decode(it[PRESETS])) }
    }

    override suspend fun delete(id: String) {
        store.edit { p -> p[PRESETS] = PresetCodec.encode(PresetCodec.decode(p[PRESETS]).filterNot { it.id == id }) }
    }

    private companion object {
        val PRESETS = stringPreferencesKey("presets_v1")
    }
}

/** JSON for the saved list. Unreadable data decodes to an empty list rather than crashing. */
object PresetCodec {
    fun encode(presets: List<Preset>): String = JSONArray().apply {
        presets.forEach { p ->
            put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    p.exposure?.let { e ->
                        put(
                            "expo",
                            JSONObject().apply {
                                e.aperture?.let { put("ap", it) }
                                e.shutter?.let { put("ss", it) }
                                e.iso?.let { put("iso", it) }
                            },
                        )
                    }
                    p.interval?.let { iv ->
                        put("iv", JSONObject().put("everyMs", iv.every.inWholeMilliseconds).put("count", iv.count))
                    }
                },
            )
        }
    }.toString()

    fun decode(json: String?): List<Preset> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::preset) }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    private fun preset(o: JSONObject): Preset? {
        val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        val name = o.optString("name").takeIf { it.isNotEmpty() } ?: return null
        val exposure = o.optJSONObject("expo")?.let { e ->
            PresetExposure(e.optStringOrNull("ap"), e.optStringOrNull("ss"), e.optStringOrNull("iso"))
        }
        val interval = o.optJSONObject("iv")?.let { iv ->
            val every = iv.optLong("everyMs", -1).takeIf { it > 0 } ?: return@let null
            val count = iv.optInt("count", -1).takeIf { it > 0 } ?: return@let null
            PresetInterval(every.milliseconds, count)
        }
        if (exposure == null && interval == null) return null
        return Preset(id, name, exposure, interval)
    }

    private fun JSONObject.optStringOrNull(key: String): String? = if (has(key)) optString(key).takeIf { it.isNotEmpty() } else null
}
