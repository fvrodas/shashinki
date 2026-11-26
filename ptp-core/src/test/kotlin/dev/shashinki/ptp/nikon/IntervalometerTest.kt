package dev.shashinki.ptp.nikon

import app.cash.turbine.test
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpResponseException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val ok = CaptureResult(confirmed = true)

private fun TestScope.virtualClock() = MonotonicClock { testScheduler.currentTime }

private fun List<IntervalEvent>.summary() = (last() as IntervalEvent.Finished).summary

private fun List<IntervalEvent>.shots() = filterIsInstance<IntervalEvent.Shot>()

class IntervalometerTest {
    @Test
    fun `shots keep a fixed schedule with no drift`() = runTest {
        val clock = virtualClock()
        val at = mutableListOf<Long>()
        val events = runInterval(IntervalPlan(every = 10.seconds, count = 4, delay = 5.seconds), clock) {
            at += clock.nowMs()
            delay(300) // each shot takes 0.3 s
            ok
        }.toList()
        assertEquals(listOf(5_000L, 15_000, 25_000, 35_000), at)
        assertEquals(IntervalSummary(taken = 4), events.summary())
        assertEquals(listOf(15_000L, 25_000, 35_000, null), events.shots().map { it.nextAtMs })
    }

    @Test
    fun `a late shot re-anchors the schedule without a burst`() = runTest {
        val clock = virtualClock()
        val at = mutableListOf<Long>()
        val events = runInterval(IntervalPlan(every = 10.seconds, count = 4), clock) {
            at += clock.nowMs()
            if (at.size == 2) delay(25_000) // one very slow shot
            ok
        }.toList()
        assertEquals(listOf(0L, 10_000, 35_000, 45_000), at)
        assertEquals(1, events.summary().late)
        assertEquals(listOf(false, false, true, false), events.shots().map { it.late })
    }

    @Test
    fun `a fatal error stops the run at once`() = runTest {
        val events = runInterval(IntervalPlan(every = 1.seconds, count = 10), virtualClock()) {
            throw CaptureException.StoreFull()
        }.toList()
        val s = events.summary()
        assertEquals(1, s.failed)
        assertIs<CaptureException.StoreFull>(s.error)
        assertNull(events.shots().single().nextAtMs)
    }

    @Test
    fun `a transport failure is fatal`() = runTest {
        val s = runInterval(IntervalPlan(every = 1.seconds, count = 10), virtualClock()) {
            throw PtpTransportException("detached")
        }.toList().summary()
        assertIs<PtpTransportException>(s.error)
    }

    @Test
    fun `three non-fatal failures in a row stop the run`() = runTest {
        val s = runInterval(IntervalPlan(every = 1.seconds, count = 10), virtualClock()) {
            throw PtpResponseException(Ptp.OC_INITIATE_CAPTURE, Nikon.RC_OUT_OF_FOCUS)
        }.toList().summary()
        assertEquals(Intervalometer.MAX_CONSECUTIVE_FAILURES, s.failed)
        assertIs<TooManyFailuresException>(s.error)
    }

    @Test
    fun `a success resets the failure streak`() = runTest {
        var n = 0
        val s = runInterval(IntervalPlan(every = 1.seconds, count = 6), virtualClock()) {
            if (++n % 3 == 0) ok else throw CaptureException.OutOfFocus()
        }.toList().summary()
        assertEquals(IntervalSummary(taken = 2, failed = 4), s)
    }

    @Test
    fun `stop during a shot counts it and finishes cancelled`() = runTest {
        val stopper = IntervalStopper()
        var shots = 0
        val events = runInterval(IntervalPlan(every = 1.seconds, count = 10), virtualClock(), stopper) {
            if (++shots == 2) stopper.stop()
            ok
        }.toList()
        assertEquals(IntervalSummary(taken = 2, cancelled = true), events.summary())
        assertNull(events.shots().last().nextAtMs)
    }

    @Test
    fun `stop while waiting ends the run without another shot`() = runTest {
        val stopper = IntervalStopper()
        var shots = 0
        launch {
            delay(15_000)
            stopper.stop()
        }
        val events = runInterval(IntervalPlan(every = 10.seconds, count = 10), virtualClock(), stopper) {
            shots++
            ok
        }.toList()
        assertEquals(2, shots)
        assertEquals(IntervalSummary(taken = 2, cancelled = true), events.summary())
        assertEquals(15_000, testScheduler.currentTime)
    }

    @Test
    fun `events arrive in order`() = runTest {
        runInterval(IntervalPlan(every = 10.seconds, count = 2, delay = 3.seconds), virtualClock()) { ok }.test {
            assertEquals(IntervalEvent.Waiting(1, 2, 3_000), awaitItem())
            assertEquals(IntervalEvent.Shot(1, 2, 3_000, false, ok, null, 13_000), awaitItem())
            assertEquals(IntervalEvent.Waiting(2, 2, 13_000), awaitItem())
            assertEquals(IntervalEvent.Shot(2, 2, 13_000, false, ok, null, null), awaitItem())
            assertEquals(IntervalEvent.Finished(IntervalSummary(taken = 2)), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun `end to end with the fake camera`() = withCamera { cam, f ->
        val events = runInterval(IntervalPlan(every = 20.milliseconds, count = 3), MonotonicClock.System) {
            cam.capture()
        }.toList()
        assertEquals(IntervalSummary(taken = 3), events.summary())
        assertEquals(3, f.shots)
        assertTrue(events.shots().all { it.result?.confirmed == true })
    }

    @Test
    fun `plan validation`() {
        val p = IntervalPlan(every = 2.seconds, count = 5)
        assertEquals(PlanProblem.IntervalTooShort(2.5.seconds), p.validate(1.5.seconds, bulb = false))
        assertNull(p.validate(4.milliseconds, bulb = false))
        assertEquals(PlanProblem.Bulb, p.validate(Duration.ZERO, bulb = true))
        assertNull(p.copy(count = 1).validate(10.seconds, bulb = false))
        assertEquals(PlanProblem.CountTooLow, p.copy(count = 0).validate(Duration.ZERO, false))
        assertEquals(PlanProblem.IntervalNotPositive, p.copy(every = Duration.ZERO).validate(Duration.ZERO, false))
        assertEquals(PlanProblem.NegativeDelay, p.copy(delay = (-1).seconds).validate(Duration.ZERO, false))
        assertEquals(38.seconds, IntervalPlan(every = 10.seconds, count = 4, delay = 8.seconds).totalDuration)
    }

    @Test
    fun `plan validation uses the camera's shutter`() = withCamera(FakeCamera().apply { shutter = 20000 }) { cam, f ->
        val e = cam.readExposure()
        assertEquals(2.seconds, e.shutter)
        assertEquals(PlanProblem.IntervalTooShort(3.seconds), IntervalPlan(2.seconds, 3).validate(e.shutter, e.isBulb))
        f.shutter = Nikon.SHUTTER_BULB
        val b = cam.readExposure()
        assertTrue(b.isBulb)
        assertEquals(PlanProblem.Bulb, IntervalPlan(10.seconds, 3).validate(b.shutter, b.isBulb))
    }
}
