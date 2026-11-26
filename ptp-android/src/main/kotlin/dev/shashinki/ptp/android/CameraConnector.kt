package dev.shashinki.ptp.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.NikonCamera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Why [CameraConnector.open] failed. All are transport-level, so they are fatal to a run. */
public sealed class ConnectException(message: String) : PtpTransportException(message) {
    /** The user hasn't granted access; call [CameraConnector.requestPermission]. */
    public class NoPermission : ConnectException("no USB permission for the camera")

    /** The camera's USB option is Mass Storage; it must be PTP (Setup menu → USB). */
    public class MassStorageMode : ConnectException("camera is in Mass Storage mode; set USB to PTP")

    /** The device has no usable Still Image interface. */
    public class NoPtpInterface : ConnectException("no PTP (Still Image) interface with bulk endpoints")

    /** The system couldn't open the device (it may have been unplugged). */
    public class OpenFailed : ConnectException("could not open the USB device")

    /** Claiming the interface failed: another app is probably using the camera. */
    public class ClaimFailed : ConnectException("could not claim the camera's USB interface (another app may be using it)")
}

/**
 * Entry point of the library: tracks attached Nikon cameras, asks for permission and opens them.
 *
 * Create one per process (e.g. a singleton) and [close] it when done; it keeps a receiver for
 * attach and detach broadcasts registered until then.
 */
public class CameraConnector(context: Context) : AutoCloseable {
    private val context = context.applicationContext
    private val usbManager = this.context.getSystemService(UsbManager::class.java)
    private val discovery = CameraDiscovery(usbManager)
    private val permission = UsbPermission(this.context)

    private val _devices = MutableStateFlow(discovery.list())

    /** Attached Nikon devices, updated on attach and detach. */
    public val devices: StateFlow<List<NikonUsbDevice>> = _devices.asStateFlow()

    private val _detached = MutableSharedFlow<UsbDevice>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Devices as they are unplugged, so the owner of an open camera can close it. */
    public val detached: SharedFlow<UsbDevice> = _detached.asSharedFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)?.let(_detached::tryEmit)
            }
            refresh()
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // System broadcasts still reach a non-exported receiver.
        ContextCompat.registerReceiver(this.context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Re-reads the attached devices (e.g. after the app was launched by an attach intent). */
    public fun refresh() {
        _devices.value = discovery.list()
    }

    /** Whether the app can open [device] without asking. */
    public fun hasPermission(device: NikonUsbDevice): Boolean = permission.has(device.device)

    /** Asks the user for access; `true` if granted. */
    public suspend fun requestPermission(device: NikonUsbDevice): Boolean = permission.request(device.device)

    /**
     * Opens [device]: claims its Still Image interface (detaching any kernel driver), then opens a
     * PTP session. The returned camera owns the connection; close it with [NikonCamera.close].
     *
     * @throws ConnectException, or any error from [NikonCamera.open].
     */
    public suspend fun open(
        device: NikonUsbDevice,
        config: NikonCamera.Config = NikonCamera.Config(clock = AndroidClock),
    ): NikonCamera {
        if (device.mode == UsbMode.MASS_STORAGE) throw ConnectException.MassStorageMode()
        if (!permission.has(device.device)) throw ConnectException.NoPermission()
        val transport = withContext(Dispatchers.IO) {
            val intf = device.device.stillImageInterface() ?: throw ConnectException.NoPtpInterface()
            val eps = ptpEndpoints(intf) ?: throw ConnectException.NoPtpInterface()
            val conn = usbManager.openDevice(device.device) ?: throw ConnectException.OpenFailed()
            if (!conn.claimInterface(intf, true)) {
                conn.close()
                throw ConnectException.ClaimFailed()
            }
            UsbPtpTransport(AndroidUsbIo(conn, intf, eps.bulkIn, eps.bulkOut, eps.interruptIn))
        }
        return NikonCamera.open(transport, device.productId, config)
    }

    /** Unregisters the broadcast receiver. Open cameras are not affected. */
    override fun close() {
        runCatching { context.unregisterReceiver(receiver) }
    }
}
