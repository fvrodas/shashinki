package dev.shashinki.app.data

import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.IntervalEvent
import dev.shashinki.ptp.nikon.IntervalPlan
import dev.shashinki.ptp.nikon.IntervalStopper
import dev.shashinki.ptp.nikon.IntervalSummary
import dev.shashinki.ptp.nikon.PlanProblem
import dev.shashinki.ptp.nikon.runInterval
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** How one shot of a run ended. */
enum class ShotStatus { OK, UNCONFIRMED, FAILED }

data class ShotLog(val n: Int, val atMs: Long, val status: ShotStatus, val late: Boolean, val error: Throwable? = null)

/** The state of the current or last interval run, observed by the UI and the notification. */
data class IntervalProgress(
    val running: Boolean = false,
    val plan: IntervalPlan? = null,
    /** 1-based number of the shot being waited for or taken. */
    val current: Int = 0,
    val taken: Int = 0,
    val failed: Int = 0,
    val late: Int = 0,
    /** When the next shot is due ([MonotonicClock] ms), or `null`. */
    val nextAtMs: Long? = null,
    /** Most recent shots, newest first. */
    val log: List<ShotLog> = emptyList(),
    /** Set when a run has finished. */
    val summary: IntervalSummary? = null,
) {
    val count: Int get() = plan?.count ?: 0
}

/**
 * Runs interval plans against the repository's camera and publishes [progress]. The caller
 * (the foreground service) owns the coroutine; [stop] requests a graceful stop.
 */
@Singleton
class IntervalController @Inject constructor(
    private val repository: CameraRepository,
    private val clock: MonotonicClock,
    private val feedback: ShotFeedback,
    private val journal: ShotJournal = ShotJournal(),
) {
    private val _progress = MutableStateFlow(IntervalProgress())
    val progress: StateFlow<IntervalProgress> = _progress.asStateFlow()

    @Volatile
    private var stopper: IntervalStopper? = null

    val isRunning: Boolean get() = _progress.value.running

    /** Checks [plan] against the camera's current shutter speed; `null` means it can run. */
    fun validate(plan: IntervalPlan): PlanProblem? {
        val exposure = (repository.state.value as? CameraState.Connected)?.exposure
        return plan.validate(exposure?.shutter ?: kotlin.time.Duration.ZERO, exposure?.isBulb == true)
    }

    /**
     * Runs [plan] to completion and returns its summary. Single shots are blocked meanwhile; exposure
     * changes are still allowed (the session serializes them). If the camera disconnects during a
     * wait, the run ends with "camera disconnected" instead of waiting for the next shot to fail.
     */
    suspend fun run(plan: IntervalPlan): IntervalSummary = coroutineScope {
        check(!isRunning) { "an interval is already running" }
        val stop = IntervalStopper()
        stopper = stop
        shots = 0
        _progress.value = IntervalProgress(running = true, plan = plan, current = 1)
        var disconnected = false
        val watcher = launch {
            repository.state.first { it !is CameraState.Connected }
            disconnected = true
            stop.stop()
        }
        var summary = IntervalSummary()
        try {
            runInterval(plan, clock, stop) { shoot() }.collect { event ->
                when (event) {
                    is IntervalEvent.Waiting -> _progress.update { it.copy(current = event.n, nextAtMs = event.nextAtMs) }
                    is IntervalEvent.Shot -> {
                        val status = when {
                            event.error != null -> ShotStatus.FAILED
                            event.result?.confirmed == true -> ShotStatus.OK
                            else -> ShotStatus.UNCONFIRMED
                        }
                        journal.record(ShotSource.INTERVAL, event.n, status, exposureNow(), event.error)
                        _progress.update { p ->
                            p.copy(
                                current = event.n,
                                taken = p.taken + if (event.error == null) 1 else 0,
                                failed = p.failed + if (event.error != null) 1 else 0,
                                late = p.late + if (event.late) 1 else 0,
                                nextAtMs = event.nextAtMs,
                                log = (listOf(ShotLog(event.n, event.atMs, status, event.late, event.error)) + p.log).take(LOG_SIZE),
                            )
                        }
                    }
                    is IntervalEvent.Finished -> summary = event.summary
                }
            }
            if (disconnected && summary.error == null) {
                summary = summary.copy(cancelled = false, error = PtpTransportException("camera disconnected"))
            }
            summary
        } finally {
            watcher.cancel()
            stopper = null
            val final = summary
            _progress.update { it.copy(running = false, nextAtMs = null, summary = final) }
        }
    }

    private var shots = 0

    /**
     * One shot. Every [REFRESH_EVERY] shots the exposure (and with it the camera battery) is re-read,
     * which also keeps the camera's USB session active during long, sparse runs.
     */
    private suspend fun shoot() = repository.capture().also {
        feedback.onShot()
        if (++shots % REFRESH_EVERY == 0) {
            try {
                repository.refreshExposure()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // A stale battery reading is not worth failing a shot over.
            }
        }
    }

    private fun exposureNow() = (repository.state.value as? CameraState.Connected)?.exposure

    /** Requests a graceful stop: a shot in flight finishes and counts. */
    fun stop() {
        stopper?.stop()
    }

    private companion object {
        const val LOG_SIZE = 20
        const val REFRESH_EVERY = 10
    }
}
