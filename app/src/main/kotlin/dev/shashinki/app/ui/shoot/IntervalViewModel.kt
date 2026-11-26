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
import dev.shashinki.app.service.IntervalService
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.nikon.IntervalPlan
import dev.shashinki.ptp.nikon.PlanProblem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import kotlin.time.Duration

/** Text typed in the three plan fields. */
data class PlanFields(val every: String = "10", val count: String = "10", val delay: String = "0")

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
) {
    val total: Duration? get() = plan?.totalDuration
    val canStart: Boolean get() = plan != null && problem == null && !progress.running
}

@HiltViewModel
class IntervalViewModel @Inject constructor(
    private val controller: IntervalController,
    private val repository: CameraRepository,
    private val clock: MonotonicClock,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {
    private val fields = MutableStateFlow(PlanFields())

    private val ticker = flow {
        while (true) {
            emit(clock.nowMs())
            delay(TICK_MS)
        }
    }

    val state: StateFlow<IntervalUiState> =
        combine(fields, controller.progress, repository.state, ticker) { f, progress, _, now ->
            val (plan, problem) = parse(f)
            IntervalUiState(f, plan, problem, progress, now)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IntervalUiState())

    fun onEvery(text: String) = fields.update { it.copy(every = text) }

    fun onCount(text: String) = fields.update { it.copy(count = text) }

    fun onDelay(text: String) = fields.update { it.copy(delay = text) }

    fun start() {
        val (plan, problem) = parse(fields.value)
        if (plan == null || problem != null || controller.isRunning) return
        val demo = (repository.state.value as? CameraState.Connected)?.info?.demo == true
        IntervalService.start(context, plan, foreground = !demo)
    }

    fun stop() = IntervalService.stop(context)

    private fun parse(f: PlanFields): Pair<IntervalPlan?, PlanInputProblem?> {
        val every = parseDurationInput(f.every) ?: return null to PlanInputProblem.BadInterval
        val count = f.count.trim().toIntOrNull()?.takeIf { it in 1..MAX_COUNT } ?: return null to PlanInputProblem.BadCount
        val delay = if (f.delay.isBlank()) Duration.ZERO else parseDurationInput(f.delay) ?: return null to PlanInputProblem.BadDelay
        val plan = IntervalPlan(every, count, delay)
        return plan to controller.validate(plan)?.let(PlanInputProblem::Plan)
    }

    private companion object {
        const val TICK_MS = 1_000L
        const val MAX_COUNT = 99_999
    }
}
