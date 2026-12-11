package dev.shashinki.app.ui.shoot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.BuiltInPresets
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.IntervalController
import dev.shashinki.app.data.PlanFields
import dev.shashinki.app.data.Preset
import dev.shashinki.app.data.PresetInterval
import dev.shashinki.app.data.PresetResolver
import dev.shashinki.app.data.PresetStore
import dev.shashinki.app.data.Resolution
import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.Kind
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** One preset as the sheet lists it. */
data class PresetRow(
    val preset: Preset,
    val resolution: Resolution,
    /** The camera and interval fields already match it. */
    val current: Boolean,
)

data class PresetsUiState(
    val saved: List<PresetRow> = emptyList(),
    /** Built-ins whose values the camera offers; the others are hidden. */
    val builtIn: List<PresetRow> = emptyList(),
    /** An interval run is active: presets can't be applied (D36), only saved and deleted. */
    val runActive: Boolean = false,
    /** The camera's exposure as it would be saved, e.g. `f/8 · 1/250 · ISO 200`, or `null` before it's read. */
    val exposureLine: String? = null,
    /** The interval as it would be saved, or `null` if the typed plan isn't valid. */
    val interval: PresetInterval? = null,
)

/** Why a preset wasn't saved. */
enum class SaveProblem { NameMissing, NameTaken, NothingIncluded, IntervalInvalid, NoExposure }

/** What the screen must write to apply a preset. */
data class PresetApplication(val raws: Map<Kind, Long>, val interval: PresetInterval?)

sealed interface PresetMessage {
    val name: String

    data class Saved(override val name: String) : PresetMessage

    data class Deleted(override val name: String) : PresetMessage

    data class Applied(override val name: String) : PresetMessage
}

@HiltViewModel
class PresetsViewModel @Inject constructor(
    private val store: PresetStore,
    private val repository: CameraRepository,
    private val controller: IntervalController,
) : ViewModel() {
    // The Interval tab owns the typed fields; the screen forwards them here.
    private val fields = MutableStateFlow<PlanFields?>(null)
    private val _messages = Channel<PresetMessage>(Channel.BUFFERED)

    val messages: Flow<PresetMessage> = _messages.receiveAsFlow()

    val state: StateFlow<PresetsUiState> =
        combine(store.presets, repository.state, controller.progress, fields) { saved, camera, progress, f ->
            val exposure = (camera as? CameraState.Connected)?.exposure
            val interval = f?.let(::validInterval)
            val typed = f?.let { parseDurationInput(it.every) to it.count.trim().toIntOrNull() }
            fun row(p: Preset) = PresetRow(
                p,
                PresetResolver.resolve(p, exposure),
                PresetResolver.isCurrent(p, exposure, typed?.first, typed?.second),
            )
            PresetsUiState(
                saved = saved.map(::row),
                builtIn = BuiltInPresets.all.map(::row).filter { it.resolution !is Resolution.Unsupported },
                runActive = progress.running,
                exposureLine = exposure?.let(::exposureLine)?.takeIf { it.isNotEmpty() },
                interval = interval,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PresetsUiState())

    /** The Interval tab's current fields, used for saving and the CURRENT badge. */
    fun setPlanFields(f: PlanFields) {
        fields.value = f
    }

    /**
     * Saves the current setup as [name], or returns why it can't. Validation is synchronous so the
     * sheet can show the error at once; the write happens in the background.
     */
    fun save(name: String, includeExposure: Boolean, includeInterval: Boolean): SaveProblem? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return SaveProblem.NameMissing
        val taken = (store.presets.value + BuiltInPresets.all).any { it.name.equals(trimmed, ignoreCase = true) }
        if (taken) return SaveProblem.NameTaken
        if (!includeExposure && !includeInterval) return SaveProblem.NothingIncluded
        val interval = if (includeInterval) fields.value?.let(::validInterval) ?: return SaveProblem.IntervalInvalid else null
        val exposure = if (includeExposure) {
            currentExposure()?.let(PresetResolver::capture)?.takeIf { it.aperture != null || it.shutter != null || it.iso != null }
                ?: return SaveProblem.NoExposure
        } else {
            null
        }
        val preset = Preset(UUID.randomUUID().toString(), trimmed.take(MAX_NAME), exposure, interval)
        viewModelScope.launch {
            store.add(preset)
            _messages.send(PresetMessage.Saved(preset.name))
        }
        return null
    }

    fun delete(id: String) {
        val preset = store.presets.value.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            store.delete(id)
            _messages.send(PresetMessage.Deleted(preset.name))
        }
    }

    /**
     * Checks that [id] can be applied now and returns what to write, or `null` if it can't
     * (a run is active, a value isn't offered, or the dial locks it).
     */
    fun apply(id: String): PresetApplication? {
        if (controller.isRunning) return null
        val preset = (store.presets.value + BuiltInPresets.all).firstOrNull { it.id == id } ?: return null
        val ready = PresetResolver.resolve(preset, currentExposure()) as? Resolution.Ready ?: return null
        val exposure = currentExposure()
        // Only write what differs, so applying an interval-heavy preset doesn't rewrite the exposure.
        val raws = ready.raws.filter { (kind, raw) -> exposure?.get(kind)?.value != raw }
        viewModelScope.launch { _messages.send(PresetMessage.Applied(preset.name)) }
        return PresetApplication(raws, preset.interval)
    }

    private fun currentExposure(): Exposure? = (repository.state.value as? CameraState.Connected)?.exposure

    private fun validInterval(f: PlanFields): PresetInterval? {
        val (plan, problem) = parsePlan(f, controller::validate)
        if (plan == null || problem != null) return null
        return PresetInterval(plan.every, plan.count)
    }

    companion object {
        /** Longest preset name, as in the design. */
        const val MAX_NAME = 24
    }
}
