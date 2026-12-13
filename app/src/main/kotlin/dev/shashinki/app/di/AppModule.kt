package dev.shashinki.app.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.shashinki.app.data.ApplicationScope
import dev.shashinki.app.data.CameraLink
import dev.shashinki.app.data.DataStorePresets
import dev.shashinki.app.data.DataStoreSettings
import dev.shashinki.app.data.DemoCamera
import dev.shashinki.app.data.develop.AndroidImageDecoder
import dev.shashinki.app.data.develop.DataStoreLuts
import dev.shashinki.app.data.develop.GalleryExporter
import dev.shashinki.app.data.develop.PhotoExporter
import dev.shashinki.app.data.develop.LutStore
import dev.shashinki.app.data.develop.ImageDecoder
import dev.shashinki.app.data.develop.RenderedDemoCamera
import dev.shashinki.app.data.PresetStore
import dev.shashinki.app.data.SettingsStore
import dev.shashinki.app.data.ShotFeedback
import dev.shashinki.app.data.UsbCameraLink
import dev.shashinki.app.data.VibratingShotFeedback
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.android.AndroidClock
import dev.shashinki.ptp.android.CameraConnector
import dev.shashinki.ptp.nikon.NikonCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun cameraConnector(@ApplicationContext context: Context): CameraConnector = CameraConnector(context)

    @Provides
    fun clock(): MonotonicClock = AndroidClock

    @Provides
    @Singleton
    fun cameraConfig(clock: MonotonicClock): NikonCamera.Config = NikonCamera.Config(clock = clock)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds
    abstract fun cameraLink(impl: UsbCameraLink): CameraLink
}

/** Kept apart from [BindingsModule] so tests that replace the USB link still get the demo camera. */
@Module
@InstallIn(SingletonComponent::class)
abstract class DemoModule {
    @Binds
    abstract fun demoCamera(impl: RenderedDemoCamera): DemoCamera
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DevelopModule {
    @Binds
    abstract fun imageDecoder(impl: AndroidImageDecoder): ImageDecoder

    @Binds
    abstract fun lutStore(impl: DataStoreLuts): LutStore

    @Binds
    abstract fun exporter(impl: GalleryExporter): PhotoExporter
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsModule {
    @Binds
    abstract fun settings(impl: DataStoreSettings): SettingsStore

    @Binds
    abstract fun presets(impl: DataStorePresets): PresetStore

    @Binds
    abstract fun shotFeedback(impl: VibratingShotFeedback): ShotFeedback
}
