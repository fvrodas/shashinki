package dev.shashinki.app.data.develop

import android.content.ComponentCallbacks2
import dev.shashinki.app.data.ApplicationScope
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.IntervalController
import dev.shashinki.develop.JpegMetadata
import dev.shashinki.develop.NefExif
import dev.shashinki.develop.NefLayout
import dev.shashinki.develop.NefParse
import dev.shashinki.develop.SparseBytes
import dev.shashinki.develop.TiffException
import dev.shashinki.ptp.nikon.CardException
import dev.shashinki.ptp.nikon.CardObject
import dev.shashinki.ptp.nikon.ObjectKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** What the Develop grid shows. */
sealed interface LibraryState {
    /** No camera, or not listed yet. */
    data object Idle : LibraryState

    /** The first listing is running. */
    data object Loading : LibraryState

    /**
     * The card's photos, newest first (by handle, the camera's order). Files whose details are still
     * being read are placeholders ([CardPhoto.loaded] = false); [pending] counts them (L1).
     * [refreshing] is set while the handle list is read again.
     */
    data class Ready(val photos: List<CardPhoto>, val refreshing: Boolean = false, val pending: Int = 0) : LibraryState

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

/** Why a NEF couldn't be developed from its preview. */
sealed class RawException(message: String) : Exception(message) {
    /** The file isn't a NEF the app can read. */
    class NotNef(reason: String) : RawException("not a readable NEF: $reason")

    /** The NEF has no embedded JPEG preview. */
    class NoPreview(name: String) : RawException("$name has no embedded preview")
}

/** Card reads are paused while an interval runs (D41). */
class LibraryPausedException : Exception("card reads are paused while an interval runs")

/**
 * The card as the Develop tab sees it: the listing, thumbnails and downloaded originals, all in
 * memory (D44). Everything is dropped when the camera disconnects. While an interval runs, no card
 * reads are made (D41): cached thumbnails and originals still serve, and the listing catches up
 * when the run ends.
 *
 * Listing is progressive (L1): one GetObjectHandles shows placeholder tiles at once, then a loader
 * reads each file's ObjectInfo (about 260 ms each on the D70 ✅), visible tiles first, and fills
 * them in. Details already read are kept for the session, so a refresh reads only new handles.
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

    /** EXIF Orientation per photo key, read from each file's head for the grid. */
    private val orientations = ConcurrentHashMap<String, Int>()
    private val originals = ByteLru(maxEntries = ORIGINALS)
    private val listLock = Mutex()

    /** Every handle on the card, newest first. */
    private var handles: List<Long> = emptyList()

    /** ObjectInfo read so far (kept for the session). */
    private val infos = HashMap<Long, CardObject>()

    /** Handles that aren't photo tiles: folders, other files, or gone. */
    private val skipped = HashSet<Long>()

    /** Handles the screen shows now; read first. */
    private var priority: List<Long> = emptyList()
    private var loader: Job? = null
    private var refreshWhenResumed = false
    private var listed = false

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

    /**
     * Reads the card's handle list again (one request) and shows it at once; details of new handles
     * are then read in the background. While paused, it is deferred until the run ends.
     */
    suspend fun refresh() {
        listLock.withLock {
            if (!connected) return
            if (paused.value) {
                refreshWhenResumed = true
                return
            }
            _state.update { if (it is LibraryState.Ready) it.copy(refreshing = true) else LibraryState.Loading }
            val next: LibraryState? = try {
                val fresh = repository.objectHandles().sortedDescending()
                handles = fresh
                val present = fresh.toHashSet()
                infos.keys.retainAll(present)
                skipped.retainAll(present)
                listed = true
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: CardException.NoCard) {
                LibraryState.NoCard
            } catch (_: CardException.NotSupported) {
                LibraryState.Unsupported
            } catch (e: Exception) {
                if (connected) LibraryState.Failed(e) else LibraryState.Idle
            }
            if (next != null) {
                _state.value = next
                return
            }
            publish()
        }
        startLoader()
    }

