package dev.shashinki.ptp.android

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.EventSource
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpProtocolException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.Transport

/**
 * PTP over the still-image class bulk endpoints of an Android USB connection.
 *
 * - **send:** writes the encoded container in chunks of at most 16 KB (the per-call limit before
 *   Android P), looping on short writes, then a zero-length packet when the length is an exact
 *   multiple of the max packet size.
 * - **receive:** reads the first chunk, takes the total length from the header and keeps reading
 *   until the container is complete. Up to three stray zero-length reads before a header are
 *   ignored (they follow containers whose length was a multiple of the packet size).
 *
 * - **events:** reads the interrupt endpoint and reassembles event containers that span packets.
 *
 * Android reports both timeouts and I/O errors as −1, so both become [PtpTransportException].
 * Obtain instances from [CameraConnector.open].
 */
public class UsbPtpTransport internal constructor(
    private val io: UsbIo,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val writeTimeoutMs: Int = DEFAULT_WRITE_TIMEOUT_MS,
) : Transport, EventSource {
    // A multiple of every legal bulk packet size (8…1024), so a read never splits a packet.
    private val readBuffer = ByteArray(MAX_CHUNK)

    @Volatile
    private var closed = false

    override fun send(container: Container) {
        ensureOpen()
        val bytes = container.encode()
        var offset = 0
        while (offset < bytes.size) {
            val length = minOf(MAX_CHUNK, bytes.size - offset)
            val n = io.bulkOut(bytes, offset, length, writeTimeoutMs)
            if (n <= 0) throw PtpTransportException("bulk OUT failed ($n) after $offset of ${bytes.size} bytes")
            offset += n
        }
        if (bytes.size % io.outPacketSize == 0 && io.bulkOut(EMPTY, 0, 0, ZLP_TIMEOUT_MS) < 0) {
            throw PtpTransportException("zero-length packet failed")
        }
    }

    override fun receive(): Container {
        ensureOpen()
        var have = readFirst()
        var head = readBuffer.copyOf(have)
        while (head.size < Ptp.HEADER_LEN) { // a header split across reads; unusual but legal
            val n = readMore()
            head += readBuffer.copyOf(n)
        }
        val length = Container.declaredLength(head)!!
        if (length < Ptp.HEADER_LEN || length > MAX_CONTAINER) {
            throw PtpProtocolException("implausible container length $length")
        }
        val out = ByteArray(length.toInt())
        have = minOf(head.size, out.size)
        head.copyInto(out, 0, 0, have)
        while (have < out.size) {
            val n = readMore()
            val take = minOf(n, out.size - have)
            readBuffer.copyInto(out, have, 0, take)
            have += take
        }
        return Container.decode(out)
    }

    override val hasEvents: Boolean get() = io.hasInterrupt

    private val eventPacket = ByteArray(1024)
    private var eventPending = ByteArray(0)

    override fun readEvent(timeoutMs: Int): Container? {
        if (closed) throw PtpTransportException("transport closed")
        while (true) {
            val n = io.readInterrupt(eventPacket, timeoutMs)
            if (n < 0) throw PtpTransportException("interrupt read failed ($n)")
            if (n == 0) return null // timeout; a partial event stays pending
            eventPending += eventPacket.copyOf(n)
            val length = Container.declaredLength(eventPending) ?: continue
            if (length < Ptp.HEADER_LEN || length > MAX_EVENT) {
                eventPending = ByteArray(0)
                throw PtpProtocolException("implausible event length $length")
            }
            if (eventPending.size < length) continue
            val event = Container.decode(eventPending)
            eventPending = ByteArray(0)
            return event
        }
    }

    override fun close() {
        closed = true
        io.close()
    }

    private fun ensureOpen() {
        if (closed) throw PtpTransportException("transport closed")
    }

    /** First read of a container, skipping stray zero-length packets. */
    private fun readFirst(): Int {
        repeat(MAX_STRAY_ZLPS + 1) {
            val n = io.bulkIn(readBuffer, 0, readBuffer.size, readTimeoutMs)
            if (n < 0) throw PtpTransportException("bulk IN failed or timed out ($n)")
            if (n > 0) return n
        }
        throw PtpProtocolException("only zero-length packets received")
    }

    /** A continuation read; zero bytes mid-container is a protocol error. */
    private fun readMore(): Int {
        val n = io.bulkIn(readBuffer, 0, readBuffer.size, readTimeoutMs)
        if (n < 0) throw PtpTransportException("bulk IN failed or timed out ($n) mid-container")
        if (n == 0) throw PtpProtocolException("zero-length packet mid-container")
        return n
    }

    public companion object {
        public const val DEFAULT_READ_TIMEOUT_MS: Int = 10_000
        public const val DEFAULT_WRITE_TIMEOUT_MS: Int = 5_000
        internal const val MAX_CHUNK = 16_384
        internal const val MAX_STRAY_ZLPS = 3
        private const val ZLP_TIMEOUT_MS = 1_000
        private const val MAX_CONTAINER = 64L * 1024 * 1024
        private const val MAX_EVENT = 1024L
        private val EMPTY = ByteArray(0)
    }
}
