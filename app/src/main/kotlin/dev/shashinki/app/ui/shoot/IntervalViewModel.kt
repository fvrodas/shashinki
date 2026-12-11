package dev.shashinki.app.ui.shoot

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.IntervalController
import dev.shashinki.app.data.IntervalProgress
import dev.shashinki.app.data.PlanFields
import dev.shashinki.app.data.SettingsStore
import dev.shashinki.app.service.IntervalService
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.nikon.IntervalPlan
import dev.shashinki.ptp.nikon.IntervalSummary
import dev.shashinki.ptp.nikon.PlanProblem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration

/** Why the typed plan can't start. */
sealed interface PlanInputProblem {
    data object BadInterval : PlanInputProblem

    data object BadCount : PlanInputProblem

    data object BadDelay : PlanInputProblem

    data class Plan(val problem: PlanProblem) : PlanInputProblem
}

data class IntervalUiState(
    val fields: PlanFields = PlanFields(),
    val plan: IntervalPlan? = null,
    val problem: PlanInputProblem? = null,
    val progress: IntervalProgress = IntervalProgress(),
    /** [MonotonicClock] time, ticking once a second while a run is active, for the countdown. */
    val nowMs: Long = 0,
    /** The user closed the last run's summary to set up a new run. */
    val summaryDismissed: Boolean = false,
) {
    /** The finished run's summary to show, if any. */
    val summary: IntervalSummary? get() = progress.summary?.takeIf { !progress.running && !summaryDismissed }

    val total: Duration? get() = plan?.totalDuration
    val canStart: Boolean get() = plan != null && problem == null && !progress.running
}

@HiltViewModel
class IntervalViewModel @Inject constructor(
    private val controller: IntervalController,
    private val repository: CameraRepository,
    private val clock: MonotonicClock,
    private val settings: SettingsStore,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {
    // Starts from the last plan that was run.
    private val fields = MutableStateFlow(settings.settings.value.lastPlan)

    private val ticker = flow {
        while (true) {
            emit(clock.nowMs())
            delay(TICK_MS)
        }
    }

    private val dismissed = MutableStateFlow<IntervalSummary?>(null)

    val state: StateFlow<IntervalUiState> =
        combine(fields, controller.progress, repository.state, ticker, dismissed) { f, progress, _, now, gone ->
            val (plan, problem) = parse(f)
            IntervalUiState(f, plan, problem, progress, now, summaryDismissed = gone != null && gone === progress.summary)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IntervalUiState())

    fun onEvery(text: String) = fields.update { it.copy(every = text) }

    fun onCount(text: String) = fields.update { it.copy(count = text) }

    fun onDelay(text: String) = fields.update { it.copy(delay = text) }

    fun start() {
        val (plan, problem) = parse(fields.value)
        if (plan == null || problem != null || controller.isRunning) return
        val demo = (repository.state.value as? CameraState.Connected)?.info?.demo == true
        IntervalService.start(context, plan, foreground = !demo)
        viewModelScope.launch { settings.saveLastPlan(fields.value) }
    }

    fun stop() = IntervalService.stop(context)

    /** Fills the interval and count from a preset; the delay is kept. Ignored while a run is active. */
    fun applyPreset(every: Duration, count: Int) {
        if (controller.isRunning) return
        fields.update { it.copy(every = formatPresetEvery(every), count = count.toString()) }
        dismissSummary()
    }

    /** Hides the last run's summary and shows the plan fields again. */
    fun dismissSummary() {
        dismissed.value = controller.progress.value.summary
    }

    private fun parse(f: PlanFields): Pair<IntervalPlan?, PlanInputProblem?> = parsePlan(f, controller::validate)

    private companion object {
        const val TICK_MS = 1_000L
    }
}

/** Parses the typed fields into a plan, and checks it with [validate] (shutter and Bulb rules). */
internal fun parsePlan(f: PlanFields, validate: (IntervalPlan) -> PlanProblem?): Pair<IntervalPlan?, PlanInputProblem?> {
    val every = parseDurationInput(f.every) ?: return null to PlanInputProblem.BadInterval
    val count = f.count.trim().toIntOrNull()?.takeIf { it in 1..MAX_PLAN_COUNT } ?: return null to PlanInputProblem.BadCount
    val delay = if (f.delay.isBlank()) Duration.ZERO else parseDurationInput(f.delay) ?: return null to PlanInputProblem.BadDelay
    val plan = IntervalPlan(every, count, delay)
    return plan to validate(plan)?.let(PlanInputProblem::Plan)
}

/** Seconds below a minute (`30`), clock form from one minute (`1:30`), as the field accepts both. */
internal fun formatPresetEvery(every: Duration): String =
    if (every.inWholeSeconds < 60) formatSeconds(every) else formatClock(every)

private const val MAX_PLAN_COUNT = 99_999
