package dev.shashinki.ptp.android

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface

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

    /** Releases the interface and closes the connection. Must be idempotent. */
    fun close()
}

/** [UsbIo] over a real `UsbDeviceConnection`. */
internal class AndroidUsbIo(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkInEp: UsbEndpoint,
    private val bulkOutEp: UsbEndpoint,
) : UsbIo {
    @Volatile
    private var closed = false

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
        connection.releaseInterface(usbInterface)
        connection.close()
    }
}
