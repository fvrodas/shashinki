package dev.shashinki.app.data

import dev.shashinki.ptp.nikon.fake.FakeCamera

/**
 * Makes the emulated camera for demo mode. The app binds one whose card holds rendered photos
 * ([dev.shashinki.app.data.develop.RenderedDemoCamera]); JVM tests use a plain [FakeCamera].
 */
fun interface DemoCamera {
    fun create(): FakeCamera
}
