package dev.shashinki.app.service

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import dev.shashinki.app.data.CameraLink
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.FakeCameraLink
import dev.shashinki.app.data.IntervalController
import dev.shashinki.app.di.BindingsModule
import dev.shashinki.ptp.nikon.IntervalPlan
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@HiltAndroidTest
@UninstallModules(BindingsModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class IntervalServiceTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @BindValue
    @JvmField
    val link: CameraLink = FakeCameraLink()

    @Inject lateinit var repository: CameraRepository

    @Inject lateinit var controller: IntervalController

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val fake by lazy { (link as FakeCameraLink).cameras.getValue("d70") }

    @Before
    fun setUp() {
        (link as FakeCameraLink).plug()
        hilt.inject()
        pump { (repository.state.value as? CameraState.Connected)?.exposure != null }
    }

    /** Runs the main looper (and lets real camera threads work) until [done] or a timeout. */
    private fun pump(timeoutMs: Long = 10_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    private fun startService(plan: IntervalPlan): ServiceController<IntervalService> {
        val intent = Intent(context, IntervalService::class.java)
            .setAction(IntervalService.ACTION_START)
            .putExtra("every_ms", plan.every.inWholeMilliseconds)
            .putExtra("count", plan.count)
            .putExtra("delay_ms", plan.delay.inWholeMilliseconds)
            .putExtra("foreground", true)
        return Robolectric.buildService(IntervalService::class.java, intent).create().startCommand(0, 1)
    }

    private fun wakeLockHeld() = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

    private fun summaryPosted() =
        shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications
            .any { it.channelId == IntervalNotifications.CHANNEL_DONE }

    @Test
    fun runsInTheForegroundAndReleasesTheWakeLockWhenDone() {
        val service = startService(IntervalPlan(every = 50.milliseconds, count = 2))
        assertTrue(shadowOf(service.get()).isForegroundStopped.not())
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        assertTrue(wakeLockHeld())

        pump { controller.progress.value.summary != null }
        pump { shadowOf(service.get()).isStoppedBySelf }
        assertEquals(2, controller.progress.value.summary?.taken)
        assertEquals(2, fake.shots)
        assertFalse(wakeLockHeld())
        assertTrue(summaryPosted())
    }

    @Test
    fun stopActionEndsTheRunGracefully() {
        val service = startService(IntervalPlan(every = 30.seconds, count = 5))
        pump { controller.progress.value.taken == 1 }

        service.get().onStartCommand(Intent(context, IntervalService::class.java).setAction(IntervalService.ACTION_STOP), 0, 2)
        pump { shadowOf(service.get()).isStoppedBySelf }
        val summary = assertNotNull(controller.progress.value.summary)
        assertTrue(summary.cancelled)
        assertEquals(1, summary.taken)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun destroyingTheServiceStopsTheRunAndReleasesTheWakeLock() {
        val service = startService(IntervalPlan(every = 30.seconds, count = 5))
        pump { controller.progress.value.taken == 1 }
        service.destroy()
        assertFalse(wakeLockHeld())
    }
}
