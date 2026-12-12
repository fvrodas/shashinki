package dev.shashinki.app.ui.shoot

import androidx.lifecycle.viewModelScope
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.FakeCameraLink
import dev.shashinki.app.data.IntervalController
import dev.shashinki.app.data.PlanFields
import dev.shashinki.app.data.Preset
import dev.shashinki.app.data.PresetExposure
import dev.shashinki.app.data.PresetInterval
import dev.shashinki.app.data.PresetStore
import dev.shashinki.app.data.Resolution
import dev.shashinki.app.data.ShotFeedback
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.nikon.Kind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private class MemoryPresets : PresetStore {
    override val presets = MutableStateFlow<List<Preset>>(emptyList())

    override suspend fun add(preset: Preset) = presets.update { listOf(preset) + it }

    override suspend fun delete(id: String) = presets.update { list -> list.filterNot { it.id == id } }
}

@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class PresetsViewModelTest {
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val link = FakeCameraLink()
    private val fake = link.plug()
    private val store = MemoryPresets()
    private lateinit var vm: PresetsViewModel
    private lateinit var repo: CameraRepository

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(main)
        repo = CameraRepository(link, testCameraConfig, scope)
        withTimeout(5_000) { repo.state.first { it is CameraState.Connected && it.exposure != null } }
        val controller = IntervalController(repo, MonotonicClock.System, ShotFeedback { })
        vm = PresetsViewModel(store, repo, controller)
        scope.launch { vm.state.collect {} } // keep the WhileSubscribed state hot
        onMain { vm.setPlanFields(PlanFields(every = "5", count = "10", delay = "0")) }
        withTimeout(5_000) { vm.state.first { it.exposureLine != null && it.interval != null } }
        Unit
    }

    @After
    fun tearDown() {
        scope.cancel()
        vm.viewModelScope.cancel()
        runBlocking { withContext(main) {} }
        var reset = false
        repeat(50) {
            if (!reset) {
                try {
                    Dispatchers.resetMain()
                    reset = true
                } catch (_: IllegalStateException) {
                    Thread.sleep(20)
                }
            }
        }
        main.close()
    }

    private fun <T> onMain(block: () -> T): T = runBlocking { withContext(main) { block() } }

    @Test
    fun builtInsTheCameraCantUseAreHidden() {
        val ids = vm.state.value.builtIn.map { it.preset.id }
        assertEquals(listOf("b-trails", "b-day", "b-sunset", "b-city", "b-daylight"), ids) // no 25" on the demo body
    }

    @Test
    fun saveValidatesLikeTheDesign() = runBlocking<Unit> {
        assertEquals(SaveProblem.NameMissing, onMain { vm.save("  ", true, true) })
        assertEquals(SaveProblem.NameTaken, onMain { vm.save("milky way", true, true) })
        assertEquals(SaveProblem.NothingIncluded, onMain { vm.save("Mine", false, false) })
        onMain { vm.setPlanFields(PlanFields(every = "x", count = "10", delay = "0")) }
        withTimeout(5_000) { vm.state.first { it.interval == null } }
        assertEquals(SaveProblem.IntervalInvalid, onMain { vm.save("Mine", true, true) })
        assertNull(onMain { vm.save("Mine", true, false) })
        val saved = withTimeout(5_000) { vm.messages.first() }
        assertEquals(PresetMessage.Saved("Mine"), saved)
        assertEquals(PresetExposure("f/8", "1/250", "ISO 200"), store.presets.value.single().exposure)
        assertNull(store.presets.value.single().interval)
        assertEquals(SaveProblem.NameTaken, onMain { vm.save("MINE", true, false) })
    }

    @Test
    fun savedPresetsComeFirstAndAreMarkedCurrent() = runBlocking<Unit> {
        assertNull(onMain { vm.save("Now", true, true) })
        val row = withTimeout(5_000) { vm.state.first { it.saved.isNotEmpty() } }.saved.single()
        assertEquals(PresetInterval(5.seconds, 10), row.preset.interval)
        assertTrue(row.current)
        onMain { vm.delete(row.preset.id) }
        withTimeout(5_000) { vm.state.first { it.saved.isEmpty() } }
    }

    @Test
    fun applyReturnsOnlyChangedValues() = runBlocking<Unit> {
        val a = assertNotNull(onMain { vm.apply("b-trails") })
        assertEquals(mapOf(Kind.APERTURE to 560L, Kind.SHUTTER to 300000L, Kind.ISO to 400L), a.raws)
        assertEquals(PresetInterval(32.seconds, 240), a.interval)
        assertEquals(PresetMessage.Applied("Star trails"), withTimeout(5_000) { vm.messages.first() })

        val day = assertNotNull(onMain { vm.apply("b-day") })
        assertEquals(emptyMap(), day.raws) // the demo camera already sits at f/8 1/250 ISO 200
    }

    @Test
    fun savedPresetsTheCameraCantUseStayListedButDisabled() = runBlocking<Unit> {
        store.add(Preset("u1", "Fast lens", PresetExposure(aperture = "f/1.4")))
        val row = withTimeout(5_000) { vm.state.first { it.saved.isNotEmpty() } }.saved.single()
        assertEquals(Resolution.Unsupported(Kind.APERTURE, "f/1.4"), row.resolution)
        assertNull(onMain { vm.apply("u1") })
    }

    @Test
    fun theModeDialBlocksExposurePresets() = runBlocking<Unit> {
        fake.mode = dev.shashinki.ptp.nikon.ExposureMode.APERTURE
        repo.refreshExposure()
        val state = withTimeout(5_000) { vm.state.first { s -> s.builtIn.any { it.resolution is Resolution.Locked } } }
        assertIs<Resolution.Locked>(state.builtIn.first { it.preset.id == "b-day" }.resolution)
        assertNull(onMain { vm.apply("b-day") })
    }
}
