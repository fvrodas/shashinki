package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.DataReader
import dev.shashinki.ptp.DeviceInfo
import dev.shashinki.ptp.EventSource
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.ObjectInfo
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpException
import dev.shashinki.ptp.PtpProtocolException
import dev.shashinki.ptp.PtpResponseException
import dev.shashinki.ptp.Session
import dev.shashinki.ptp.Transport
import dev.shashinki.ptp.encodeValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The operation [NikonCamera.capture] uses, chosen once from DeviceInfo. */
public enum class CaptureMethod { INITIATE_CAPTURE, NIKON_CAPTURE, NONE }

/** How [NikonCamera.capture] detects that a shot finished, chosen once at open. */
public enum class CompletionMethod { INTERRUPT, CHECK_EVENT, DEVICE_READY, FIXED_WAIT }

/** A PTP event: its code and up to five parameters. */
public data class PtpEvent(val code: Int, val params: List<Long>) {
    internal constructor(c: Container) : this(c.code, c.params)
}

/** Why a shot that probably succeeded could not be confirmed. A warning, not an error. */
public enum class Unconfirmed {
    /** No event path and no DeviceReady: the shot is assumed taken after a fixed wait. */
    ASSUMED_AFTER_WAIT,

    /** No completion event, but the camera reported ready again. */
    CAMERA_READY_AGAIN,

    /** No completion event before the deadline; check the card. */
    TIMED_OUT,
}

/** The outcome of one shot. */
public data class CaptureResult(
    /** The camera reported the new image (ObjectAdded or CaptureComplete). */
    val confirmed: Boolean,
    /** Object handle from ObjectAdded, if any. */
    val objectHandle: Long? = null,
    /** Command → completion. */
    val took: Duration = Duration.ZERO,
    /** Set when [confirmed] is false. */
    val unconfirmed: Unconfirmed? = null,
)

/**
 * An open PTP session to a Nikon body: exposure control, remote capture and read-only card access.
 *
 * Capabilities ([captureMethod], [completionMethod], the shutter property) are resolved once from
 * DeviceInfo at [open]. All transactions are serialized by the [Session], so exposure changes may
 * run while an interval is in progress.
 */
