package dev.shashinki.ptp.android

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.nikon.fake.FakeCamera

/**
 * Packet-level stand-in for a USB connection. IN reads are scripted: each entry is either the
 * bytes one `bulkTransfer` call returns, or an Int result code (0 = ZLP, −1 = error/timeout).
 */
internal class ScriptedUsbIo(
    override val outPacketSize: Int = 64,
    override val inPacketSize: Int = 64,
    /** Limits how many bytes one OUT call accepts, to exercise short writes. */
    private val maxWrite: Int = Int.MAX_VALUE,
) : UsbIo {
    val writes = mutableListOf<ByteArray>()
    val reads = ArrayDeque<Any>()
    /** Interrupt reads, scripted like [reads]. */
    val interrupts = ArrayDeque<Any>()
    override var hasInterrupt: Boolean = true
    var failWrites = false
    var closed = false

    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (failWrites) return -1
        val n = minOf(length, maxWrite)
        writes += buffer.copyOfRange(offset, offset + n)
        return n
    }

    /** The timeout passed to each bulk IN call, in order. */
    val inTimeouts = mutableListOf<Int>()

    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        when (val next = reads.removeFirstOrNull().also { inTimeouts += timeoutMs } ?: -1) {
            is Int -> next
            is ByteArray -> {
                require(next.size <= length) { "scripted read larger than the buffer" }
                next.copyInto(buffer, offset)
                next.size
            }
            else -> error("bad script entry")
        }

    override fun readInterrupt(buffer: ByteArray, timeoutMs: Int): Int = bulkIn(buffer, 0, buffer.size, timeoutMs, interrupts)

    private fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int, script: ArrayDeque<Any>): Int =
        when (val next = script.removeFirstOrNull() ?: 0) {
            is Int -> next
            is ByteArray -> {
                next.copyInto(buffer, offset)
                next.size
            }
            else -> error("bad script entry")
        }

    override fun close() {
        closed = true
    }
}

/**
 * A USB link to a [FakeCamera] that behaves like a real bulk pipe: OUT bytes are reassembled into
 * containers, IN containers are returned in reads of at most the buffer size, and a container whose
 * length is a multiple of the packet size is followed by a zero-length packet.
 */
internal class FakeCameraUsbIo(
    private val camera: FakeCamera,
    private val packetSize: Int = 64,
    /** Small interrupt packets split event containers, as on some full-speed bodies. */
    private val interruptPacketSize: Int = 8,
) : UsbIo {
    override val hasInterrupt: Boolean get() = camera.hasEvents
    private var eventBytes = ByteArray(0)
    private var eventPos = 0

    override fun readInterrupt(buffer: ByteArray, timeoutMs: Int): Int {
        if (closed) return -1
        if (eventPos >= eventBytes.size) {
            eventBytes = camera.readEvent(timeoutMs)?.encode() ?: return 0
            eventPos = 0
        }
        val n = minOf(interruptPacketSize, eventBytes.size - eventPos)
        eventBytes.copyInto(buffer, 0, eventPos, eventPos + n)
        eventPos += n
        return n
    }

    override val outPacketSize: Int get() = packetSize
    override val inPacketSize: Int get() = packetSize

    private var outgoing = ByteArray(0)
    private var incoming = ByteArray(0)
    private var incomingPos = 0
    private var zlpDue = false
    var zlpsSent = 0
        private set
    var closed = false
        private set

    @Synchronized
    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (closed) return -1
        if (length == 0) {
            zlpsSent++
            return 0
        }
        outgoing += buffer.copyOfRange(offset, offset + length)
        val total = Container.declaredLength(outgoing)
        if (total != null && outgoing.size >= total) {
            camera.send(Container.decode(outgoing))
            outgoing = ByteArray(0)
        }
        return length
    }

    @Synchronized
    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (closed) return -1
        if (incomingPos >= incoming.size) {
            if (zlpDue) {
                zlpDue = false
                return 0
            }
            incoming = try {
                camera.receive().encode()
            } catch (_: Exception) {
                return -1
            }
            incomingPos = 0
            zlpDue = incoming.size % packetSize == 0
        }
        val n = minOf(length, incoming.size - incomingPos)
        incoming.copyInto(buffer, offset, incomingPos, incomingPos + n)
        incomingPos += n
        return n
    }

    override fun close() {
        closed = true
    }
}
