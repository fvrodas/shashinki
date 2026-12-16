package dev.shashinki.app.ui.develop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.shashinki.app.data.develop.CardPhoto
import dev.shashinki.app.data.ApplicationScope
import dev.shashinki.app.data.DevelopMethod
import dev.shashinki.app.data.SettingsStore
import dev.shashinki.app.data.develop.DateStamp
import dev.shashinki.app.data.develop.DownloadState
import dev.shashinki.app.data.develop.Stamp
import dev.shashinki.app.data.develop.exifDateTime
import java.time.LocalDateTime
import dev.shashinki.app.data.develop.RawRendering
import dev.shashinki.app.data.develop.oriented
import dev.shashinki.develop.DecodedNef
import dev.shashinki.develop.NefExif
import dev.shashinki.develop.NefRaw
import dev.shashinki.develop.RawSettings
import dev.shashinki.develop.SparseBytes
import dev.shashinki.develop.TiffException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import dev.shashinki.app.data.develop.ExportException
import dev.shashinki.app.data.develop.PhotoExporter
import dev.shashinki.app.data.develop.ImageDecoder
import dev.shashinki.app.data.develop.ImportSource
import dev.shashinki.app.data.develop.ImportSummary
import dev.shashinki.app.data.develop.LibraryPausedException
import dev.shashinki.app.data.develop.LibraryState
import dev.shashinki.app.data.develop.LutEntry
import dev.shashinki.app.data.develop.LutRendering
import dev.shashinki.app.data.develop.LutStore
import dev.shashinki.app.data.develop.PhotoLibrary
import dev.shashinki.app.data.develop.PixelImage
import dev.shashinki.develop.ExifData
import dev.shashinki.develop.JpegMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
    /** Film looks, then imported LUTs. */
    val luts: List<LutEntry> = emptyList(),
    /** The LUT chosen in the picker (editor); [LutEntry.ORIGINAL] for none. */
    val lut: LutEntry? = null,
    /** How strongly the LUT applies, 0..1. */
    val strength: Float = 1f,
    /** [preview] through [lut] at full strength; the editor draws it over [preview] at [strength] (D42). */
    val graded: ImageBitmap? = null,
    /** Export progress 0..1 while an export runs. */
    val exporting: Float? = null,
    /** Raw adjustments when the photo is developed from its raw data (stage B), else `null`. */
    val raw: RawSettings? = null,
    /** Which adjustment the editor's slider controls (kept here so it survives rotation). */
    val editorTab: EditorTab = EditorTab.STRENGTH,
    /** The date stamp the editor previews and the export prints, if enabled in Settings and the photo has a date. */
    val stamp: Stamp? = null,
    /** The photo was opened right after it was shot (D49): Back from the picker returns to the Control tab. */
    val fromShot: Boolean = false,
)

/** One-off messages for the snackbar. */
sealed interface DevelopMessage {
    data class Failed(val error: Throwable) : DevelopMessage

    /** A lone NEF was tapped (D40). */
    data object RawOnly : DevelopMessage

    /** A download was refused or stopped because an interval runs (D41). */
    data object Paused : DevelopMessage

    /** What an import did. */
    data class Imported(val summary: ImportSummary) : DevelopMessage

    /** An imported LUT was deleted. */
    data class Deleted(val name: String) : DevelopMessage

    /** The developed photo is in the gallery. */
    data class Exported(val result: dev.shashinki.app.data.develop.Exported) : DevelopMessage

    /** The raw data couldn't be decoded; the camera preview is used instead. */
    data class RawFallback(val error: Throwable) : DevelopMessage

    /** A new shot didn't reach the grid in time to be opened (D49). */
    data object ShotNotFound : DevelopMessage

    /** A new shot arrived during an export, so it wasn't opened; the snackbar offers to open it. */
    data class NewShot(val handle: Long) : DevelopMessage
}

/**
 * Drives the Develop tab: picks a photo, downloads its original into memory, renders LUT
 * previews on it, and steps through picker and editor. Scoped to the activity, so leaving the
 * tab keeps the step. The original and its previews are dropped when going back to the grid or
 * when the camera disconnects (D44).
 */
