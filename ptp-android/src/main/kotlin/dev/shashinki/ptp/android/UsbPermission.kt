package dev.shashinki.ptp.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Asks the user for access to a USB device.
 *
 * Launching the app from the `USB_DEVICE_ATTACHED` intent with the Nikon device filter grants
 * access implicitly; otherwise the system shows its dialog and [request] suspends until the user answers.
 */
public class UsbPermission(context: Context) {
    private val context = context.applicationContext
    private val usbManager = context.getSystemService(UsbManager::class.java)
    private val action = "${this.context.packageName}.USB_PERMISSION"

    /** Whether the app can already open [device]. */
    public fun has(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    /** Returns `true` if access was granted. Cancelling the caller unregisters the receiver. */
    public suspend fun request(device: UsbDevice): Boolean {
        if (has(device)) return true
        return suspendCancellableCoroutine { cont ->
            val done = AtomicBoolean(false)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val answered = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    if (answered != null && answered.deviceName != device.deviceName) return
                    if (!done.compareAndSet(false, true)) return
                    context.unregisterReceiver(this)
                    cont.resume(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            cont.invokeOnCancellation {
                if (done.compareAndSet(false, true)) context.unregisterReceiver(receiver)
            }
            // The system adds EXTRA_PERMISSION_GRANTED, so the PendingIntent must be mutable (API 31+);
            // an explicit package keeps it allowed on API 34+.
            val intent = Intent(action).setPackage(context.packageName)
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, device.deviceId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
            usbManager.requestPermission(device, pending)
        }
    }
}
