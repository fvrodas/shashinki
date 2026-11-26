package dev.shashinki.app.data

import dev.shashinki.ptp.android.CameraConnector
import dev.shashinki.ptp.android.ConnectException
import dev.shashinki.ptp.android.NikonUsbDevice
import dev.shashinki.ptp.android.UsbMode
import dev.shashinki.ptp.nikon.NikonCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/** An attached camera as the app sees it, independent of Android USB types. */
data class AttachedCamera(
    /** Stable for as long as the device stays plugged in (the USB device name). */
    val key: String,
    val name: String,
    val mode: UsbMode,
    val verified: Boolean,
)

/** The USB side of the repository. Production uses [UsbCameraLink]; tests use a fake. */
interface CameraLink {
    val attached: StateFlow<List<AttachedCamera>>

    /** Keys of devices as they are unplugged. */
    val detached: Flow<String>

    fun refresh()

    fun hasPermission(camera: AttachedCamera): Boolean

    suspend fun requestPermission(camera: AttachedCamera): Boolean

    suspend fun open(camera: AttachedCamera): NikonCamera
}

@Singleton
class UsbCameraLink @Inject constructor(
    private val connector: CameraConnector,
    private val config: NikonCamera.Config,
    @ApplicationScope scope: CoroutineScope,
) : CameraLink {
    override val attached: StateFlow<List<AttachedCamera>> = connector.devices
        .map { it.map(NikonUsbDevice::toAttached) }
        .stateIn(scope, SharingStarted.Eagerly, connector.devices.value.map(NikonUsbDevice::toAttached))

    override val detached: Flow<String> = connector.detached.map { it.deviceName }

    override fun refresh() = connector.refresh()

    override fun hasPermission(camera: AttachedCamera): Boolean = find(camera)?.let(connector::hasPermission) == true

    override suspend fun requestPermission(camera: AttachedCamera): Boolean =
        find(camera)?.let { connector.requestPermission(it) } == true

    override suspend fun open(camera: AttachedCamera): NikonCamera =
        connector.open(find(camera) ?: throw ConnectException.OpenFailed(), config)

    private fun find(camera: AttachedCamera) = connector.devices.value.firstOrNull { it.device.deviceName == camera.key }
}

private fun NikonUsbDevice.toAttached() = AttachedCamera(device.deviceName, name, mode, verified)