@HiltViewModel
class DevelopViewModel @Inject constructor(
    private val library: PhotoLibrary,
    private val decoder: ImageDecoder,
    private val lutStore: LutStore,
    private val exporter: PhotoExporter,
    @ApplicationScope private val appScope: CoroutineScope,
    private val settings: SettingsStore,
    private val saved: SavedStateHandle,
) : ViewModel() {
    private data class Local(
        val step: DevelopStep = DevelopStep.LIBRARY,
        val photo: CardPhoto? = null,
        val downloading: DownloadUi? = null,
        val preview: ImageBitmap? = null,
        val exif: ExifData? = null,
        val lutId: String? = null,
        val strength: Float = 1f,
        val graded: ImageBitmap? = null,
        val exporting: Float? = null,
        val raw: RawSettings? = null,
        val editorTab: EditorTab = EditorTab.STRENGTH,
        val fromShot: Boolean = false,
    )

    private val local = MutableStateFlow(Local())
    private val _messages = MutableSharedFlow<DevelopMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<DevelopMessage> = _messages.asSharedFlow()

    val state: StateFlow<DevelopUiState> = combine(library.state, library.paused, local, lutStore.luts, settings.settings) { lib, paused, l, luts, s ->
        DevelopUiState(
            lib, paused, l.step, l.photo, l.downloading, l.preview, l.exif, luts,
            luts.firstOrNull { it.id == l.lutId } ?: LutEntry.ORIGINAL.takeIf { l.lutId == it.id }, l.strength, l.graded, l.exporting, l.raw, l.editorTab,
            stamp(s.dateStamp, l.photo, l.exif), l.fromShot,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, DevelopUiState())

    private var downloadJob: Job? = null
    private var shotJob: Job? = null
    private var gradeJob: Job? = null
    private var rawJob: Job? = null

    /** The decoded raw data of the open photo (stage B), held while it is developed. */
    private var decoded: DecodedNef? = null

    /** The NEF's rebuilt EXIF, for raw exports. */
    private var rawExif: ByteArray? = null
    private var orientation = 1

    /** The original JPEG of [DevelopUiState.photo], in memory while it is being developed. */
    var original: ByteArray? = null
        private set

    /** The photo at editor size (≈1280 px), upright, as pixels. */
    var base: PixelImage? = null
        private set

    /** The photo at picker size (≈256 px). */
    private var pickerBase: PixelImage? = null
    private val lutPreviews = HashMap<String, ImageBitmap>()
    private val renderSlots = Semaphore(PREVIEW_JOBS)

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
                ready.photos.firstOrNull { it.key == key }?.let { select(it, fromShot = saved.get<Boolean>(KEY_FROM_SHOT) == true) }
            }
        }
    }

    /**
     * Opens [photo]: downloads its original (or takes it from memory) and shows the picker. With
     * the raw method chosen in Settings, a photo with raw data is developed from it (stage B).
     */
    fun select(photo: CardPhoto) = select(photo, fromShot = false)

    /**
     * Opens a photo the camera just added ([handle] from ObjectAdded) in the LUT picker, once its
     * tile is read (D49). Whatever photo was open is closed, unless an export runs: then the shot
     * is only offered ([DevelopMessage.NewShot]). A newer shot replaces one still being looked up.
     */
    fun openCaptured(handle: Long) {
        shotJob?.cancel()
        val exporting = local.value.exporting != null
        if (!exporting && local.value.photo?.let { it.handle == handle || it.rawHandle == handle } != true) closePhoto()
        shotJob = viewModelScope.launch {
            val waitForRaw = settings.settings.value.developMethod == DevelopMethod.RAW
            val photo = library.awaitPhoto(handle, waitForRaw)
            when {
                photo == null -> _messages.tryEmit(DevelopMessage.ShotNotFound)
                local.value.exporting != null -> _messages.tryEmit(DevelopMessage.NewShot(handle))
                local.value.photo?.key == photo.key && local.value.step != DevelopStep.LIBRARY -> local.update { it.copy(fromShot = true) }
                local.value.downloading?.photo?.key == photo.key -> Unit
                else -> {
                    if (local.value.step != DevelopStep.LIBRARY) closePhoto()
                    select(photo, fromShot = true)
                }
            }
        }
    }

    private fun select(photo: CardPhoto, fromShot: Boolean) {
        if (!photo.developable) {
            _messages.tryEmit(DevelopMessage.RawOnly)
            return
        }
        val useRaw = settings.settings.value.developMethod == DevelopMethod.RAW && photo.hasRaw
        downloadJob?.cancel()
        if (fromShot) saved[KEY_FROM_SHOT] = true else saved.remove<Boolean>(KEY_FROM_SHOT)
        downloadJob = viewModelScope.launch {
            local.update { it.copy(downloading = DownloadUi(photo, 0f), fromShot = fromShot) }
            try {
                var opened = false
                if (useRaw) {
                    library.downloadRaw(photo).collect { s ->
                        when (s) {
                            is DownloadState.Progress -> local.update { it.copy(downloading = DownloadUi(photo, s.fraction)) }
                            is DownloadState.Done -> opened = openRaw(photo, s.bytes)
                        }
                    }
                }
                if (!opened) {
                    library.download(photo).collect { s ->
                        when (s) {
                            is DownloadState.Progress -> local.update { it.copy(downloading = DownloadUi(photo, s.fraction)) }
                            is DownloadState.Done -> open(photo, s.bytes)
                        }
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
            gradeJob?.cancel()
            local.update { it.copy(step = DevelopStep.PICKER, graded = null) }
            saved.remove<String>(KEY_LUT)
            true
        }
        DevelopStep.PICKER -> {
            closePhoto()
            true
        }
        DevelopStep.LIBRARY -> false
    }

    /** The grid's visible tiles: their details are read first. */
    fun visible(photos: List<CardPhoto>) {
        library.prioritize(photos.filterNot { it.loaded }.map { it.handle })
    }

    /** Chooses which adjustment the editor's slider controls. */
    fun setEditorTab(tab: EditorTab) {
        local.update { it.copy(editorTab = tab) }
    }

    /** Lists the card again. */
    fun refresh() {
        viewModelScope.launch { library.refresh() }
    }

    /** A grid thumbnail, from memory or the camera, turned upright like its photo. */
    suspend fun thumbnail(photo: CardPhoto): ImageBitmap? {
        val bytes = library.thumbnail(photo) ?: return null
        return decoder.thumbnail(bytes, library.orientation(photo))
    }

    /** The open photo at picker size, unchanged (the picker's "Original" tile). */
    fun originalPreview(): ImageBitmap? = pickerBase?.let(decoder::image)

    /**
     * The open photo through [lut] at full strength, at picker size. Rendered on demand (at most
     * [PREVIEW_JOBS] at once) and kept while the photo is open.
     */
    suspend fun lutPreview(lut: LutEntry): ImageBitmap? {
        val photo = local.value.photo ?: return null
        val key = photo.key + "|" + lut.id
        synchronized(lutPreviews) { lutPreviews[key] }?.let { return it }
        return renderSlots.withPermit {
            synchronized(lutPreviews) { lutPreviews[key] }?.let { return@withPermit it }
            val src = pickerBase ?: return@withPermit null
            val table = lutStore.load(lut.id) ?: return@withPermit null
            val image = decoder.image(LutRendering.render(src, table)) ?: return@withPermit null
            if (local.value.photo?.key == photo.key) synchronized(lutPreviews) { lutPreviews[key] = image }
            image
        }
    }

    /** Chooses a LUT (or [LutEntry.ORIGINAL]) for the open photo and moves to the editor at full strength. */
    fun chooseLut(lut: LutEntry) {
        if (local.value.photo == null) return
        saved[KEY_LUT] = lut.id
        saved[KEY_STRENGTH] = 1f
        local.update { it.copy(step = DevelopStep.EDITOR, lutId = lut.id, strength = 1f, graded = null) }
        grade(lut.id)
    }

    /** Sets how strongly the LUT applies (0..1). Only a redraw: the graded preview is already rendered (D42). */
    fun setStrength(value: Float) {
        val v = value.coerceIn(0f, 1f)
        saved[KEY_STRENGTH] = v
        local.update { it.copy(strength = v) }
    }

    /**
     * Saves the open photo with its look and strength to the gallery at full size. Runs in the
     * application scope with its own copy of the original, so leaving the screen or a disconnect
     * doesn't stop it.
     */
    fun export() {
        val l = local.value
        val photo = l.photo ?: return
        val lutId = l.lutId ?: return
        val rawSource = decoded
        val rawSettings = l.raw
        val exifSegment = rawExif
        val bytes = original
        if (bytes == null && rawSource == null) return
        if (l.exporting != null) return
        val name = state.value.lut?.name ?: return
        val stamp = stamp(settings.settings.value.dateStamp, photo, l.exif)
        local.update { it.copy(exporting = 0f) }
        appScope.launch {
            try {
                val lut = if (lutId == LutEntry.ORIGINAL_ID) null else lutStore.load(lutId) ?: throw ExportException.WriteFailed()
                val progress = { p: Float -> local.update { if (it.exporting != null) it.copy(exporting = p) else it } }
                val result = if (rawSource != null && rawSettings != null) {
                    exporter.exportRaw(rawSource, rawSettings, exifSegment, photo.filename, lut, name, l.strength, stamp, progress)
                } else {
                    exporter.export(bytes!!, photo.filename, lut, name, l.strength, stamp, progress)
                }
                _messages.tryEmit(DevelopMessage.Exported(result))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(DevelopMessage.Failed(e))
            } finally {
                local.update { it.copy(exporting = null) }
            }
        }
    }

    /** The storage permission was refused (Android 9 and older). */
    fun exportDenied() {
        _messages.tryEmit(DevelopMessage.Failed(ExportException.PermissionDenied()))
    }

    /**
     * Changes the raw adjustments (stage B): the preview is rendered again from the raw data
     * (debounced, half size) and the graded preview follows.
     */
    fun setRaw(value: RawSettings) {
        val d = decoded ?: return
        local.update { it.copy(raw = value) }
        rawJob?.cancel()
        rawJob = viewModelScope.launch {
            delay(RAW_DEBOUNCE_MS)
            val next = RawRendering.half(d, value).oriented(orientation).scaledTo(PREVIEW_EDGE)
            base = next
            val preview = decoder.image(next)
            local.update { it.copy(preview = preview) }
            local.value.lutId?.let(::grade)
        }
    }

    /**
     * Decodes [nef] and opens the photo from its raw data. Returns `false` (after telling the
     * user) when the raw data can't be decoded, so the caller falls back to the preview.
     */
    private suspend fun openRaw(photo: CardPhoto, nef: ByteArray): Boolean {
        val d = try {
            withContext(Dispatchers.Default) { NefRaw.decode(nef) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _messages.tryEmit(DevelopMessage.RawFallback(e))
            return false
        }
        val exifSegment = try {
            NefExif.app1(SparseBytes.of(nef))
        } catch (_: TiffException) {
            null
        }
        val exif = exifSegment?.let(JpegMetadata::readExifSegment)
        decoded = d
        rawExif = exifSegment
        orientation = exif?.orientation ?: 1
        original = null
        library.editingKey = photo.key
        saved[KEY_PHOTO] = photo.key
        val settingsNow = RawSettings()
        val pixels = RawRendering.half(d, settingsNow).oriented(orientation).scaledTo(PREVIEW_EDGE)
        base = pixels
        pickerBase = pixels.scaledTo(PICKER_EDGE)
        val preview = decoder.image(pixels)
        val lutId = savedLut()
        local.update {
            it.copy(
                step = if (lutId != null) DevelopStep.EDITOR else DevelopStep.PICKER,
                photo = photo, preview = preview, exif = exif, lutId = lutId, strength = 1f, graded = null, raw = settingsNow,
            )
        }
        lutId?.let(::grade)
        return true
    }

    /** A LUT chosen before process death, if it still exists. */
    private fun savedLut(): String? =
        saved.get<String>(KEY_LUT)?.takeIf { id -> id == LutEntry.ORIGINAL_ID || lutStore.luts.value.any { it.id == id } }

    /** Renders [base] through the LUT at full strength, once per LUT. "Original" has nothing to render: the preview is shown as is. */
    private fun grade(lutId: String) {
        gradeJob?.cancel()
        if (lutId == LutEntry.ORIGINAL_ID) return
        gradeJob = viewModelScope.launch {
            val src = base ?: return@launch
            val table = lutStore.load(lutId) ?: return@launch
            val image = decoder.image(LutRendering.render(src, table))
            local.update { if (it.lutId == lutId) it.copy(graded = image) else it }
        }
    }

    /** Imports `.cube` files into the LUT library. */
    fun import(sources: List<ImportSource>) {
        if (sources.isEmpty()) return
        viewModelScope.launch {
            _messages.tryEmit(DevelopMessage.Imported(lutStore.import(sources)))
        }
    }

    /** Deletes an imported LUT. */
    fun deleteLut(lut: LutEntry) {
        viewModelScope.launch {
            if (lutStore.delete(lut.id)) {
                synchronized(lutPreviews) { lutPreviews.keys.removeAll { it.endsWith("|" + lut.id) } }
                if (local.value.lutId == lut.id) local.update { it.copy(lutId = null, step = DevelopStep.PICKER, graded = null) }
                _messages.tryEmit(DevelopMessage.Deleted(lut.name))
            }
        }
    }

    private suspend fun open(photo: CardPhoto, bytes: ByteArray) {
        decoded = null
        rawExif = null
        original = bytes
        library.editingKey = photo.key
        saved[KEY_PHOTO] = photo.key
        val exif = JpegMetadata.readExif(bytes)
        val pixels = decoder.pixels(bytes, PREVIEW_EDGE, exif?.orientation ?: 1)
        base = pixels
        pickerBase = pixels?.scaledTo(PICKER_EDGE)
        val preview = pixels?.let(decoder::image)
        // A LUT chosen before process death reopens the editor.
        val lutId = savedLut()
        val strength = saved.get<Float>(KEY_STRENGTH)?.takeIf { lutId != null } ?: 1f
        local.update {
            it.copy(
                step = if (lutId != null) DevelopStep.EDITOR else DevelopStep.PICKER,
                photo = photo, preview = preview, exif = exif, lutId = lutId, strength = strength, graded = null,
            )
        }
        lutId?.let(::grade)
    }

    private fun closePhoto() {
        downloadJob?.cancel()
        gradeJob?.cancel()
        rawJob?.cancel()
        decoded = null
        rawExif = null
        original = null
        base = null
        pickerBase = null
        synchronized(lutPreviews) { lutPreviews.clear() }
        library.editingKey = null
        saved.remove<String>(KEY_PHOTO)
        saved.remove<String>(KEY_LUT)
        saved.remove<Float>(KEY_STRENGTH)
        saved.remove<Boolean>(KEY_FROM_SHOT)
        local.value = Local()
    }

    companion object {
        /**
         * The stamp for [photo] under [setting]: its capture date (EXIF DateTimeOriginal, else
         * DateTime, else the card's capture date) in the chosen format. `null` when off or undated.
         */
        fun stamp(setting: DateStamp, photo: CardPhoto?, exif: ExifData?): Stamp? {
            if (!setting.enabled || photo == null) return null
            val time = (exif?.dateTimeOriginal ?: exif?.dateTime)?.let(::exifDateTime)
                ?: photo.captured?.let { runCatching { LocalDateTime.of(it.year, it.month, it.day, it.hour, it.minute, it.second) }.getOrNull() }
                ?: return null
            return Stamp(setting.format.format(time), setting.position, exif?.orientation ?: 1)
        }

        /** Long edge of the editor preview. */
        const val PREVIEW_EDGE = 1280

        /** Long edge of the picker's previews. */
        const val PICKER_EDGE = 256

        /** Quiet time after a raw slider move before the preview renders again. */
        const val RAW_DEBOUNCE_MS = 120L

        /** LUT previews rendered at once. */
        const val PREVIEW_JOBS = 2
        private const val KEY_PHOTO = "develop.photo"
        private const val KEY_LUT = "develop.lut"
        private const val KEY_STRENGTH = "develop.strength"
        private const val KEY_FROM_SHOT = "develop.fromShot"
    }
}
