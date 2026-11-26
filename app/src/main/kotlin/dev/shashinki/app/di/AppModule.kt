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
import dev.shashinki.app.data.UsbCameraLink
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
