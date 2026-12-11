package dev.shashinki.app.ui.shoot

import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.FakeCameraLink
import dev.shashinki.app.data.ShotJournal
import dev.shashinki.app.data.ShotSource
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.nikon.CaptureException
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class ShootViewModelTest {
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val link = FakeCameraLink()
    private val fake = link.plug()
    private lateinit var vm: ShootViewModel
    private var shotFeedbacks = 0
    private val journal = ShotJournal { 1_000L }

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(main)
        val repo = CameraRepository(link, testCameraConfig, scope)
        withTimeout(5_000) { repo.state.first { it is CameraState.Connected && it.exposure != null } }
        val feedback = dev.shashinki.app.data.ShotFeedback { shotFeedbacks++ }
        vm = ShootViewModel(repo, dev.shashinki.app.data.IntervalController(repo, dev.shashinki.ptp.MonotonicClock.System, feedback), feedback, journal)
        scope.launch { vm.state.collect {} } // keep the WhileSubscribed state hot
        withTimeout(5_000) { vm.state.first { it.exposure != null } }
        Unit
    }

    @After
    fun tearDown() {
        scope.cancel()
        vm.viewModelScope.cancel()
        runBlocking { kotlinx.coroutines.withContext(main) {} } // drain work queued on the main thread
        // Cancelled coroutines may still be resolving Dispatchers.Main for a moment; resetMain refuses
        // to swap it concurrently, so retry briefly instead of failing the test.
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

    private fun onMain(block: () -> Unit) = runBlocking { kotlinx.coroutines.withContext(main) { block() } }

    @Test
    fun repeatedStepsCoalesceIntoOneChange() = runBlocking<Unit> {
        onMain {
            vm.step(Kind.ISO, 1)
            vm.step(Kind.ISO, 1)
        }
        withTimeout(5_000) { vm.state.first { it.pending[Kind.ISO] == 320L } } // shown before it is applied
        withTimeout(5_000) { vm.state.first { it.pending.isEmpty() && it.exposure?.get(Kind.ISO)?.value == 320L } }
        assertEquals(320L, fake.iso)
    }

    @Test
    fun refusedApertureShowsTheRingHint() = runBlocking<Unit> {
        fake.mode = 0x8010 // the camera now refuses aperture changes
        onMain { vm.select(Kind.APERTURE, 560) }
        val message = withTimeout(5_000) { vm.messages.first() }
        assertIs<ShootMessage.Failed>(message)
        withTimeout(5_000) { vm.state.first { it.apertureHint } }
        assertEquals(ExposureMode.name(0x8010), vm.state.value.exposure?.modeText)
    }

    @Test
    fun captureReportsTheResult() = runBlocking<Unit> {
        onMain { vm.capture() }
        val ok = withTimeout(5_000) { vm.messages.first() }
        assertTrue(ok is ShootMessage.Captured && ok.result.confirmed)
        assertEquals(1, shotFeedbacks)

        fake.failCaptures += Ptp.RC_STORE_FULL
        onMain { vm.capture() }
        val failed = withTimeout(5_000) { vm.messages.first() }
        assertIs<CaptureException.StoreFull>((failed as ShootMessage.Failed).error)

        // Both attempts are in the journal, newest first.
        val entries = journal.entries.value
        assertEquals(listOf(ShotStatus.FAILED, ShotStatus.OK), entries.map { it.status })
        assertTrue(entries.all { it.source == ShotSource.SINGLE })
        assertEquals("f/8 · 1/250 · ISO 200", entries.last().exposure)
    }
}