    /**
     * The tile for a file the camera just added ([handle] from ObjectAdded), once its details are
     * read, or `null` after [timeoutMs]. A NEF+JPEG shot reports two files: a lone NEF tile waits up
     * to [pairMs] for its JPEG (the pair's tile), and so does a JPEG when [waitForRaw] is set, so
     * that raw development sees the NEF (D49).
     */
    suspend fun awaitPhoto(
        handle: Long,
        waitForRaw: Boolean = false,
        timeoutMs: Long = AWAIT_TIMEOUT_MS,
        pairMs: Long = PAIR_SETTLE_MS,
    ): CardPhoto? {
        fun tile(): CardPhoto? = (state.value as? LibraryState.Ready)?.photos
            ?.firstOrNull { it.loaded && (it.handle == handle || it.rawHandle == handle) }
        fun paired(p: CardPhoto) = p.kind == ObjectKind.JPEG && p.rawHandle != null
        val found = withTimeoutOrNull(timeoutMs) { state.first { tile() != null }.let { tile() } } ?: return null
        val waitPair = !paired(found) && (found.kind == ObjectKind.RAW || waitForRaw)
        if (!waitPair) return found
        return withTimeoutOrNull(pairMs) { state.first { tile()?.let(::paired) == true }.let { tile() } } ?: tile() ?: found
    }

