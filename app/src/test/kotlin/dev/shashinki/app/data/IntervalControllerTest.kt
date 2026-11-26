package dev.shashinki.app.data

import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.CaptureException
import dev.shashinki.ptp.nikon.IntervalPlan
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Nikon
import dev.shashinki.ptp.nikon.PlanProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class IntervalControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val link = FakeCameraLink()
    private val fake = link.plug()
    private val repo = CameraRepository(link, testCameraConfig, scope)
    private var feedbacks = 0
    private val journal = ShotJournal { 0L }
    private val controller = IntervalController(repo, MonotonicClock.System, { feedbacks++ }, journal)

    @After
    fun tearDown() = scope.cancel()

    private fun connected() = runBlocking {
        withTimeout(5_000) { repo.state.first { it is CameraState.Connected && it.exposure != null } }
    }

    @Test
    fun runTakesEveryShotAndPublishesProgress() = runBlocking<Unit> {
        connected()
        val summary = controller.run(IntervalPlan(every = 30.milliseconds, count = 3))
        assertEquals(3, summary.taken)
        assertEquals(3, fake.shots)
        assertEquals(3, feedbacks)
        val p = controller.progress.value
        assertFalse(p.running)
        assertEquals(listOf(3, 2, 1), p.log.map { it.n })
        assertTrue(p.log.all { it.status == ShotStatus.OK })
        assertEquals(summary, p.summary)
        assertEquals(listOf(3, 2, 1), journal.entries.value.map { it.index })
        assertTrue(journal.entries.value.all { it.source == ShotSource.INTERVAL })
    }

    @Test
    fun stopFinishesGracefully() = runBlocking<Unit> {
        connected()
        val run = scope.async { controller.run(IntervalPlan(every = 10.seconds, count = 5)) }
        withTimeout(5_000) { controller.progress.first { it.taken == 1 } }
        controller.stop()
        val summary = withTimeout(5_000) { run.await() }
        assertTrue(summary.cancelled)
        assertEquals(1, summary.taken)
    }

    @Test
    fun fatalErrorsEndTheRun() = runBlocking<Unit> {
        connected()
        fake.failCaptures += Ptp.RC_STORE_FULL
        val summary = controller.run(IntervalPlan(every = 30.milliseconds, count = 5))
        assertIs<CaptureException.StoreFull>(summary.error)
        assertEquals(ShotStatus.FAILED, controller.progress.value.log.single().status)
    }

    @Test
    fun unpluggingDuringAWaitEndsTheRunAsDisconnected() = runBlocking<Unit> {
        connected()
        val run = scope.async { controller.run(IntervalPlan(every = 10.seconds, count = 5)) }
        withTimeout(5_000) { controller.progress.first { it.taken == 1 } }
        link.unplug()
        val summary = withTimeout(5_000) { run.await() }
        assertIs<PtpTransportException>(summary.error)
        assertFalse(summary.cancelled)
    }

    @Test
    fun exposureCanChangeDuringARun() = runBlocking<Unit> {
        connected()
        val run = scope.async { controller.run(IntervalPlan(every = 300.milliseconds, count = 3)) }
        withTimeout(5_000) { controller.progress.first { it.taken == 1 } }
        repo.setExposure(Kind.ISO, 800)
        assertEquals(3, withTimeout(5_000) { run.await() }.taken)
        assertEquals(800L, fake.iso)
    }

    @Test
    fun onlyOneRunAtATime() = runBlocking<Unit> {
        connected()
        val run = scope.async { controller.run(IntervalPlan(every = 10.seconds, count = 2)) }
        withTimeout(5_000) { controller.progress.first { it.running } }
        assertFailsWith<IllegalStateException> { controller.run(IntervalPlan(every = 1.seconds, count = 1)) }
        controller.stop()
        run.await()
    }

    @Test
    fun validationUsesTheCameraShutter() {
        connected()
        assertNull(controller.validate(IntervalPlan(every = 2.seconds, count = 3)))
        fake.shutter = Nikon.SHUTTER_BULB
        runBlocking { repo.refreshExposure() }
        assertEquals(PlanProblem.Bulb, controller.validate(IntervalPlan(every = 2.seconds, count = 3)))
    }
}
