package dev.shashinki.app.data

import dev.shashinki.ptp.PropForm
import dev.shashinki.develop.NefLayout
import dev.shashinki.develop.NefParse
import dev.shashinki.develop.SparseBytes
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpProtocolException
import dev.shashinki.ptp.PtpResponseException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.android.UsbMode
import dev.shashinki.ptp.nikon.CaptureResult
import dev.shashinki.ptp.nikon.CardException
import dev.shashinki.ptp.nikon.CardObject
import dev.shashinki.ptp.nikon.DownloadChunk
import dev.shashinki.ptp.nikon.DownloadMethod
import dev.shashinki.ptp.nikon.ExposureFormat
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Nikon
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.ObjectKind
import dev.shashinki.ptp.nikon.fake.FakeCamera
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.TimeSource
import kotlin.time.measureTimedValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The single owner of the [NikonCamera]. It follows attached devices, connects automatically when
 * it can, and exposes the connection as [state]. Camera operations go through here so a lost link
 * is noticed in one place.
 */
@Singleton
class CameraRepository @Inject constructor(
    private val link: CameraLink,
    private val config: NikonCamera.Config,
    @ApplicationScope private val scope: CoroutineScope,
    private val demoCamera: DemoCamera = DemoCamera { FakeCamera() },
) {
    private val _state = MutableStateFlow<CameraState>(CameraState.NoCamera)
    val state: StateFlow<CameraState> = _state.asStateFlow()

    private val _objectsAdded = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    /** Handles of files the camera reports as added to the card (ObjectAdded), e.g. after a shot. */
    val objectsAdded: SharedFlow<Long> = _objectsAdded.asSharedFlow()

    private val _bodyShots = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    /**
     * Handles of files added while the app wasn't capturing: shots taken with the camera body's
     * own shutter button (D49). An ObjectAdded during [capture], or within [APP_SHOT_GRACE_MS]
     * after it, belongs to the app's shot (a NEF+JPEG shot reports its second file late).
     */
    val bodyShots: SharedFlow<Long> = _bodyShots.asSharedFlow()

    @Volatile private var appCaptures = 0

    /** [NikonCamera.Config.clock] time until which ObjectAdded still belongs to the last app capture. */
    @Volatile private var appShotUntilMs = Long.MIN_VALUE

    private val lock = Mutex()
    private var camera: NikonCamera? = null
    private var current: AttachedCamera? = null // null while in demo mode
    private var eventsJob: Job? = null

    /** The open camera, for collaborators such as the interval controller. */
    val openCamera: NikonCamera? get() = camera

    init {
        scope.launch { link.attached.collect { onDevicesChanged(it) } }
        scope.launch {
            link.detached.collect { key -> if (key == current?.key) closeCamera(CameraState.Lost) }
        }
    }

    /** Connects to the attached camera shown on the Connect screen, asking for USB access first if needed. */
    suspend fun connectAttached() {
        val target = when (val now = _state.value) {
            is CameraState.NeedsPermission -> now.camera
            is CameraState.Available -> now.camera
            else -> return
        }
        if (link.requestPermission(target)) {
            connect(target)
        } else {
            _state.value = CameraState.NeedsPermission(target, denied = true)
        }
    }

    /** Re-checks attached devices, e.g. after an error or when the app is launched by an attach intent. */
    suspend fun retry() {
        link.refresh()
        lock.withLock { if (camera == null) _state.value = CameraState.NoCamera }
        onDevicesChanged(link.attached.value)
    }

    /** Re-reads attached devices, e.g. when an attach intent reaches the running activity. */
    fun refreshDevices() = link.refresh()

    /** Opens an emulated D70. */
    suspend fun connectDemo() = lock.withLock {
        if (camera != null) return@withLock
        _state.value = CameraState.Connecting(DEMO_NAME)
        val fake = withContext(Dispatchers.Default) { demoCamera.create() }
        openAndRead(null) { NikonCamera.open(fake, fake.pid, config) }
    }

    suspend fun disconnect() {
        closeCamera(CameraState.NoCamera)
        onDevicesChanged(link.attached.value, autoConnect = false)

    }

    suspend fun refreshExposure() {
        val cam = camera ?: return
        guard {
            val exposure = cam.readExposure()
            updateConnected { it.copy(exposure = exposure) }
        }
        refreshFrames(cam)
    }

    /** Sets [kind] and re-reads the whole exposure (the mode or other values may follow). */
    suspend fun setExposure(kind: Kind, raw: Long) {
        val cam = camera ?: return
        guard {
            try {
                cam.setExposure(kind, raw)
            } finally {
                val exposure = cam.readExposure()
                updateConnected { it.copy(exposure = exposure) }
            }
        }
    }

    /** Takes one photo. Throws typed capture errors for the UI to show. */
    suspend fun capture(): CaptureResult {
        val cam = camera ?: throw PtpTransportException("camera disconnected")
        val exposure = (state.value as? CameraState.Connected)?.exposure
        updateConnected { it.copy(busy = true) }
        synchronized(this) { appCaptures++ }
        return try {
            guard { cam.capture(exposure?.shutter ?: kotlin.time.Duration.ZERO) }
        } finally {
            synchronized(this) {
                appCaptures--
                appShotUntilMs = config.clock.nowMs() + APP_SHOT_GRACE_MS
            }
            updateConnected { it.copy(busy = false) }
            if (camera === cam) refreshFrames(cam)
        }
    }

    // ---- Card (read-only; Develop tab) ----------------------------------------------------

    /** Lists the card's files, newest first. Throws [CardException]s for the caller to show. */
    suspend fun listObjects(): List<CardObject> = guard { connected().listObjects() }

    /** The card's object handles (one request; folders included). */
    suspend fun objectHandles(): List<Long> = guard { connected().objectHandles() }

    /** One file's ObjectInfo. */
    suspend fun objectInfo(handle: Long): CardObject = guard { CardObject(handle, connected().objectInfo(handle)) }

    /** A file's thumbnail, or `null` if the camera sends none. */
    suspend fun thumbnail(handle: Long): ByteArray? = guard { connected().thumbnail(handle) }

    /**
     * Downloads a file in chunks (see [NikonCamera.download]). A lost link closes the camera, as
     * for any other operation.
     */
    fun download(handle: Long, size: Long): Flow<DownloadChunk> = flow {
        val cam = connected()
        guard { cam.download(handle, size).collect { emit(it) } }
    }

    /** Whether the camera can send parts of a file (GetPartialObject), e.g. just a NEF's preview. */
    val canReadRanges: Boolean get() = camera?.downloadMethod == DownloadMethod.PARTIAL

    /** Downloads part of a file in chunks (see [NikonCamera.downloadRange]). */
    fun downloadRange(handle: Long, offset: Long, length: Long): Flow<DownloadChunk> = flow {
        val cam = connected()
        guard { cam.downloadRange(handle, offset, length).collect { emit(it) } }
    }

    /** Reads part of a file into one array. */
    suspend fun readRange(handle: Long, offset: Long, length: Long): ByteArray = guard { connected().readRange(handle, offset, length) }

    private fun connected(): NikonCamera = camera ?: throw PtpTransportException("camera disconnected")

    /**
     * A plain-text report of the camera's identity and shutter properties, with every raw value the
     * camera offers and the label the app gives it, for checking a body's encoding (e.g. the D70's
     * fast speeds). `null` when no camera is open.
     */
    suspend fun cameraDetails(): String? {
        val cam = camera ?: return null
        return guard {
            buildString {
                val info = cam.info
                appendLine("Model: ${cam.model} (PID 0x%04X)".format(cam.pid))
                appendLine("Firmware: ${info.deviceVersion.ifEmpty { "?" }}")
                appendLine("Vendor extension: 0x%X v%d".format(info.vendorExtensionId, info.vendorExtensionVersion))
                appendLine("Shutter property in use: 0x%04X".format(cam.propFor(Kind.SHUTTER)))
                for (code in listOf(Nikon.PROP_EXPOSURE_TIME, Nikon.PROP_NIKON_SHUTTER)) {
                    appendLine()
                    if (!info.supportsProp(code)) {
                        appendLine("0x%04X: not advertised".format(code))
                        continue
                    }
                    try {
                        val d = cam.session.getDevicePropDesc(code)
                        appendLine(
                            "0x%04X: type 0x%04X, %s, current %d (%s)".format(
                                code, d.dataType, if (d.writable) "writable" else "read-only", d.current, ExposureFormat.format(code, d.current),
                            ),
                        )
                        when (val form = d.form) {
                            is PropForm.Enumeration -> {
                                appendLine("  enum of ${form.values.size}, in camera order:")
                                form.values.forEach { v -> appendLine("  $v -> ${ExposureFormat.format(code, v)}") }
                            }
                            is PropForm.Range -> appendLine("  range ${form.min}..${form.max} step ${form.step}")
                            PropForm.None -> appendLine("  no form")
                        }
                    } catch (e: PtpResponseException) {
                        appendLine("0x%04X: read failed (%s)".format(code, e.message))
                    }
                }
                appendLine()
                appendCardReport(cam)
            }.trimEnd()
        }
    }

    /**
     * The card part of [cameraDetails]: advertised object operations, the download method, the
     * first files with their ObjectInfo, and the measured thumbnail and chunk throughput (to check a
     * body before relying on it; Develop plan M2). Reads only; nothing on the card changes.
     */
    private suspend fun StringBuilder.appendCardReport(cam: NikonCamera) {
        appendLine("Card")
        val ops = listOf(
            Ptp.OC_GET_OBJECT_HANDLES to "GetObjectHandles",
            Ptp.OC_GET_OBJECT_INFO to "GetObjectInfo",
            Ptp.OC_GET_THUMB to "GetThumb",
            Ptp.OC_GET_OBJECT to "GetObject",
            Ptp.OC_GET_PARTIAL_OBJECT to "GetPartialObject",
        )
        ops.forEach { (op, name) ->
            appendLine("  0x%04X %s: %s".format(op, name, if (cam.info.supportsOp(op)) "yes" else "no"))
        }
        appendLine("  Download method: ${cam.downloadMethod}")
        val listStart = TimeSource.Monotonic.markNow()
        val objects = try {
            cam.listObjects()
        } catch (e: CardException) {
            appendLine("  Listing failed: ${e.message}")
            return
        } catch (e: PtpResponseException) {
            appendLine("  Listing failed: ${e.message}")
            return
        }
        val kinds = objects.groupingBy { it.kind }.eachCount()
        appendLine("  Files: ${objects.size} (" + ObjectKind.entries.joinToString { "${kinds[it] ?: 0} ${it.name}" } + ")")
        appendLine("  Listing took ${listStart.elapsedNow().inWholeMilliseconds} ms")
        objects.take(DETAIL_OBJECTS).forEach { o ->
            val i = o.info
            appendLine(
                "  %s: format 0x%04X, %d B, thumb 0x%04X %dx%d (%d B), image %dx%d, %s".format(
                    i.filename, i.format, i.compressedSize, i.thumbFormat, i.thumbWidth, i.thumbHeight, i.thumbSize,
                    i.imageWidth, i.imageHeight, i.captureDate.ifEmpty { "no date" },
                ),
            )
        }
        val sample = objects.firstOrNull { it.kind == ObjectKind.JPEG } ?: objects.firstOrNull()
        if (sample != null) appendTiming(cam, sample)
        appendNefReport(cam, objects.firstOrNull { it.kind == ObjectKind.RAW })
    }

    /** Times one GetThumb and one GetPartialObject of up to 512 KB. */
    private suspend fun StringBuilder.appendTiming(cam: NikonCamera, sample: CardObject) {
        try {
            val (thumb, thumbTime) = TimeSource.Monotonic.measureTimedValue { cam.thumbnail(sample.handle) }
            appendLine("  GetThumb ${sample.filename}: ${thumb?.size ?: 0} B in ${thumbTime.inWholeMilliseconds} ms")
            if (cam.downloadMethod == DownloadMethod.PARTIAL) {
                val want = minOf(sample.size, PROBE_BYTES)
                val (bytes, time) = TimeSource.Monotonic.measureTimedValue {
                    cam.session.getPartialObject(sample.handle, 0, want).size
                }
                val kbps = if (time.inWholeMilliseconds > 0) bytes * 1000L / 1024 / time.inWholeMilliseconds else 0
                appendLine("  GetPartialObject $bytes B in ${time.inWholeMilliseconds} ms ($kbps KB/s)")
            }
        } catch (e: PtpResponseException) {
            appendLine("  Timing failed: ${e.message}")
        } catch (e: CardException) {
            appendLine("  Timing failed: ${e.message}")
        }
    }

    /**
     * The NEF part of [cameraDetails] (RAW plan R1): the first NEF's layout (thumbnail, embedded
     * preview, raw strip, MakerNote), read from its head and then only the ranges the parser asks
     * for, so the probe costs kilobytes, not the whole file.
     */
    private suspend fun StringBuilder.appendNefReport(cam: NikonCamera, nef: CardObject?) {
        appendLine()
        if (nef == null) {
            appendLine("NEF: none on the card")
            return
        }
        appendLine("NEF ${nef.filename} (${nef.size} B, format 0x%04X)".format(nef.info.format))
        if (cam.downloadMethod != DownloadMethod.PARTIAL) {
            appendLine("  Not probed: needs GetPartialObject (0x101B)")
            return
        }
        val source = SparseBytes(nef.size)
        var requests = 0
        suspend fun fetch(offset: Long, length: Long) {
            val want = minOf(length, nef.size - offset)
            if (want <= 0) return
            requests++
            source.add(offset, cam.session.getPartialObject(nef.handle, offset, want))
        }
        try {
            fetch(0, NEF_HEAD)
            repeat(NEF_MAX_REQUESTS) {
                when (val r = NefLayout.parse(source)) {
                    is NefParse.Parsed -> {
                        r.layout.describe().lines().forEach { appendLine("  $it") }
                        appendLine("  Read ${source.loaded} B in $requests requests")
                        return
                    }
                    is NefParse.Invalid -> {
                        appendLine("  Not a NEF: ${r.reason}")
                        return
                    }
                    is NefParse.NeedMore -> fetch(r.offset, maxOf(r.length.toLong(), NEF_MIN_FETCH))
                }
            }
            appendLine("  Gave up after $requests requests (${source.loaded} B)")
        } catch (e: PtpResponseException) {
            appendLine("  Probe failed: ${e.message}")
        } catch (e: CardException) {
            appendLine("  Probe failed: ${e.message}")
        } catch (e: IllegalArgumentException) {
            appendLine("  Probe failed: the camera sent more than asked (${e.message})")
        }
    }

    /**
     * Runs a camera operation. A transport-level failure means the link is gone: the camera is
     * closed and the state becomes [CameraState.Failed]. Other errors are rethrown for the caller.
     */
    suspend fun <T> guard(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is PtpTransportException || e is PtpProtocolException) closeCamera(CameraState.Failed(e, current))
        throw e
    }

    private suspend fun onDevicesChanged(devices: List<AttachedCamera>, autoConnect: Boolean = true) {
        val target = lock.withLock {
            val now = _state.value
            if (camera != null || now is CameraState.Connecting) {
                // The connected device vanished without a detach broadcast.
                val cur = current
                if (cur != null && devices.none { it.key == cur.key }) closeLocked(CameraState.Lost)
                return@withLock null
            }
            // After a failure, stay on the error for that device until retry() clears it.
            if (now is CameraState.Failed && now.camera != null && devices.any { it.key == now.camera.key }) {
                return@withLock null
            }
            val ptp = devices.firstOrNull { it.mode == UsbMode.PTP }
            val mass = devices.firstOrNull { it.mode == UsbMode.MASS_STORAGE }
            when {
                ptp == null && mass != null -> null.also { _state.value = CameraState.MassStorage(mass) }
                // Keep showing "disconnected" until something is plugged in again.
                ptp == null -> null.also { if (now !is CameraState.Lost) _state.value = CameraState.NoCamera }
                !link.hasPermission(ptp) -> null.also { _state.value = CameraState.NeedsPermission(ptp) }
                autoConnect -> ptp
                else -> null.also { _state.value = CameraState.Available(ptp) }
            }
        }
        if (target != null) connect(target)
    }

    private suspend fun connect(target: AttachedCamera) = lock.withLock {
        if (camera != null) return@withLock
        _state.value = CameraState.Connecting(target.name)
        openAndRead(target) { link.open(target) }
    }

    /** Must hold [lock]. */
    private suspend fun openAndRead(target: AttachedCamera?, open: suspend () -> NikonCamera) {
        val cam = try {
            open()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = CameraState.Failed(e, target)
            return
        }
        camera = cam
        current = target
        eventsJob = watchPropertyChanges(cam)
        val info = CameraInfo(
            model = if (target == null) DEMO_NAME else cam.model,
            verified = cam.knownModel?.verified == true,
            demo = target == null,
            captureMethod = cam.captureMethod,
            completionMethod = cam.completionMethod,
        )
        _state.value = CameraState.Connected(info, exposure = null)
        try {
            val exposure = cam.readExposure()
            updateConnected { it.copy(exposure = exposure) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            closeLocked(CameraState.Failed(e, target))
            return
        }
        refreshFrames(cam)
    }

    /**
     * Re-reads the card's free space for the LCD. It's only a readout: a failure keeps the last
     * value, and a lost link is noticed by the next real operation.
     */
    private suspend fun refreshFrames(cam: NikonCamera) {
        val frames = try {
            cam.freeImages()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        updateConnected { it.copy(framesLeft = frames) }
    }

    private suspend fun closeCamera(next: CameraState) = lock.withLock { closeLocked(next) }

    /** Closes before publishing [next], so observers never see a state while the interface is still claimed. */
    private suspend fun closeLocked(next: CameraState) {
        val cam = camera
        camera = null
        current = null
        eventsJob?.cancel()
        eventsJob = null
        try {
            cam?.close()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The device is usually gone already; nothing more to release.
        }
        _state.value = next
    }

    /**
     * Re-reads the exposure when the camera reports a changed property (e.g. the mode dial was
     * turned), and forwards ObjectAdded handles to [objectsAdded] (and [bodyShots]).
     */
    @OptIn(FlowPreview::class)
    private fun watchPropertyChanges(cam: NikonCamera): Job = scope.launch {
        launch {
            cam.events
                .filter { it.code == Ptp.EC_OBJECT_ADDED }
                .collect { ev ->
                    val handle = ev.params.firstOrNull() ?: return@collect
                    _objectsAdded.emit(handle)
                    if (isBodyShot()) _bodyShots.emit(handle)
                }
        }
        cam.events
            .filter { it.code == Ptp.EC_DEVICE_PROP_CHANGED }
            .debounce(PROP_CHANGE_DEBOUNCE_MS)
            .collect {
                try {
                    if (camera === cam) refreshExposure()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // guard() already handled link failures; others just mean a stale display.
                }
            }
    }

    private fun isBodyShot(): Boolean = synchronized(this) { appCaptures == 0 && config.clock.nowMs() >= appShotUntilMs }

    private fun updateConnected(transform: (CameraState.Connected) -> CameraState.Connected) =
        _state.update { if (it is CameraState.Connected) transform(it) else it }

    companion object {
        const val DEMO_NAME = "D70 (demo)"
        private const val PROP_CHANGE_DEBOUNCE_MS = 300L
        const val APP_SHOT_GRACE_MS = 2_000L
        private const val DETAIL_OBJECTS = 5
        private const val PROBE_BYTES = 512L * 1024
        private const val NEF_HEAD = 64L * 1024
        private const val NEF_MIN_FETCH = 16L * 1024
        private const val NEF_MAX_REQUESTS = 16
    }
}
