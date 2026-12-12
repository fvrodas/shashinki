package dev.shashinki.app.data

import dev.shashinki.ptp.android.ConnectException
import dev.shashinki.ptp.android.UsbMode
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration.Companion.milliseconds

/** Short timings so the real event pump and capture loop finish quickly. */
val testCameraConfig = NikonCamera.Config(
    pollInterval = 1.milliseconds,
    captureTimeout = 300.milliseconds,
    fixedWait = 20.milliseconds,
    busyRetryDelay = 1.milliseconds,
    eventReadTimeout = 20.milliseconds,
)

/** A [CameraLink] whose devices are [FakeCamera]s. */
class FakeCameraLink : CameraLink {
    override val attached = MutableStateFlow<List<AttachedCamera>>(emptyList())
    override val detached = MutableSharedFlow<String>(extraBufferCapacity = 8)

    val cameras = mutableMapOf<String, FakeCamera>()
    val granted = mutableSetOf<String>()
    var grantOnRequest = true
    var failOpen: Exception? = null
    var opens = 0

    /** Camera timings used when opening (tests may shrink the download chunk). */
    var config: NikonCamera.Config = testCameraConfig

    fun plug(key: String = "d70", mode: UsbMode = UsbMode.PTP, permission: Boolean = true): FakeCamera {
        val fake = FakeCamera()
        cameras[key] = fake
        if (permission) granted += key
        attached.value = attached.value + AttachedCamera(key, "D70", mode, verified = true)
        return fake
    }

    fun unplug(key: String = "d70") {
        attached.value = attached.value.filterNot { it.key == key }
        detached.tryEmit(key)
    }

    override fun refresh() = Unit

    override fun hasPermission(camera: AttachedCamera) = camera.key in granted

    override suspend fun requestPermission(camera: AttachedCamera): Boolean {
        if (grantOnRequest) granted += camera.key
        return camera.key in granted
    }

    override suspend fun open(camera: AttachedCamera): NikonCamera {
        opens++
        failOpen?.let { throw it }
        val fake = cameras[camera.key] ?: throw ConnectException.OpenFailed()
        fake.reconnect()
        return NikonCamera.open(fake, fake.pid, config)
    }
}
