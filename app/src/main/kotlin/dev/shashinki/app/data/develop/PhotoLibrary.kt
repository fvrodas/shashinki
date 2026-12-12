package dev.shashinki.app.data.develop

import android.content.ComponentCallbacks2
import dev.shashinki.app.data.ApplicationScope
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.IntervalController
import dev.shashinki.ptp.nikon.CardException
import dev.shashinki.ptp.nikon.CardObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** What the Develop grid shows. */
sealed interface LibraryState {
    /** No camera, or not listed yet. */
    data object Idle : LibraryState

    /** The first listing is running. */
    data object Loading : LibraryState

    /** The card's photos, newest first. [refreshing] is set while a re-listing runs. */
    data class Ready(val photos: List<CardPhoto>, val refreshing: Boolean = false) : LibraryState

    /** No card in the camera. */
    data object NoCard : LibraryState

    /** The camera can't list or send pictures. */
    data object Unsupported : LibraryState

    /** The listing failed. */
    data class Failed(val error: Throwable) : LibraryState
}

/** Progress of one photo's download. */
sealed interface DownloadState {
    data class Progress(val received: Long, val total: Long) : DownloadState {
        val fraction: Float get() = if (total > 0) (received.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    /** The whole original JPEG, in memory. */
    class Done(val bytes: ByteArray) : DownloadState
}

/** Card reads are paused while an interval runs (D41). */
class LibraryPausedException : Exception("card reads are paused while an interval runs")

/**
 * The card as the Develop tab sees it: the listing, thumbnails and downloaded originals, all in
 * memory (D44). Everything is dropped when the camera disconnects. While an interval runs, no card
 * reads are made (D41): cached thumbnails and originals still serve, and the listing catches up
 * when the run ends.
 */
@Singleton
class PhotoLibrary(
    private val repository: CameraRepository,
    intervalRunning: Flow<Boolean>,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(
        repository: CameraRepository,
        interval: IntervalController,
        @ApplicationScope scope: CoroutineScope,
    ) : this(repository, interval.progress.map { it.running }, scope)

    private val _state = MutableStateFlow<LibraryState>(LibraryState.Idle)
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    /** `true` while an interval runs: no card reads (D41). */
    val paused: StateFlow<Boolean> = intervalRunning.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)

    private val thumbs = ByteLru(maxBytes = THUMB_BYTES)
    private val originals = ByteLru(maxEntries = ORIGINALS)
    private val listLock = Mutex()
    private var objects: List<CardObject> = emptyList()
    private val pendingAdded = LinkedHashSet<Long>()
    private var refreshWhenResumed = false

    /** The photo being developed: kept when memory runs low. */
    @Volatile
    var editingKey: String? = null

    private val connected get() = repository.state.value is CameraState.Connected

    init {
        scope.launch {
            repository.state.map { it is CameraState.Connected }.distinctUntilChanged().collect { on ->
                if (on) refresh() else clear()
            }
        }
        scope.launch { repository.objectsAdded.collect(::onObjectAdded) }
        scope.launch {
            paused.drop(1).filter { !it }.collect { catchUp() }
        }
    }

    /** Lists the card again. While paused, the listing is deferred until the run ends. */
    suspend fun refresh() = listLock.withLock {
        if (!connected) return@withLock
        if (paused.value) {
            refreshWhenResumed = true
            return@withLock
        }
        _state.update { if (it is LibraryState.Ready) it.copy(refreshing = true) else LibraryState.Loading }
        _state.value = try {
            objects = repository.listObjects()
            pendingAdded.clear()
            LibraryState.Ready(CardPhoto.from(objects))
        } catch (e: CancellationException) {
            throw e
        } catch (_: CardException.NoCard) {
            LibraryState.NoCard
        } catch (_: CardException.NotSupported) {
            LibraryState.Unsupported
        } catch (e: Exception) {
            if (connected) LibraryState.Failed(e) else LibraryState.Idle
        }
    }

    /** A cached thumbnail, without any card read. */
    fun cachedThumbnail(photo: CardPhoto): ByteArray? = thumbs[photo.key]