    /** Tells the library which tiles are on screen, so their details are read first. */
    fun prioritize(visible: List<Long>) {
        priority = visible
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

    /**
     * [photo]'s EXIF Orientation (1..8), so its camera thumbnail can be turned upright. Read with
     * one small GetPartialObject of the file's head ([ORIENTATION_HEAD]; the tag sits in the first
     * few hundred bytes of a D70 JPEG or NEF) and kept for the session. 1 when the tag is missing,
     * the camera can't read ranges, while paused, or if the read fails.
     */
    suspend fun orientation(photo: CardPhoto): Int {
        orientations[photo.key]?.let { return it }
        if (!photo.loaded || paused.value || !connected || !repository.canReadRanges || photo.size <= 0) return 1
        val head = try {
            repository.readRange(photo.handle, 0, minOf(ORIENTATION_HEAD, photo.size))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return 1
        }
        val value = JpegMetadata.orientation(SparseBytes(photo.size).also { it.add(0, head) }) ?: 1
        orientations[photo.key] = value
        return value
    }

    /** Whether [photo]'s original is already in memory. */
    fun isDownloaded(photo: CardPhoto): Boolean = photo.key in originals

    /**
     * Downloads [photo]'s original into memory, with progress. The last [ORIGINALS] originals are
     * kept, so going back and forth doesn't download again. Cancelling the collector drops the
     * partial buffer. If an interval starts meanwhile, the download stops with
     * [LibraryPausedException] after the chunk in flight.
     *
     * For a lone NEF the "original" is its embedded JPEG preview with the NEF's EXIF (D47): only
     * the NEF's head and the preview's bytes are read when the camera offers GetPartialObject.
     */
    fun download(photo: CardPhoto): Flow<DownloadState> = flow {
        originals[photo.key]?.let {
            emit(DownloadState.Done(it))
            return@flow
        }
        if (paused.value) throw LibraryPausedException()
        val progress: suspend (Long, Long) -> Unit = { received, total -> emit(DownloadState.Progress(received, total)) }
        val bytes = if (photo.kind == ObjectKind.RAW) nefPreview(photo, progress) else whole(photo, progress)
        originals.put(photo.key, bytes)
        emit(DownloadState.Done(bytes))
    }

    /**
     * Downloads the whole NEF holding [photo]'s raw data (stage B), with progress; kept like the
     * originals. @throws IllegalArgumentException if the photo has no raw data
     */
    fun downloadRaw(photo: CardPhoto): Flow<DownloadState> = flow {
        val handle = requireNotNull(photo.rawHandle) { "${photo.filename} has no raw data" }
        val key = "raw:$handle:${photo.rawSize}"
        originals[key]?.let {
            emit(DownloadState.Done(it))
            return@flow
        }
        if (paused.value) throw LibraryPausedException()
        val bytes = whole(handle, photo.rawSize) { received, total -> emit(DownloadState.Progress(received, total)) }
        originals.put(key, bytes)
        emit(DownloadState.Done(bytes))
    }

    /** The whole file. */
    private suspend fun whole(photo: CardPhoto, progress: suspend (Long, Long) -> Unit): ByteArray = whole(photo.handle, photo.size, progress)

    private suspend fun whole(handle: Long, size: Long, progress: suspend (Long, Long) -> Unit): ByteArray {
        var buf = ByteArray(size.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        var received = 0L
        repository.download(handle, size).collect { chunk ->
            val end = chunk.offset + chunk.bytes.size
            val total = maxOf(chunk.total, end)
            if (total > buf.size) buf = buf.copyOf(total.toInt())
            chunk.bytes.copyInto(buf, chunk.offset.toInt())
            received = maxOf(received, end)
            progress(received, total)
            if (paused.value && received < total) throw LibraryPausedException()
        }
        return if (received < buf.size) buf.copyOf(received.toInt()) else buf
    }

    /**
     * A NEF's embedded preview as a JPEG with the NEF's EXIF. Reads the head, then only the ranges
     * the TIFF structure points at; progress covers the preview. Without GetPartialObject the whole
     * NEF is downloaded and sliced in memory.
     */
    private suspend fun nefPreview(photo: CardPhoto, progress: suspend (Long, Long) -> Unit): ByteArray {
        val size = photo.size
        val source = if (repository.canReadRanges) {
            SparseBytes(size).also { it.add(0, repository.readRange(photo.handle, 0, minOf(NEF_HEAD, size))) }
        } else {
            SparseBytes.of(whole(photo, progress))
        }
        suspend fun load(offset: Long, length: Int) {
            if (paused.value) throw LibraryPausedException()
            val want = minOf(maxOf(length.toLong(), NEF_MIN_FETCH), size - offset)
            source.add(offset, repository.readRange(photo.handle, offset, want))
        }

        var parsed = NefLayout.parse(source)
        var rounds = 0
        while (parsed is NefParse.NeedMore) {
            if (++rounds > NEF_MAX_ROUNDS) throw RawException.NotNef("too many reads")
            load(parsed.offset, parsed.length)
            parsed = NefLayout.parse(source)
        }
        val layout = when (parsed) {
            is NefParse.Parsed -> parsed.layout
            is NefParse.Invalid -> throw RawException.NotNef(parsed.reason)
            is NefParse.NeedMore -> error("unreachable")
        }
        val preview = layout.preview ?: throw RawException.NoPreview(photo.filename)
        val length = preview.dataLength
        if (!source.has(preview.dataOffset, length.toInt())) {
            repository.downloadRange(photo.handle, preview.dataOffset, length).collect { c ->
                source.add(preview.dataOffset + c.offset, c.bytes)
                val received = c.offset + c.bytes.size
                progress(received, length)
                if (paused.value && received < length) throw LibraryPausedException()
            }
        } else {
            progress(length, length)
        }
        val jpeg = source.bytes(preview.dataOffset, length.toInt())

        var exif: ByteArray? = null
        rounds = 0
        while (rounds++ < NEF_MAX_ROUNDS) {
            try {
                exif = NefExif.app1(source)
                break
            } catch (e: TiffException.Missing) {
                load(e.offset, e.length)
            } catch (_: TiffException.Malformed) {
                break // a preview without camera details is still a photo
            }
        }
        return exif?.let {
            try {
                JpegMetadata.splice(jpeg, it)
            } catch (_: IllegalArgumentException) {
                throw RawException.NoPreview(photo.filename)
            }
        } ?: jpeg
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
                orientations.clear()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> originals.retainOnly(editingKey)
        }
    }

    /** Memory held, for tests and the debug report. */
    val heldBytes: Long get() = thumbs.totalBytes + originals.totalBytes

    /** Number of originals held. */
    val heldOriginals: Int get() = originals.size

    private suspend fun clear() {
        loader?.cancel()
        listLock.withLock {
            handles = emptyList()
            infos.clear()
            skipped.clear()
            priority = emptyList()
            refreshWhenResumed = false
            listed = false
            thumbs.clear()
            orientations.clear()
            originals.clear()
            editingKey = null
            _state.value = LibraryState.Idle
        }
    }

    /** A new file: a placeholder at the top at once; its details follow (after the run, if paused). */
    private suspend fun onObjectAdded(handle: Long) {
        listLock.withLock {
            if (!listed || handle in handles) return
            handles = (handles + handle).sortedDescending()
            priority = listOf(handle) + priority
            publish()
        }
        startLoader()
    }

    /** After a run: list again if a refresh was asked for, else read the details that waited. */
    private suspend fun catchUp() {
        val again = listLock.withLock {
            refreshWhenResumed.also { refreshWhenResumed = false } || !listed
        }
        if (again) refresh() else startLoader()
    }

    /** Must hold [listLock]. */
    private fun publish() {
        val loaded = handles.mapNotNull { h -> infos[h]?.takeIf { h !in skipped } }
        val tiles = CardPhoto.from(loaded).associateBy { it.handle }
        var pending = 0
        val photos = handles.mapNotNull { h ->
            when {
                h in skipped -> null
                h in infos -> tiles[h] // null when folded into a NEF+JPEG pair, or not a photo
                else -> CardPhoto.pending(h).also { pending++ }
            }
        }
        _state.value = LibraryState.Ready(photos, refreshing = false, pending = pending)
    }

    private fun startLoader() {
        if (loader?.isActive == true) return
        loader = scope.launch { loadDetails() }
    }

    /** Reads ObjectInfo for placeholders, one at a time, visible ones first, until none are left. */
    private suspend fun loadDetails() {
        while (true) {
            val handle = listLock.withLock {
                if (paused.value || !connected) return
                val waiting = { h: Long -> h !in infos && h !in skipped }
                priority.firstOrNull { it in handles && waiting(it) } ?: handles.firstOrNull(waiting)
            } ?: return
            val obj = try {
                repository.objectInfo(handle)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // gone, refused, or the link dropped (the repository handles that)
            }
            listLock.withLock {
                if (handle !in handles) return@withLock
                if (obj == null || obj.info.isAssociation || obj.kind == ObjectKind.OTHER) skipped += handle
                if (obj != null) infos[handle] = obj
                publish()
            }
        }
    }

    companion object {
        /** Thumbnails kept in memory: about 4 MB (a D70 thumbnail is ~5–10 KB). */
        const val THUMB_BYTES = 4L * 1024 * 1024

        /** Bytes read from a file's head for its Orientation tag. */
        const val ORIENTATION_HEAD = 4L * 1024

        /** Originals kept in memory (~3 MB each from a D70). */
        const val ORIGINALS = 3

        /** How long a new shot may take to reach the grid (its ObjectInfo is read first). */
        const val AWAIT_TIMEOUT_MS = 10_000L

        /** How long a new shot's tile waits for the other half of a NEF+JPEG pair. */
        const val PAIR_SETTLE_MS = 1_500L

        /** A NEF's first read: its IFDs and EXIF sit in the first 35 KB on the D70 ✅. */
        private const val NEF_HEAD = 64L * 1024
        private const val NEF_MIN_FETCH = 16L * 1024
        private const val NEF_MAX_ROUNDS = 24
    }
}
