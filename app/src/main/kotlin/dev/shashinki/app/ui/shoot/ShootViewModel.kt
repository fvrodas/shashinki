package dev.shashinki.app.ui.shoot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.CameraInfo
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.IntervalController
import dev.shashinki.app.data.JournalEntry
import dev.shashinki.app.data.OpenAfterShot
import dev.shashinki.app.data.Settings
import dev.shashinki.app.data.SettingsStore
import dev.shashinki.app.data.ShotFeedback
import dev.shashinki.app.data.ShotJournal
import dev.shashinki.app.data.ShotSource
import dev.shashinki.app.data.ShotStatus
import dev.shashinki.ptp.nikon.CaptureResult
import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.ExposureException
import dev.shashinki.ptp.nikon.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the Shoot screen draws. */
data class ShootUiState(
    val info: CameraInfo? = null,
    val exposure: Exposure? = null,
    /** Values chosen with ± but not applied yet (debounced), shown instead of the camera's. */
    val pending: Map<Kind, Long> = emptyMap(),
    val capturing: Boolean = false,
    /** The last aperture change was refused: show the lens-ring hint. */
    val apertureHint: Boolean = false,
    /** An interval run is active: single shots are blocked. */
    val intervalRunning: Boolean = false,
    /** Shots finished (taken or failed) in the run, and the run's length. */
    val intervalDone: Int = 0,
    val intervalCount: Int = 0,
    /** This session's shots, newest first. */
    val journal: List<JournalEntry> = emptyList(),
    /** Pictures that still fit on the card, or `null` if unknown. */
    val framesLeft: Long? = null,
)

/** One-off messages for the snackbar. */
sealed interface ShootMessage {
    data class Captured(val result: CaptureResult) : ShootMessage

    data class Failed(val error: Throwable) : ShootMessage
}

@HiltViewModel
class ShootViewModel @Inject constructor(
    private val repository: CameraRepository,
    private val interval: IntervalController,
    private val feedback: ShotFeedback,
    private val settings: SettingsStore,
    private val journal: ShotJournal = ShotJournal(),
) : ViewModel() {
    private val pending = MutableStateFlow<Map<Kind, Long>>(emptyMap())
    private val apertureHint = MutableStateFlow(false)
    private val applyJobs = mutableMapOf<Kind, Job>()
    private val _messages = Channel<ShootMessage>(Channel.BUFFERED)

    val messages: Flow<ShootMessage> = _messages.receiveAsFlow()

    // Conflated: in a burst only the latest shot matters. Apart from [messages], so a snackbar on
    // screen doesn't hold it back.
    private val _openShots = Channel<Long>(Channel.CONFLATED)

    /** Handles of new single shots to open in the Dark Room's LUT picker, per [Settings.openAfterShot] (D49). */
    val openInDarkRoom: Flow<Long> = _openShots.receiveAsFlow()

    init {
        viewModelScope.launch {
            repository.bodyShots.collect { handle ->
                if (settings.settings.value.openAfterShot == OpenAfterShot.APP_AND_CAMERA && !interval.isRunning) {
                    _openShots.trySend(handle)
                }
            }
        }
    }

    val state: StateFlow<ShootUiState> =
        combine(repository.state, pending, apertureHint, interval.progress, journal.entries) { camera, pending, hint, run, shots ->
            val connected = camera as? CameraState.Connected
            ShootUiState(
                info = connected?.info,
                exposure = connected?.exposure,
                pending = pending,
                capturing = connected?.busy == true,
                apertureHint = hint,
                intervalRunning = run.running,
                intervalDone = run.taken + run.failed,
                intervalCount = run.count,
                journal = shots,
                framesLeft = connected?.framesLeft,
            )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShootUiState())

    /** Steps [kind] one value up or down; applied after a short pause so repeated taps coalesce. */
    fun step(kind: Kind, direction: Int) {
        val setting = state.value.exposure?.get(kind)?.takeIf { it.editable } ?: return
        val base = pending.value[kind] ?: setting.value
        val next = setting.copy(desc = setting.desc?.copy(current = base)).step(direction) ?: return
        pending.update { it + (kind to next) }
        schedule(kind, next, APPLY_DEBOUNCE_MS)
    }

    /** Applies a value picked from the list right away. */
    fun select(kind: Kind, raw: Long) {
        pending.update { it + (kind to raw) }
        schedule(kind, raw, 0)
    }

    fun refresh() {
        viewModelScope.launch { runReporting { repository.refreshExposure() } }
    }

    fun capture() {
        if (state.value.capturing || interval.isRunning) return
        viewModelScope.launch {
            runReporting {
                val result = try {
                    repository.capture()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    journal.record(ShotSource.SINGLE, 0, ShotStatus.FAILED, state.value.exposure, e)
                    throw e
                }
                feedback.onShot()
                val status = if (result.confirmed) ShotStatus.OK else ShotStatus.UNCONFIRMED
                journal.record(ShotSource.SINGLE, 0, status, state.value.exposure)
                if (settings.settings.value.openAfterShot != OpenAfterShot.OFF) result.objectHandle?.let(_openShots::trySend)
                _messages.send(ShootMessage.Captured(result))
            }
        }
    }

    fun disconnect() {
        if (interval.isRunning) interval.stop()
        viewModelScope.launch { repository.disconnect() }
    }

    fun dismissApertureHint() {
        apertureHint.value = false
    }

    private fun schedule(kind: Kind, raw: Long, delayMs: Long) {
        applyJobs[kind]?.cancel()
        applyJobs[kind] = viewModelScope.launch {
            delay(delayMs)
            try {
                repository.setExposure(kind, raw)
                if (kind == Kind.APERTURE) apertureHint.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (kind == Kind.APERTURE && e is ExposureException.Refused) apertureHint.value = true
                _messages.send(ShootMessage.Failed(e))
            } finally {
                pending.update { if (it[kind] == raw) it - kind else it }
            }
        }
    }

    private suspend fun runReporting(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _messages.send(ShootMessage.Failed(e))
        }
    }

    private companion object {
        const val APPLY_DEBOUNCE_MS = 400L
    }
}
