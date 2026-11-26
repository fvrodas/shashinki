package dev.shashinki.ptp.android

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/**
 * The few USB calls the transport needs. It keeps [UsbPtpTransport] free of Android types so its
 * framing logic can be unit-tested on the JVM.
 *
 * Return values follow `UsbDeviceConnection.bulkTransfer`: bytes transferred, or a negative
 * value on error or timeout.
 */
internal interface UsbIo {
    /** Max packet size of the bulk OUT endpoint (64 on a full-speed D70). */
    val outPacketSize: Int

    /** Max packet size of the bulk IN endpoint. */
    val inPacketSize: Int

    fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int

    fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int

    /** Whether there is an interrupt IN endpoint for events. */
    val hasInterrupt: Boolean

    /**
     * Waits up to [timeoutMs] for one interrupt transfer and copies it into [buffer].
     * Returns the byte count, 0 on timeout, or a negative value on error. Called from one thread only.
     */
    fun readInterrupt(buffer: ByteArray, timeoutMs: Int): Int

    /** Releases the interface and closes the connection. Must be idempotent. */
    fun close()
}

/** [UsbIo] over a real `UsbDeviceConnection`. */
internal class AndroidUsbIo(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkInEp: UsbEndpoint,
    private val bulkOutEp: UsbEndpoint,
    interruptEp: UsbEndpoint?,
) : UsbIo {
    @Volatile
    private var closed = false

    // One request on the interrupt endpoint, re-queued after each completion. Only the event
    // thread uses it; bulk I/O goes through synchronous bulkTransfer, a separate kernel path.
    private val request: UsbRequest? = interruptEp?.let { ep ->
        UsbRequest().takeIf { it.initialize(connection, ep) }
    }
    private val interruptBuffer = ByteBuffer.allocate(maxOf(64, interruptEp?.maxPacketSize ?: 0))
    private var queued = false

    override val hasInterrupt: Boolean get() = request != null

    override fun readInterrupt(buffer: ByteArray, timeoutMs: Int): Int {
        val req = request ?: return -1
        if (closed) return -1
        if (!queued) {
            interruptBuffer.clear()
            if (!req.queue(interruptBuffer)) return -1
            queued = true
        }
        val done = try {
            connection.requestWait(timeoutMs.toLong())
        } catch (_: TimeoutException) {
            return 0
        } ?: return -1
        if (done !== req) return 0
        queued = false
        val n = minOf(interruptBuffer.position(), buffer.size)
        interruptBuffer.flip()
        interruptBuffer.get(buffer, 0, n)
        return n
    }

    override val outPacketSize: Int get() = bulkOutEp.maxPacketSize
    override val inPacketSize: Int get() = bulkInEp.maxPacketSize

    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        connection.bulkTransfer(bulkOutEp, buffer, offset, length, timeoutMs)

    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        connection.bulkTransfer(bulkInEp, buffer, offset, length, timeoutMs)

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        request?.let {
            it.cancel()
            it.close()
        }
        connection.releaseInterface(usbInterface)
        connection.close()
    }
}
