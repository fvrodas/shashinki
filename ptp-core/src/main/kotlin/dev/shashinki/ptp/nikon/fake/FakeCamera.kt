package dev.shashinki.ptp.nikon.fake

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.DataType
import dev.shashinki.ptp.DataWriter
import dev.shashinki.ptp.DeviceInfo
import dev.shashinki.ptp.EventSource
import dev.shashinki.ptp.PropDesc
import dev.shashinki.ptp.PropForm
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.StorageInfo
import dev.shashinki.ptp.Transport
import dev.shashinki.ptp.decodeValue
import dev.shashinki.ptp.encodeValue
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Nikon
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * An in-memory D70 at the container level: exposure properties with mode-dial rules, capture
 * with ObjectAdded/CaptureComplete events, CheckEvent, DeviceReady and DeviceBusy, and a
 * read-only [card] (GetObjectHandles, GetObjectInfo, GetThumb, GetObject, GetPartialObject).
 *
 * Used as the test fixture and for the app's demo mode. Every container goes through its wire
 * encoding, so the codecs are exercised too. Settings are public so tests can change the
 * camera's state (e.g. turn the mode dial) between calls.
 */
public class FakeCamera(
    /** The memory card; captures add files to it. */
    public val card: FakeCard = FakeCard(),
) : Transport, EventSource {
    /** USB product ID to open it with (the D70's). */
    public val pid: Int = 0x0406

    // Exposure state (raw PTP values).
    @Volatile public var mode: Long = ExposureMode.MANUAL
    @Volatile public var fNumber: Long = 800
    @Volatile public var shutter: Long = 40
    @Volatile public var iso: Long = 200
    @Volatile public var battery: Long = 80

    /** Pictures that still fit on the card; each shot uses one. */
    @Volatile public var freeImages: Long = FREE_IMAGES

    /** A card is in the slot (GetStorageIDs reports an empty slot otherwise). */
    @Volatile public var cardInserted: Boolean = true

    /** Advertises GetStorageIDs and GetStorageInfo. */
    @Volatile public var storageOps: Boolean = true

    /**
     * Also advertises Nikon's shutter property 0xD100 (num<<16 | den), as the D70 does next to
     * 0x500D. Off by default, so the demo and older tests keep using 0x500D.
     */
    @Volatile public var nikonShutter: Boolean = false

    /** The 0xD100 value when [nikonShutter] is on. */
    @Volatile public var nikonShutterValue: Long = NIKON_SHUTTERS[2]

    /** Photos taken so far. */
    @Volatile public var shots: Int = 0
        private set

    /** DeviceBusy answers to give before succeeding (OpenSession/CloseSession excepted). */
    @Volatile public var busy: Int = 0

    /** Response codes for the next captures, in order. */
    public val failCaptures: MutableList<Int> = java.util.Collections.synchronizedList(mutableListOf())

    /** Disables both event paths (interrupt and CheckEvent). */
    @Volatile public var noEvents: Boolean = false

    /** Delivers events through Nikon CheckEvent instead of the interrupt endpoint. */
    @Volatile public var eventsViaCheck: Boolean = false

    /** Advertises Nikon Capture (0x90C0) instead of InitiateCapture (0x100E). */
    @Volatile public var nikonCaptureOnly: Boolean = false

    /** Object bytes sent by GetObject and GetPartialObject, so tests can check how much was read. */
    @Volatile public var objectBytesSent: Long = 0

    /** Delay per GetObjectInfo, like a real body's (about 260 ms on the D70 ✅), for tests of progressive listing. */
    @Volatile public var objectInfoDelayMs: Long = 0

    /** Advertises DeviceReady (0x90C8). */
    @Volatile public var deviceReady: Boolean = true

    /** Whether the transport has been closed. */
    @Volatile public var closed: Boolean = false
        private set

    private val opCounts = HashMap<Int, Int>()

    /** How many times operation [op] was received, so tests can check what a cache saved. */
    @Synchronized
    public fun count(op: Int): Int = opCounts[op] ?: 0

    /** Operations received so far, in order. */
    @get:Synchronized
    public val opLog: List<Int> get() = log.toList()
    private val log = mutableListOf<Int>()

    private val interruptQueue = LinkedBlockingQueue<Container>(64)
    private val checkQueue = mutableListOf<Container>()
    private val outQueue = ArrayDeque<Container>()
    private var pending: Container? = null // command awaiting its data phase
    private var swallowData = false // a busy answer was given to a command with a data phase
    private var lastSetRefused = false

    /**
     * Fires the shutter from the body itself, not over PTP: the file is written and an unsolicited
     * ObjectAdded is sent, with no CaptureComplete (no capture transaction is open). Returns the new handle.
     */
    @Synchronized
    public fun pressShutter(): Long = newShot().also { emit(Ptp.EC_OBJECT_ADDED, it) }

    private fun newShot(): Long {
        shots++
        if (freeImages in 1 until StorageInfo.UNKNOWN_IMAGES) freeImages--
        return card.add(0x10000L + shots, card.shotFactory(card.fileCount + 1))
    }

    /** Reopens the fake after [close], like plugging the cable back in. */
    @Synchronized
    public fun reconnect() {
        closed = false
    }

    // ---- EventSource ----------------------------------------------------------------------

    override val hasEvents: Boolean get() = !noEvents && !eventsViaCheck

    override fun readEvent(timeoutMs: Int): Container? =
        interruptQueue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)?.let { Container.decode(it.encode()) }

    // ---- Transport ------------------------------------------------------------------------

    @Synchronized
    override fun send(container: Container) {
        if (closed) throw PtpTransportException("fake: closed")
        if (container.type == Ptp.TYPE_DATA) {
            val cmd = pending ?: throw PtpTransportException("fake: unexpected data phase")
            pending = null
            if (swallowData) swallowData = false else handleData(cmd, container.payload)
            return
        }
        val c = Container.decode(container.encode())
        if (busy > 0 && c.code != Ptp.OC_OPEN_SESSION && c.code != Ptp.OC_CLOSE_SESSION) {
            busy--
            if (c.code == Ptp.OC_SET_DEVICE_PROP_VALUE) {
                pending = c
                swallowData = true
            }
            respond(c, Ptp.RC_DEVICE_BUSY)
            return
        }
        val p = c.params
        opCounts[c.code] = (opCounts[c.code] ?: 0) + 1
        log += c.code
        when (c.code) {
            Ptp.OC_OPEN_SESSION, Ptp.OC_CLOSE_SESSION -> respond(c, Ptp.RC_OK)
            Ptp.OC_GET_DEVICE_INFO -> respond(c, Ptp.RC_OK, info().encode())
            Ptp.OC_GET_DEVICE_PROP_DESC -> {
                val d = p.singleOrNull()?.let { propDesc(it.toInt()) }
                if (d != null) respond(c, Ptp.RC_OK, d.encode()) else respond(c, Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
            }
            Ptp.OC_GET_DEVICE_PROP_VALUE -> {
                val d = p.singleOrNull()?.let { propDesc(it.toInt()) }
                if (d != null) respond(c, Ptp.RC_OK, encodeValue(d.dataType, d.current)) else respond(c, Ptp.RC_DEVICE_PROP_NOT_SUPPORTED)
            }
            Ptp.OC_SET_DEVICE_PROP_VALUE -> pending = c
            Ptp.OC_INITIATE_CAPTURE, Nikon.OC_CAPTURE -> {
                if (c.code != captureOp) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                val fail = synchronized(failCaptures) { failCaptures.removeFirstOrNull() }
                if (fail != null) return respond(c, fail)
                val handle = newShot()
                respond(c, Ptp.RC_OK)
                emit(Ptp.EC_OBJECT_ADDED, handle)
                emit(Ptp.EC_CAPTURE_COMPLETE, c.txId.toUInt().toLong())
            }
            Ptp.OC_GET_STORAGE_IDS -> {
                if (!storageOps) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                respond(c, Ptp.RC_OK, DataWriter().apply { u32Array(listOf(if (cardInserted) STORAGE_ID else EMPTY_SLOT)) }.toByteArray())
            }
            Ptp.OC_GET_STORAGE_INFO -> {
                if (!storageOps) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                if (p.singleOrNull() != STORAGE_ID || !cardInserted) return respond(c, Ptp.RC_STORE_NOT_AVAILABLE)
                // Roughly 1.2 MB per D70 JPEG Fine frame on a 512 MB card.
                val info = StorageInfo(0x0004, 0x0002, 0x0000, 512_000_000L, freeImages.coerceAtMost(400_000) * 1_200_000L, freeImages, "", "NIKON D70")
                respond(c, Ptp.RC_OK, info.encode())
            }
            Ptp.OC_GET_OBJECT_HANDLES -> {
                if (!card.objectOps) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                if (!cardInserted) return respond(c, Ptp.RC_STORE_NOT_AVAILABLE)
                val handles = card.handles(format = p.getOrElse(1) { 0L }.toInt())
                respond(c, Ptp.RC_OK, DataWriter().apply { u32Array(handles) }.toByteArray())
            }
            Ptp.OC_GET_OBJECT_INFO -> {
                if (!card.objectOps) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                if (objectInfoDelayMs > 0) Thread.sleep(objectInfoDelayMs)
                val info = objectFor(c) { card.info(it, STORAGE_ID) } ?: return
                respond(c, Ptp.RC_OK, info.encode())
            }
            Ptp.OC_GET_THUMB -> {
                if (!card.objectOps || !card.thumbnails) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                val obj = objectFor(c) { card[it] } ?: return
                val thumb = obj.thumb ?: return respond(c, Ptp.RC_NO_THUMBNAIL_PRESENT)
                respond(c, Ptp.RC_OK, thumb)
            }
            Ptp.OC_GET_OBJECT -> {
                if (!card.objectOps) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                val obj = objectFor(c) { card[it] } ?: return
                objectBytesSent += obj.data.size
                respond(c, Ptp.RC_OK, obj.data)
            }
            Ptp.OC_GET_PARTIAL_OBJECT -> {
                if (!card.objectOps || !card.partialObjects) return respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
                val obj = objectFor(c) { card[it] } ?: return
                val offset = p.getOrElse(1) { 0L }.coerceIn(0, obj.data.size.toLong()).toInt()
                val max = p.getOrElse(2) { 0L }
                val end = (offset + max).coerceAtMost(obj.data.size.toLong()).toInt()
                val slice = obj.data.copyOfRange(offset, end)
                objectBytesSent += slice.size
                // The response's first parameter is the number of bytes actually sent.
                respond(c, Ptp.RC_OK, slice, slice.size.toLong())
            }
            Nikon.OC_DEVICE_READY ->
                respond(c, if (deviceReady) Ptp.RC_OK else Ptp.RC_OPERATION_NOT_SUPPORTED)
            Nikon.OC_CHECK_EVENT -> {
                val w = DataWriter()
                w.u16(checkQueue.size)
                checkQueue.forEach { ev ->
                    w.u16(ev.code)
                    w.u32(ev.params.firstOrNull() ?: 0)
                }
                checkQueue.clear()
                respond(c, Ptp.RC_OK, w.toByteArray())
            }
            else -> respond(c, Ptp.RC_OPERATION_NOT_SUPPORTED)
        }
    }

    @Synchronized
    override fun receive(): Container {
        if (closed) throw PtpTransportException("fake: closed")
        val c = outQueue.removeFirstOrNull() ?: throw PtpTransportException("fake: nothing to receive")
        return Container.decode(c.encode())
    }

    @Synchronized
    override fun close() {
        closed = true
        outQueue.clear()
        pending = null
        swallowData = false
    }

    // ---- Emulation ------------------------------------------------------------------------

    private val captureOp get() = if (nikonCaptureOnly) Nikon.OC_CAPTURE else Ptp.OC_INITIATE_CAPTURE

    private fun info() = DeviceInfo(
        standardVersion = 100,
        vendorExtensionId = 0x0A,
        vendorExtensionVersion = 100,
        vendorExtensionDesc = "microsoft.com: 1.0",
        operations = buildList {
            addAll(
                listOf(
                    Ptp.OC_GET_DEVICE_INFO, Ptp.OC_OPEN_SESSION, Ptp.OC_CLOSE_SESSION,
                    Ptp.OC_GET_DEVICE_PROP_DESC, Ptp.OC_GET_DEVICE_PROP_VALUE, Ptp.OC_SET_DEVICE_PROP_VALUE,
                    captureOp,
                ),
            )
            if (deviceReady) add(Nikon.OC_DEVICE_READY)
            if (storageOps) addAll(listOf(Ptp.OC_GET_STORAGE_IDS, Ptp.OC_GET_STORAGE_INFO))
            if (card.objectOps) {
                addAll(listOf(Ptp.OC_GET_OBJECT_HANDLES, Ptp.OC_GET_OBJECT_INFO, Ptp.OC_GET_OBJECT))
                if (card.thumbnails) add(Ptp.OC_GET_THUMB)
                if (card.partialObjects) add(Ptp.OC_GET_PARTIAL_OBJECT)
            }
            if (eventsViaCheck && !noEvents) add(Nikon.OC_CHECK_EVENT)
        },
        events = listOf(Ptp.EC_OBJECT_ADDED, Ptp.EC_CAPTURE_COMPLETE, Ptp.EC_STORE_FULL),
        properties = listOf(
            Nikon.PROP_BATTERY_LEVEL, Nikon.PROP_F_NUMBER, Nikon.PROP_EXPOSURE_TIME,
            Nikon.PROP_EXPOSURE_PROGRAM, Nikon.PROP_EXPOSURE_INDEX,
        ) + listOfNotNull(Nikon.PROP_NIKON_SHUTTER.takeIf { nikonShutter }),
        manufacturer = "Nikon Corporation",
        model = "D70 (emulated)",
        deviceVersion = "V1.00",
        serialNumber = "0000000",
    )

    private fun propDesc(code: Int): PropDesc? {
        fun enum(dt: Int, cur: Long, values: List<Long>, writable: Boolean = true) =
            PropDesc(code, dt, writable, cur, cur, PropForm.Enumeration(values))
        return when (code) {
            Nikon.PROP_F_NUMBER -> enum(DataType.UINT16, fNumber, APERTURES)
            Nikon.PROP_EXPOSURE_TIME -> enum(DataType.UINT32, shutter, SHUTTERS)
            Nikon.PROP_NIKON_SHUTTER -> if (nikonShutter) enum(DataType.UINT32, nikonShutterValue, NIKON_SHUTTERS) else null
            Nikon.PROP_EXPOSURE_INDEX -> enum(DataType.UINT16, iso, ISOS)
            Nikon.PROP_EXPOSURE_PROGRAM -> enum(DataType.UINT16, mode, MODES, writable = false)
            Nikon.PROP_BATTERY_LEVEL -> PropDesc(code, DataType.UINT8, false, battery, battery, PropForm.Range(0, 100, 1))
            else -> null
        }
    }

    private fun handleData(cmd: Container, data: ByteArray) {
        val code = cmd.params.singleOrNull()?.toInt()
        when {
            code != null && setExposure(code, data) -> respond(cmd, Ptp.RC_OK)
            lastSetRefused -> respond(cmd, Nikon.RC_INVALID_STATUS) // what a D70 does
            else -> respond(cmd, Ptp.RC_INVALID_DEVICE_PROP_VALUE)
        }
    }

    /** Applies an exposure write the way a D70 does: the mode dial decides what can change. */
    private fun setExposure(code: Int, data: ByteArray): Boolean {
        lastSetRefused = false
        val d = propDesc(code)?.takeIf { it.writable } ?: return false
        val v = runCatching { decodeValue(d.dataType, data) }.getOrNull()?.takeIf(d::allows) ?: return false
        when (code) {
            Nikon.PROP_F_NUMBER -> {
                if (mode != ExposureMode.MANUAL && mode != ExposureMode.APERTURE) return refuse()
                fNumber = v
            }
            Nikon.PROP_EXPOSURE_TIME -> {
                if (mode != ExposureMode.MANUAL && mode != ExposureMode.SHUTTER) return refuse()
                shutter = v
            }
            Nikon.PROP_NIKON_SHUTTER -> {
                if (mode != ExposureMode.MANUAL && mode != ExposureMode.SHUTTER) return refuse()
                nikonShutterValue = v
            }
            Nikon.PROP_EXPOSURE_INDEX -> {
                if (!ExposureMode.isPsam(mode)) return refuse()
                iso = v
            }
            else -> return false
        }
        return true
    }

    private fun refuse(): Boolean {
        lastSetRefused = true
        return false
    }

    private fun emit(code: Int, param: Long) {
        if (noEvents) return
        val ev = Container(Ptp.TYPE_EVENT, code, 0, DataWriter().apply { u32(param) }.toByteArray())
        if (eventsViaCheck) checkQueue += ev else interruptQueue.offer(ev)
    }

    /** The object named by the command's first parameter, or `null` after answering InvalidObjectHandle. */
    private fun <T : Any> objectFor(cmd: Container, find: (Long) -> T?): T? {
        if (!cardInserted) {
            respond(cmd, Ptp.RC_STORE_NOT_AVAILABLE)
            return null
        }
        val found = cmd.params.firstOrNull()?.let(find)
        if (found == null) respond(cmd, Ptp.RC_INVALID_OBJECT_HANDLE)
        return found
    }

    private fun respond(cmd: Container, code: Int, data: ByteArray? = null, vararg params: Long) {
        if (data != null) outQueue.addLast(Container(Ptp.TYPE_DATA, cmd.code, cmd.txId, data))
        val payload = DataWriter().apply { params.forEach(::u32) }.toByteArray()
        outQueue.addLast(Container(Ptp.TYPE_RESPONSE, code, cmd.txId, payload))
    }

    public companion object {
        /** Free images on a fresh fake card. */
        public const val FREE_IMAGES: Long = 412

        private const val STORAGE_ID = 0x00010001L
        private const val EMPTY_SLOT = 0x00010000L

        /** D70-like value tables. The real lists come from the lens and body. */
        public val APERTURES: List<Long> =
            listOf(350, 400, 450, 500, 560, 630, 710, 800, 900, 1000, 1100, 1300, 1400, 1600, 1800, 2000, 2200)
        public val SHUTTERS: List<Long> =
            listOf(5, 10, 20, 40, 80, 167, 333, 667, 1250, 2500, 5000, 10000, 20000, 40000, 80000, 150000, 300000, Nikon.SHUTTER_BULB)
        /** A few 0xD100 values as a D70 reports them: 1/8000, 1/6400, 1/250, 30", Bulb. */
        public val NIKON_SHUTTERS: List<Long> =
            listOf((1L shl 16) or 8000, (1L shl 16) or 6400, (1L shl 16) or 250, (30L shl 16) or 1, Nikon.SHUTTER_BULB)
        public val ISOS: List<Long> = listOf(200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600)
        public val MODES: List<Long> =
            listOf(ExposureMode.MANUAL, ExposureMode.PROGRAM, ExposureMode.APERTURE, ExposureMode.SHUTTER, 0x8010)
    }
}