    /**
     * A photo's thumbnail: from memory, else from the camera. `null` when the camera has none,
     * while paused, or if the read fails (a lost link is handled by the repository).
     */
    suspend fun thumbnail(photo: CardPhoto): ByteArray? {
        thumbs[photo.key]?.let { return it }
        if (paused.value || !connected) return null
        val bytes = try {
            repository.thumbnail(photo.handle)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        thumbs.put(photo.key, bytes)
        return bytes
    }

    /** Whether [photo]'s original is already in memory. */
    fun isDownloaded(photo: CardPhoto): Boolean = photo.key in originals

    /**
     * Downloads [photo]'s original into memory, with progress. The last [ORIGINALS] originals are
     * kept, so going back and forth doesn't download again. Cancelling the collector drops the
     * partial buffer. If an interval starts meanwhile, the download stops with
     * [LibraryPausedException] after the chunk in flight.
     */
    fun download(photo: CardPhoto): Flow<DownloadState> = flow {
        originals[photo.key]?.let {
            emit(DownloadState.Done(it))
            return@flow
        }
        if (paused.value) throw LibraryPausedException()
        var buf = ByteArray(photo.size.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        var received = 0L
        repository.download(photo.handle, photo.size).collect { chunk ->
            val end = chunk.offset + chunk.bytes.size
            val total = maxOf(chunk.total, end)
            if (total > buf.size) buf = buf.copyOf(total.toInt())
            chunk.bytes.copyInto(buf, chunk.offset.toInt())
            received = maxOf(received, end)
            emit(DownloadState.Progress(received, total))
            if (paused.value && received < total) throw LibraryPausedException()
        }
        if (received < buf.size) buf = buf.copyOf(received.toInt())
        originals.put(photo.key, buf)
        emit(DownloadState.Done(buf))
    }

    /**
     * Frees memory when the system asks: from [ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW]
     * (or when the UI is hidden) every original but the one being edited; at
     * [ComponentCallbacks2.TRIM_MEMORY_COMPLETE] everything, thumbnails included.
     */
    @Suppress("DEPRECATION") // the level constants are deprecated on new APIs but still delivered on old ones
    fun onTrimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                originals.clear()
                thumbs.clear()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> originals.retainOnly(editingKey)
        }
    }

    /** Memory held, for tests and the debug report. */
    val heldBytes: Long get() = thumbs.totalBytes + originals.totalBytes

    /** Number of originals held. */
    val heldOriginals: Int get() = originals.size

    private suspend fun clear() = listLock.withLock {
        objects = emptyList()
        pendingAdded.clear()
        refreshWhenResumed = false
        thumbs.clear()
        originals.clear()
        editingKey = null
        _state.value = LibraryState.Idle
    }

    private suspend fun onObjectAdded(handle: Long) {
        listLock.withLock {
            if (paused.value) {
                pendingAdded += handle
                return
            }
        }
        addObjects(listOf(handle))
    }

    /** After a run: list again if asked to, else read only the files added meanwhile. */
    private suspend fun catchUp() {
        val (refreshAll, handles) = listLock.withLock {
            val r = refreshWhenResumed
            refreshWhenResumed = false
            val h = pendingAdded.toList()
            pendingAdded.clear()
            r to h
        }
        if (refreshAll || _state.value !is LibraryState.Ready) refresh() else if (handles.isNotEmpty()) addObjects(handles)
    }

    /** Reads just the new files' ObjectInfo, which is much cheaper than listing the card again. */
    private suspend fun addObjects(handles: List<Long>) = listLock.withLock {
        if (!connected || _state.value !is LibraryState.Ready) return@withLock
        val added = handles.filter { h -> objects.none { it.handle == h } }.mapNotNull { h ->
            try {
                repository.objectInfo(h)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }.filterNot { it.info.isAssociation }
        if (added.isEmpty()) return@withLock
        objects = (added + objects).sortedWith(
            compareByDescending<CardObject> { it.info.captured }.thenByDescending { it.handle },
        )
        _state.value = LibraryState.Ready(CardPhoto.from(objects))
    }

    companion object {
        /** Thumbnails kept in memory: about 4 MB (a D70 thumbnail is ~5–10 KB). */
        const val THUMB_BYTES = 4L * 1024 * 1024

        /** Originals kept in memory (~3 MB each from a D70). */
        const val ORIGINALS = 3
    }
}
