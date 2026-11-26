package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.PtpResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** An intervalometer program: [count] shots, one every [every], starting after [delay]. */
public data class IntervalPlan(val every: Duration, val count: Int, val delay: Duration = Duration.ZERO) {
    /** From start to the last shot (not including its exposure). */
    val totalDuration: Duration get() = delay + every * (count - 1).coerceAtLeast(0)

    /** Checks the plan against the current [shutter] time (zero = unknown). `null` means OK. */
    public fun validate(shutter: Duration, bulb: Boolean): PlanProblem? = when {
        bulb -> PlanProblem.Bulb
        count < 1 -> PlanProblem.CountTooLow
        !every.isPositive() -> PlanProblem.IntervalNotPositive
        delay.isNegative() -> PlanProblem.NegativeDelay
        count > 1 && every < shutter + Intervalometer.MIN_GAP -> PlanProblem.IntervalTooShort(shutter + Intervalometer.MIN_GAP)
        else -> null
    }
}

/** Why a plan can't run. */
public sealed interface PlanProblem {
    /** The shutter is set to Bulb; pick a timed speed. */
    public data object Bulb : PlanProblem

    public data object CountTooLow : PlanProblem

    public data object IntervalNotPositive : PlanProblem

    public data object NegativeDelay : PlanProblem

    /** The interval must be at least [minimum] (shutter time + [Intervalometer.MIN_GAP]). */
    public data class IntervalTooShort(val minimum: Duration) : PlanProblem
}

/** Progress of an interval run. Times are [MonotonicClock] milliseconds. */
public sealed interface IntervalEvent {
    /** Waiting for shot [n] (1-based) of [count], due at [nextAtMs]. */
    public data class Waiting(val n: Int, val count: Int, val nextAtMs: Long) : IntervalEvent

    /** Shot [n] of [count] started at [atMs]; exactly one of [result] and [error] is set. */
    public data class Shot(
        val n: Int,
        val count: Int,
        val atMs: Long,
        /** Started more than 500 ms behind schedule; the schedule was re-anchored. */
        val late: Boolean,
        val result: CaptureResult?,
        val error: Throwable?,
        /** When the next shot is due, or `null` if this was the last one. */
        val nextAtMs: Long?,
    ) : IntervalEvent

    /** The run ended. Always the last event, unless the collector itself was cancelled. */
    public data class Finished(val summary: IntervalSummary) : IntervalEvent
}

/** The outcome of a run. */
public data class IntervalSummary(
    val taken: Int = 0,
    val failed: Int = 0,
    val late: Int = 0,
    /** Stopped with [IntervalStopper.stop]. */
    val cancelled: Boolean = false,
    /** The fatal error, or a [TooManyFailuresException], that ended the run early. */
    val error: Throwable? = null,
)

/**
 * Requests a graceful stop. A shot in flight finishes (and counts if it succeeded), then the run
 * emits [IntervalEvent.Finished] with `cancelled = true`. Cancelling the collector instead stops
 * immediately, without a Finished event.
 */
public class IntervalStopper {
    private val signal = CompletableDeferred<Unit>()

    public val isStopped: Boolean get() = signal.isCompleted

    public fun stop() {
        signal.complete(Unit)
    }

    /** `true` if stopped within [timeout]. */
    internal suspend fun awaitStop(timeout: Duration): Boolean =
        isStopped || withTimeoutOrNull(timeout) { signal.await() } != null
}

/** Intervalometer constants and error classification. */
public object Intervalometer {
    /** Minimum time between the end of an exposure and the next shot. */
    public val MIN_GAP: Duration = 1.seconds

    /** A shot that starts later than this after its due time is late. */
    public val LATE_THRESHOLD: Duration = 500.milliseconds

    /** A run stops after this many non-fatal failures in a row. */
    public const val MAX_CONSECUTIVE_FAILURES: Int = 3

    /**
     * Whether an error ends a run: card full or missing, no capture support, or any
     * transport-level failure (USB detached, I/O error, malformed data).
     */
    public fun isFatal(e: Throwable): Boolean = when (e) {
        is CancellationException -> false
        is CaptureException.OutOfFocus -> false
        is CaptureException -> true // StoreFull, NoCard, NoCapture
        is PtpResponseException, is ExposureException -> false
        else -> true
    }
}

/**
 * Runs [plan] as a cold flow: collecting starts it. Shot `i` is due at `start + delay + i × every`,
 * so there is no drift. A shot that starts late re-anchors the schedule instead of firing a
 * catch-up burst. The run stops when the count is reached, on [stopper], on a fatal error
 * ([Intervalometer.isFatal]) or after [Intervalometer.MAX_CONSECUTIVE_FAILURES] failures in a row.
 */
public fun runInterval(
    plan: IntervalPlan,
    clock: MonotonicClock,
    stopper: IntervalStopper = IntervalStopper(),
    shoot: suspend () -> CaptureResult,
): Flow<IntervalEvent> = flow {
    val every = plan.every.inWholeMilliseconds
    var base = clock.nowMs() + plan.delay.inWholeMilliseconds
    var sum = IntervalSummary()
    var fails = 0
    for (i in 0 until plan.count) {
        val due = base + i * every
        val wait = due - clock.nowMs()
        if (wait > 0) emit(IntervalEvent.Waiting(i + 1, plan.count, due))
        if (stopper.awaitStop(wait.coerceAtLeast(0).milliseconds)) {
            emit(IntervalEvent.Finished(sum.copy(cancelled = true)))
            return@flow
        }

        val now = clock.nowMs()
        val late = i > 0 && now - due > Intervalometer.LATE_THRESHOLD.inWholeMilliseconds
        if (late) {
            sum = sum.copy(late = sum.late + 1)
            base = now - i * every // re-anchor
        }
        val (result, error) = try {
            shoot() to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null to e
        }
        if (error == null) {
            sum = sum.copy(taken = sum.taken + 1)
            fails = 0
        } else {
            sum = sum.copy(failed = sum.failed + 1)
            fails++
        }
        val stopError = when {
            error != null && Intervalometer.isFatal(error) -> error
            fails >= Intervalometer.MAX_CONSECUTIVE_FAILURES -> TooManyFailuresException(fails, error)
            else -> null
        }
        val last = i + 1 == plan.count
        val stopped = stopper.isStopped
        val next = if (last || stopError != null || stopped) null else base + (i + 1) * every
        emit(IntervalEvent.Shot(i + 1, plan.count, now, late, result, error, next))
        if (stopError != null || stopped) {
            emit(IntervalEvent.Finished(sum.copy(cancelled = stopped && stopError == null, error = stopError)))
            return@flow
        }
    }
    emit(IntervalEvent.Finished(sum))
}