public class NikonCamera private constructor(
    public val session: Session,
    public val info: DeviceInfo,
    /** USB product ID. */
    public val pid: Int,
    private val config: Config,
    private val pump: EventPump?,
) {
    /** Timing knobs. Defaults follow the plan; tests shorten them. */
    public data class Config(
        val pollInterval: Duration = 50.milliseconds,
        /** Added to the shutter time to get the capture deadline. */
        val captureTimeout: Duration = 20.seconds,
        /** Without events or DeviceReady, a shot is assumed done this long after the shutter time. */
        val fixedWait: Duration = 2.seconds,
        val busyRetryDelay: Duration = 1.seconds,
        val eventReadTimeout: Duration = 500.milliseconds,
        val clock: MonotonicClock = MonotonicClock.System,
        val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
        /**
         * Bytes per GetPartialObject in [download]. 512 KB is about half a second on a USB 1.1
         * body, so a capture waits at most that long behind a download.
         */
        val downloadChunk: Int = 512 * 1024,
    )

    /** The entry in the model table, or `null` for an untested body. */
    public val knownModel: NikonModel? = NikonModels.byPid(pid)

    /** The model name the camera reports, falling back to the model table. */
    public val model: String = info.model.ifEmpty { knownModel?.name ?: "Nikon 0x%04X".format(pid) }

    public val captureMethod: CaptureMethod = when {
        info.supportsOp(Ptp.OC_INITIATE_CAPTURE) -> CaptureMethod.INITIATE_CAPTURE
        info.supportsOp(Nikon.OC_CAPTURE) -> CaptureMethod.NIKON_CAPTURE
        else -> CaptureMethod.NONE
    }

    public val completionMethod: CompletionMethod = when {
        pump != null -> CompletionMethod.INTERRUPT
        info.supportsOp(Nikon.OC_CHECK_EVENT) -> CompletionMethod.CHECK_EVENT
        info.supportsOp(Nikon.OC_DEVICE_READY) -> CompletionMethod.DEVICE_READY
        else -> CompletionMethod.FIXED_WAIT
    }

    /** How [download] reads objects on this body. */
    public val downloadMethod: DownloadMethod = when {
        info.supportsOp(Ptp.OC_GET_PARTIAL_OBJECT) -> DownloadMethod.PARTIAL
        info.supportsOp(Ptp.OC_GET_OBJECT) -> DownloadMethod.WHOLE
        else -> DownloadMethod.NONE
    }

    /** Whether the body can list the card ([listObjects]). */
    public val canListObjects: Boolean =
        info.supportsOp(Ptp.OC_GET_OBJECT_HANDLES) && info.supportsOp(Ptp.OC_GET_OBJECT_INFO)

    private val hasCheckEvent = info.supportsOp(Nikon.OC_CHECK_EVENT)
    private val hasDeviceReady = info.supportsOp(Nikon.OC_DEVICE_READY)
    private val clock = config.clock
    private val fallbackEvents = MutableSharedFlow<PtpEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Events from the camera (interrupt endpoint or CheckEvent), e.g. DevicePropChanged to refresh the UI. */
    public val events: SharedFlow<PtpEvent> = (pump?.shared ?: fallbackEvents).asSharedFlow()

    /** Stops the event pump, then closes the session and the transport. */
    public suspend fun close() {
        pump?.stop()
        session.close()
    }

    // ---- Exposure -------------------------------------------------------------------------

    /**
     * The property used for [kind] on this body, or 0 if none. Shutter prefers Nikon's 0xD100
     * (exact num/den) over 0x500D, whose 1/10000 s units can't tell 1/8000 from 1/6400 or 1/5000
     * from 1/4000; the D70 offers both, with all 55 speeds on 0xD100 (✅ D70 fw V2.00).
     */
    public fun propFor(kind: Kind): Int = when (kind) {
        Kind.APERTURE -> Nikon.PROP_F_NUMBER.takeIf(info::supportsProp)
        Kind.SHUTTER -> Nikon.PROP_NIKON_SHUTTER.takeIf(info::supportsProp)
            ?: Nikon.PROP_EXPOSURE_TIME.takeIf(info::supportsProp)
        Kind.ISO -> Nikon.PROP_EXPOSURE_INDEX.takeIf(info::supportsProp)
    } ?: 0

    /**
     * Reads the mode dial, battery, aperture, shutter and ISO. Settings the body doesn't offer
     * come back unsupported, and unreadable ones carry [Lock.Unreadable] instead of failing the read.
     */
    public suspend fun readExposure(): Exposure {
        val mode = if (info.supportsProp(Nikon.PROP_EXPOSURE_PROGRAM)) {
            session.getDevicePropDesc(Nikon.PROP_EXPOSURE_PROGRAM).current
        } else {
            null
        }
        val battery = if (info.supportsProp(Nikon.PROP_BATTERY_LEVEL)) {
            try {
                session.getDevicePropDesc(Nikon.PROP_BATTERY_LEVEL).current
            } catch (_: PtpException) {
                null
            }
        } else {
            null
        }
        val settings = Kind.entries.map { kind ->
            val code = propFor(kind)
            if (code == 0) return@map Setting(kind, 0, null)
            try {
                val desc = session.getDevicePropDesc(code)
                val lock = when {
                    !desc.writable -> Lock.ReadOnly
                    mode != null -> Lock.forMode(kind, mode)
                    else -> null
                }
                Setting(kind, code, desc, lock)
            } catch (e: PtpException) {
                Setting(kind, code, null, Lock.Unreadable, e)
            }
        }
        return Exposure(mode, battery, settings)
    }

    /**
     * Sets [kind] to a raw value the camera offers and returns the value read back afterwards
     * (the camera may adjust it).
     *
     * @throws ExposureException.NotSupported, [ExposureException.Locked], [ExposureException.NotOffered]
     *   or [ExposureException.Refused].
     */
    public suspend fun setExposure(kind: Kind, raw: Long): Long {
        val code = propFor(kind)
        if (code == 0) throw ExposureException.NotSupported(kind)
        val desc = session.getDevicePropDesc(code)
        if (!desc.writable) throw ExposureException.Locked(kind, Lock.ReadOnly)
        if (!desc.allows(raw)) {
            throw ExposureException.NotOffered(kind, raw, Setting(kind, code, desc).values)
        }
        try {
            session.setDevicePropValue(code, encodeValue(desc.dataType, raw))
        } catch (e: PtpResponseException) {
            if (e.code == Nikon.RC_INVALID_STATUS || e.code == Ptp.RC_ACCESS_DENIED) {
                throw ExposureException.Refused(kind, e)
            }
            throw e
        }
        return session.getDevicePropDesc(code).current
    }

    /**
     * How many more pictures fit on the card(s), summed over the inserted cards, or `null` if the
     * camera doesn't support the storage operations, has no card, or doesn't report it.
     * A refused request also gives `null`: this is only a readout, never a reason to fail.
     */
    public suspend fun freeImages(): Long? {
        if (!info.supportsOp(Ptp.OC_GET_STORAGE_IDS) || !info.supportsOp(Ptp.OC_GET_STORAGE_INFO)) return null
        return try {
            // A storage ID whose low 16 bits are zero names an empty slot (ISO 15740 §5.5.2).
            val ids = session.getStorageIds().filter { it and 0xFFFF != 0L }
            val known = ids.mapNotNull { session.getStorageInfo(it).freeImages }
            if (known.isEmpty()) null else known.sum()
        } catch (_: PtpResponseException) {
            null
        }
    }

    // ---- Card -----------------------------------------------------------------------------

    /**
     * Lists the files on the card(s), newest first (by capture date, then handle). Folders are
     * skipped, and so are objects deleted while listing. Read-only: nothing on the card changes.
     *
     * @throws CardException.NotSupported or [CardException.NoCard].
     */
    public suspend fun listObjects(): List<CardObject> {
        val objects = objectHandles().mapNotNull { handle ->
            try {
                CardObject(handle, objectInfo(handle))
            } catch (_: CardException.ObjectGone) {
                null
            }
        }
        return objects
            .filterNot { it.info.isAssociation }
            .sortedWith(compareByDescending<CardObject> { it.info.captured }.thenByDescending { it.handle })
    }

    /**
     * The handles of every object on the card(s), folders included, in the camera's order: one
     * request, where [listObjects] needs one more per file (about 260 ms each on the D70 ✅).
     *
     * @throws CardException.NotSupported or [CardException.NoCard].
     */
    public suspend fun objectHandles(): List<Long> {
        if (!canListObjects) throw CardException.NotSupported()
        if (info.supportsOp(Ptp.OC_GET_STORAGE_IDS)) {
            // A storage ID whose low 16 bits are zero names an empty slot (ISO 15740 §5.5.2).
            val inserted = cardCall(0) { session.getStorageIds() }.filter { it and 0xFFFF != 0L }
            if (inserted.isEmpty()) throw CardException.NoCard()
        }
        return cardCall(0) { session.getObjectHandles() }
    }

    /** Fetches one object's ObjectInfo. @throws CardException.ObjectGone if it no longer exists. */
    public suspend fun objectInfo(handle: Long): ObjectInfo = cardCall(handle) { session.getObjectInfo(handle) }

    /**
     * An object's thumbnail (on Nikon bodies a small JPEG), or `null` when the body sends none.
     *
     * @throws CardException.ObjectGone if the object no longer exists.
     */
    public suspend fun thumbnail(handle: Long): ByteArray? {
        if (!info.supportsOp(Ptp.OC_GET_THUMB)) return null
        return try {
            cardCall(handle) { session.getThumb(handle) }.takeIf { it.isNotEmpty() }
        } catch (e: PtpResponseException) {
            if (e.code == Ptp.RC_NO_THUMBNAIL_PRESENT) null else throw e
        }
    }

    /**
     * Downloads an object of [size] bytes as a cold flow of chunks. With [DownloadMethod.PARTIAL]
     * each chunk is its own transaction, so captures and exposure changes run between chunks and
     * cancelling the collector stops after the chunk in flight, leaving the session usable.
     * [DownloadMethod.WHOLE] emits one chunk.
     *
     * @throws CardException.NotSupported or [CardException.ObjectGone].
     */
    public fun download(handle: Long, size: Long): Flow<DownloadChunk> = flow {
        when (downloadMethod) {
            DownloadMethod.NONE -> throw CardException.NotSupported()
            DownloadMethod.WHOLE -> {
                val bytes = cardCall(handle) { session.getObject(handle) }
                emit(DownloadChunk(0, bytes, bytes.size.toLong()))
            }
            DownloadMethod.PARTIAL -> {
                if (size <= 0) {
                    val bytes = cardCall(handle) { session.getObject(handle) }
                    emit(DownloadChunk(0, bytes, bytes.size.toLong()))
                    return@flow
                }
                emitAll(downloadRange(handle, 0, size))
            }
        }
    }

    /**
     * Downloads `[offset, offset + length)` of an object in chunks (GetPartialObject), as a cold
     * flow like [download]. Each chunk's [DownloadChunk.offset] counts from [offset], and
     * [DownloadChunk.total] is [length]. Used to read only part of a file, e.g. a NEF's embedded
     * preview (RAW plan R2).
     *
     * @throws CardException.NotSupported without GetPartialObject, or [CardException.ObjectGone].
     */
    public fun downloadRange(handle: Long, offset: Long, length: Long): Flow<DownloadChunk> = flow {
        if (downloadMethod != DownloadMethod.PARTIAL) throw CardException.NotSupported()
        var done = 0L
        while (done < length) {
            val want = minOf(config.downloadChunk.toLong(), length - done)
            val bytes = cardCall(handle) { session.getPartialObject(handle, offset + done, want) }
            if (bytes.isEmpty()) throw PtpProtocolException("empty chunk at ${offset + done}")
            val take = if (bytes.size > length - done) bytes.copyOf((length - done).toInt()) else bytes
            emit(DownloadChunk(done, take, length))
            done += take.size
        }
    }

    /** Reads `[offset, offset + length)` of an object into one array (see [downloadRange]). */
    public suspend fun readRange(handle: Long, offset: Long, length: Long): ByteArray {
        val out = ByteArray(length.toInt())
        downloadRange(handle, offset, length).collect { it.bytes.copyInto(out, it.offset.toInt()) }
        return out
    }

    /** Maps card-related response codes to [CardException]s. */
    private suspend fun <T> cardCall(handle: Long, block: suspend () -> T): T = try {
        block()
    } catch (e: PtpResponseException) {
        throw when (e.code) {
            Ptp.RC_INVALID_OBJECT_HANDLE -> CardException.ObjectGone(handle, e)
            Ptp.RC_STORE_NOT_AVAILABLE -> CardException.NoCard(e)
            Ptp.RC_OPERATION_NOT_SUPPORTED -> CardException.NotSupported(e)
            else -> e
        }
    }

    // ---- Capture --------------------------------------------------------------------------

    /**
     * Takes one picture, stored on the camera's card, and waits until the camera reports it or
     * the deadline ([exposure] + [Config.captureTimeout]) passes. An unconfirmed shot is a result
     * with [CaptureResult.unconfirmed] set, not an error.
     *
     * @throws CaptureException for StoreFull, NoCard, NoCapture and OutOfFocus.
     */
    public suspend fun capture(exposure: Duration = Duration.ZERO): CaptureResult {
        when (captureMethod) {
            CaptureMethod.NONE -> throw CaptureException.NoCapture()
            else -> Unit
        }
        pendingEvents() // forget stale events from earlier shots
        val start = clock.nowMs()
        try {
            when (captureMethod) {
                CaptureMethod.INITIATE_CAPTURE -> session.transaction(Ptp.OC_INITIATE_CAPTURE, longArrayOf(0, 0))
                else -> session.transaction(Nikon.OC_CAPTURE, longArrayOf(0xFFFFFFFFL))
            }
        } catch (e: PtpResponseException) {
            throw when (e.code) {
                Ptp.RC_STORE_FULL -> CaptureException.StoreFull(e)
                Ptp.RC_STORE_NOT_AVAILABLE -> CaptureException.NoCard(e)
                Nikon.RC_OUT_OF_FOCUS -> CaptureException.OutOfFocus(e)
                else -> e
            }
        }

        val exposureMs = exposure.inWholeMilliseconds
        val deadline = start + exposureMs + config.captureTimeout.inWholeMilliseconds
        val hasEvents = pump != null || hasCheckEvent
        var confirmed = false
        var handle: Long? = null
        var unconfirmed: Unconfirmed? = null
        while (true) {
            for (ev in pendingEvents()) {
                when (ev.code) {
                    Ptp.EC_OBJECT_ADDED -> {
                        handle = ev.params.firstOrNull()
                        confirmed = true
                    }
                    Ptp.EC_CAPTURE_COMPLETE -> confirmed = true
                    Ptp.EC_STORE_FULL -> throw CaptureException.StoreFull()
                }
            }
            if (confirmed) break
            val elapsed = clock.nowMs() - start
            if (!hasEvents && elapsed >= exposureMs) {
                if (!hasDeviceReady) {
                    if (elapsed >= exposureMs + config.fixedWait.inWholeMilliseconds) {
                        unconfirmed = Unconfirmed.ASSUMED_AFTER_WAIT
                        break
                    }
                } else if (deviceReady() == true) {
                    unconfirmed = Unconfirmed.CAMERA_READY_AGAIN
                    break
                }
            }
            if (clock.nowMs() > deadline) {
                unconfirmed = Unconfirmed.TIMED_OUT
                break
            }
            delay(config.pollInterval)
        }
        // Let the camera finish writing to the card before the next command.
        if (hasDeviceReady) {
            while (clock.nowMs() < deadline && deviceReady() == false) delay(config.pollInterval)
        }
        return CaptureResult(confirmed, handle, (clock.nowMs() - start).milliseconds, unconfirmed)
    }

    /** `true` if ready, `false` if busy, `null` for any other answer. */
    private suspend fun deviceReady(): Boolean? = try {
        session.transactionOnce(Nikon.OC_DEVICE_READY)
        true
    } catch (e: PtpResponseException) {
        if (e.code == Ptp.RC_DEVICE_BUSY) false else null
    }

    /** Drains everything already queued: the pump's buffer, then CheckEvent if supported. */
    private suspend fun pendingEvents(): List<PtpEvent> {
        val out = pump?.drain()?.toMutableList() ?: mutableListOf()
        if (hasCheckEvent) {
            try {
                checkEvents().forEach {
                    out += it
                    fallbackEvents.tryEmit(it)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: PtpException) {
                // Polling is best effort; the deadline still bounds the wait.
            }
        }
        return out
    }

    /** Nikon CheckEvent (0x90C7): u16 count, then count × {u16 code, u32 param}. */
    private suspend fun checkEvents(): List<PtpEvent> {
        val data = session.transactionOnce(Nikon.OC_CHECK_EVENT, wantData = true).data ?: return emptyList()
        if (data.size < 2) return emptyList()
        val r = DataReader(data)
        val n = r.u16()
        return List(minOf(n, r.remaining / 6)) { PtpEvent(r.u16(), listOf(r.u32())) }
    }

    public companion object {
        /**
         * Opens a session on [transport], reads DeviceInfo and starts the event pump if the
         * transport delivers events. Closes the transport if opening fails.
         */
        public suspend fun open(transport: Transport, pid: Int, config: Config = Config()): NikonCamera {
            val session = Session(transport, config.ioDispatcher, config.busyRetryDelay)
            val info = try {
                session.open()
                session.getDeviceInfo()
            } catch (e: Throwable) {
                session.close()
                throw e
            }
            val pump = session.events?.let { EventPump(it, config.eventReadTimeout.inWholeMilliseconds.toInt()) }
            return NikonCamera(session, info, pid, config, pump)
        }
    }
}

/**
 * Reads events on a dedicated thread (the only caller of [EventSource.readEvent]) and offers
 * them both to a bounded queue that [NikonCamera.capture] drains, and to a [SharedFlow] for
 * observers. Both keep the newest 32 events.
 */
internal class EventPump(private val source: EventSource, private val timeoutMs: Int) {
    private val queue = Channel<PtpEvent>(32, BufferOverflow.DROP_OLDEST)
    val shared = MutableSharedFlow<PtpEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Volatile
    private var running = true

    private val worker = thread(name = "ptp-events", isDaemon = true) {
        while (running) {
            try {
                val c = source.readEvent(timeoutMs) ?: continue
                if (c.type != Ptp.TYPE_EVENT) continue
                val ev = PtpEvent(c)
                queue.trySend(ev)
                shared.tryEmit(ev)
            } catch (_: Exception) {
                if (!running) break
                Thread.sleep(50) // transient errors; detach is handled by the bulk path
            }
        }
    }

    fun drain(): List<PtpEvent> = generateSequence { queue.tryReceive().getOrNull() }.toList()

    /** Stops the thread and waits up to [joinMs] for it to finish. */
    fun stop(joinMs: Long = 2000) {
        running = false
        worker.join(joinMs)
    }
}
