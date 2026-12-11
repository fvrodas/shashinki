package dev.shashinki.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
class DataStorePresetsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun codecRoundTripsAndSkipsBadData() {
        val presets = listOf(
            Preset("a", "Orion 85mm", PresetExposure("f/2.8", "10\"", "ISO 1600"), PresetInterval(12.5.seconds, 300)),
            Preset("b", "ISO only", PresetExposure(iso = "ISO 400")),
            Preset("c", "Every 2 min", interval = PresetInterval(120.seconds, 30)),
        )
        assertEquals(presets, PresetCodec.decode(PresetCodec.encode(presets)))
        assertEquals(emptyList(), PresetCodec.decode("not json"))
        assertEquals(emptyList(), PresetCodec.decode(null))
        // Entries without a name, or with nothing to apply, are dropped.
        assertEquals(1, PresetCodec.decode("""[{"id":"x"},{"id":"y","name":"Y"},{"id":"z","name":"Z","iv":{"everyMs":500,"count":2}}]""").size)
        assertEquals(500.milliseconds, PresetCodec.decode("""[{"id":"z","name":"Z","iv":{"everyMs":500,"count":2}}]""").single().interval?.every)
    }

    @Test
    fun presetsAreAddedNewestFirstAndDeleted() = runBlocking<Unit> {
        val store = DataStorePresets(ApplicationProvider.getApplicationContext<Context>(), scope)
        store.add(Preset("1", "First", interval = PresetInterval(5.seconds, 10)))
        store.add(Preset("2", "Second", PresetExposure("f/8", "1/250", "ISO 200")))
        val both = withTimeout(5_000) { store.presets.first { it.size == 2 } }
        assertEquals(listOf("2", "1"), both.map { it.id })
        store.delete("2")
        val one = withTimeout(5_000) { store.presets.first { it.size == 1 } }
        assertEquals("First", one.single().name)
    }
}
