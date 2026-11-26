package dev.shashinki.ptp.android

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import dev.shashinki.ptp.nikon.Nikon
import dev.shashinki.ptp.nikon.NikonModel
import dev.shashinki.ptp.nikon.NikonModels

/** How an attached Nikon presents itself on USB. */
public enum class UsbMode {
    /** Still Image class (6): usable. */
    PTP,

    /** Mass Storage class (8): the camera's USB option is set to Mass Storage instead of PTP. */
    MASS_STORAGE,

    /** Neither; not something this library can drive. */
    UNSUPPORTED,
}

/** An attached Nikon device. */
public class NikonUsbDevice internal constructor(
    public val device: UsbDevice,
    public val mode: UsbMode,
) {
    public val productId: Int get() = device.productId

    /** The model table entry, or `null` for an untested body. */
    public val model: NikonModel? get() = NikonModels.byPid(device.productId)

    /** A display name: the model table, then the USB product string, then the PID. */
    public val name: String
        get() = model?.name ?: device.productName?.takeIf { it.isNotBlank() } ?: "Nikon 0x%04X".format(device.productId)

    /** Only verified bodies are marked tested in the UI. */
    public val verified: Boolean get() = model?.verified == true

    override fun equals(other: Any?): Boolean = other is NikonUsbDevice && other.device == device && other.mode == mode

    override fun hashCode(): Int = device.hashCode() * 31 + mode.hashCode()

    override fun toString(): String = "NikonUsbDevice($name, $mode, ${device.deviceName})"
}

/** Lists attached Nikon devices. */
public class CameraDiscovery(private val usbManager: UsbManager) {
    /** All attached devices with Nikon's vendor ID, classified. */
    public fun list(): List<NikonUsbDevice> =
        usbManager.deviceList.values
            .filter { it.vendorId == Nikon.VENDOR_ID }
            .sortedBy { it.deviceName }
            .map { NikonUsbDevice(it, classify(it.interfaces().map(UsbInterface::getInterfaceClass))) }
}

/** The three endpoints PTP uses on a still-image interface. */
internal class PtpEndpoints(val bulkIn: UsbEndpoint, val bulkOut: UsbEndpoint, val interruptIn: UsbEndpoint?)

/** The device's Still Image interface, if any. */
internal fun UsbDevice.stillImageInterface(): UsbInterface? =
    interfaces().firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }

/** The bulk IN/OUT and optional interrupt IN endpoints of [intf], or `null` if a bulk one is missing. */
internal fun ptpEndpoints(intf: UsbInterface): PtpEndpoints? {
    val eps = List(intf.endpointCount, intf::getEndpoint)
    val pick = selectEndpoints(eps.map { EndpointInfo(it.type, it.direction) }) ?: return null
    return PtpEndpoints(eps[pick.bulkIn], eps[pick.bulkOut], pick.interruptIn?.let(eps::get))
}

private fun UsbDevice.interfaces(): List<UsbInterface> = List(interfaceCount, ::getInterface)

// ---- Pure logic (unit-tested on the JVM) ----------------------------------------------------

internal data class EndpointInfo(val type: Int, val direction: Int)

internal data class EndpointSelection(val bulkIn: Int, val bulkOut: Int, val interruptIn: Int?)

/** Classifies a device from its interface classes; PTP wins if both are present. */
internal fun classify(interfaceClasses: List<Int>): UsbMode = when {
    UsbConstants.USB_CLASS_STILL_IMAGE in interfaceClasses -> UsbMode.PTP
    UsbConstants.USB_CLASS_MASS_STORAGE in interfaceClasses -> UsbMode.MASS_STORAGE
    else -> UsbMode.UNSUPPORTED
}

/** Picks the first bulk IN, bulk OUT and interrupt IN endpoints by type and direction. */
internal fun selectEndpoints(endpoints: List<EndpointInfo>): EndpointSelection? {
    fun find(type: Int, dir: Int) = endpoints.indexOfFirst { it.type == type && it.direction == dir }.takeIf { it >= 0 }
    val bulkIn = find(UsbConstants.USB_ENDPOINT_XFER_BULK, UsbConstants.USB_DIR_IN) ?: return null
    val bulkOut = find(UsbConstants.USB_ENDPOINT_XFER_BULK, UsbConstants.USB_DIR_OUT) ?: return null
    return EndpointSelection(bulkIn, bulkOut, find(UsbConstants.USB_ENDPOINT_XFER_INT, UsbConstants.USB_DIR_IN))
}
