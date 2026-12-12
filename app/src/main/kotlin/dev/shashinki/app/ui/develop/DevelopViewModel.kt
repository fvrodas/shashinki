package dev.shashinki.app.ui.develop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.develop.CardPhoto
import dev.shashinki.app.data.develop.DownloadState
import dev.shashinki.app.data.develop.ImageDecoder
import dev.shashinki.app.data.develop.LibraryPausedException
import dev.shashinki.app.data.develop.LibraryState
import dev.shashinki.app.data.develop.PhotoLibrary
import dev.shashinki.develop.ExifData
import dev.shashinki.develop.JpegMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where the Develop tab is: the grid, the LUT picker for a photo, or the editor. */
enum class DevelopStep { LIBRARY, PICKER, EDITOR }

/** A download in progress. */
data class DownloadUi(val photo: CardPhoto, val fraction: Float)

/** Everything the Develop tab draws. */
data class DevelopUiState(
    val library: LibraryState = LibraryState.Idle,
    val paused: Boolean = false,
    val step: DevelopStep = DevelopStep.LIBRARY,
    /** The photo being developed (picker and editor). */
    val photo: CardPhoto? = null,
    val downloading: DownloadUi? = null,
    /** The photo, upright, about 1280 px on the long edge. */
    val preview: ImageBitmap? = null,
    /** The original's EXIF, for the photo header. */
    val exif: ExifData? = null,
)

/** One-off messages for the snackbar. */
sealed interface DevelopMessage {
    data class Failed(val error: Throwable) : DevelopMessage

    /** A lone NEF was tapped (D40). */
    data object RawOnly : DevelopMessage

    /** A download was refused or stopped because an interval runs (D41). */
    data object Paused : DevelopMessage
}

/**
 * Drives the Develop tab: picks a photo, downloads its original into memory, and steps through
 * picker and editor. Scoped to the activity, so leaving the tab keeps the step. The original is
 * dropped when going back to the grid or when the camera disconnects (D44).
 */
@HiltViewModel
class DevelopViewModel @Inject constructor(
    private val library: PhotoLibrary,
    private val decoder: ImageDecoder,
    private val saved: SavedStateHandle,
) : ViewModel() {
    private data class Local(
        val step: DevelopStep = DevelopStep.LIBRARY,
        val photo: CardPhoto? = null,
        val downloading: DownloadUi? = null,
        val preview: ImageBitmap? = null,
        val exif: ExifData? = null,
    )

    private val local = MutableStateFlow(Local())
    private val _messages = MutableSharedFlow<DevelopMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<DevelopMessage> = _messages.asSharedFlow()

    val state: StateFlow<DevelopUiState> = combine(library.state, library.paused, local) { lib, paused, l ->
        DevelopUiState(lib, paused, l.step, l.photo, l.downloading, l.preview, l.exif)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, DevelopUiState())

    private var downloadJob: Job? = null

    /** The original JPEG of [DevelopUiState.photo], in memory while it is being developed. */
    var original: ByteArray? = null
        private set

    init {
        viewModelScope.launch {
            // Disconnecting empties the library (Idle): drop the photo too. The first value is skipped
            // so a saved selection survives the initial Idle after process death.
            library.state.map { it == LibraryState.Idle }.distinctUntilChanged().drop(1).filter { it }.collect { closePhoto() }
        }
        // After process death, reopen the photo that was being developed once the card is listed.
        saved.get<String>(KEY_PHOTO)?.let { key ->
            viewModelScope.launch {
                val ready = library.state.filterIsInstance<LibraryState.Ready>().first()
                ready.photos.firstOrNull { it.key == key }?.let(::select)
            }
        }
    }

    /** Opens [photo]: downloads its original (or takes it from memory) and shows the picker. */
    fun select(photo: CardPhoto) {
        if (!photo.developable) {
            _messages.tryEmit(DevelopMessage.RawOnly)
            return
        }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            local.update { it.copy(downloading = DownloadUi(photo, 0f)) }
            try {
                library.download(photo).collect { s ->
                    when (s) {
                        is DownloadState.Progress -> local.update { it.copy(downloading = DownloadUi(photo, s.fraction)) }
                        is DownloadState.Done -> open(photo, s.bytes)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: LibraryPausedException) {
                _messages.tryEmit(DevelopMessage.Paused)
            } catch (e: Exception) {
                _messages.tryEmit(DevelopMessage.Failed(e))
            } finally {
                local.update { if (it.downloading?.photo == photo) it.copy(downloading = null) else it }
            }
        }
    }

    /** Stops a download in progress. */
    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        local.update { it.copy(downloading = null) }
    }

    /** One step back: editor → picker → grid. Returns `false` when already on the grid. */
    fun back(): Boolean = when (local.value.step) {
        DevelopStep.EDITOR -> {
            local.update { it.copy(step = DevelopStep.PICKER) }
            true
        }
        DevelopStep.PICKER -> {
            closePhoto()
            true
        }
        DevelopStep.LIBRARY -> false
    }

    /** Lists the card again. */
    fun refresh() {
        viewModelScope.launch { library.refresh() }
    }

    /** A grid thumbnail, from memory or the camera. */
    suspend fun thumbnail(photo: CardPhoto): ImageBitmap? = library.thumbnail(photo)?.let { decoder.thumbnail(it) }

    private suspend fun open(photo: CardPhoto, bytes: ByteArray) {
        original = bytes
        library.editingKey = photo.key
        saved[KEY_PHOTO] = photo.key
        val exif = JpegMetadata.readExif(bytes)
        val preview = decoder.preview(bytes, PREVIEW_EDGE, exif?.orientation ?: 1)
        local.update { it.copy(step = DevelopStep.PICKER, photo = photo, preview = preview, exif = exif) }
    }

    private fun closePhoto() {
        downloadJob?.cancel()
        original = null
        library.editingKey = null
        saved.remove<String>(KEY_PHOTO)
        local.value = Local()
    }

    companion object {
        /** Long edge of the editor preview (plan M6/M7). */
        const val PREVIEW_EDGE = 1280
        private const val KEY_PHOTO = "develop.photo"
    }
}
