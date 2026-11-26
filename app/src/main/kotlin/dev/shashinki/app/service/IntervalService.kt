package dev.shashinki.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.IntervalController
import dev.shashinki.ptp.MonotonicClock
import dev.shashinki.ptp.nikon.IntervalPlan
import dev.shashinki.ptp.nikon.IntervalSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Owns an interval run so it survives the activity and the screen turning off.
 *
 * With a real camera it runs in the foreground (type `connectedDevice`, which needs the USB
 * permission the app already holds) with a partial wake lock. Demo runs have no USB device, so they
 * run as a plain started service; they stop if the system reclaims the app.
 */
@AndroidEntryPoint
class IntervalService : Service() {
    @Inject lateinit var controller: IntervalController

    @Inject lateinit var repository: CameraRepository

    @Inject lateinit var clock: MonotonicClock

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notifications: IntervalNotifications
    private var wakeLock: PowerManager.WakeLock? = null
    private var runJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        notifications = IntervalNotifications(this).also { it.createChannels() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> controller.stop()
            ACTION_START -> start(intent)
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        if (runJob?.isActive == true) return
        val plan = IntervalPlan(
            every = intent.getLongExtra(EXTRA_EVERY_MS, 0).milliseconds,
            count = intent.getIntExtra(EXTRA_COUNT, 0),
            delay = intent.getLongExtra(EXTRA_DELAY_MS, 0).milliseconds,
        )
        // A new run replaces the previous run's summary.
        getSystemService(android.app.NotificationManager::class.java).cancel(IntervalNotifications.ID_SUMMARY)
        val first = notifications.running(controller.progress.value.copy(plan = plan, current = 1), null, battery())
        if (intent.getBooleanExtra(EXTRA_FOREGROUND, true)) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            ServiceCompat.startForeground(this, IntervalNotifications.ID_RUNNING, first, type)
        } else {
            notifications.notify(IntervalNotifications.ID_RUNNING, first)
        }
        acquireWakeLock(plan)
        runJob = scope.launch {
            val updates = launch {
                combine(controller.progress, repository.state) { p, s -> p to batteryOf(s) }
                    .distinctUntilChanged()
                    .collect { (p, battery) ->
                        if (p.running) {
                            val next = p.nextAtMs?.let { it - clock.nowMs() }?.takeIf { it > 0 }
                            notifications.notify(IntervalNotifications.ID_RUNNING, notifications.running(p, next, battery))
                        }
                    }
            }
            val summary = try {
                controller.run(plan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                IntervalSummary(error = e)
            } finally {
                updates.cancel()
            }
            ServiceCompat.stopForeground(this@IntervalService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            cancelRunningNotification()
            notifications.notify(IntervalNotifications.ID_SUMMARY, notifications.summary(summary))
            releaseWakeLock()
            stopSelf()
        }
    }

    override fun onDestroy() {
        controller.stop()
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun battery(): Long? = batteryOf(repository.state.value)

    private fun batteryOf(state: CameraState): Long? = (state as? CameraState.Connected)?.exposure?.battery

    private fun cancelRunningNotification() {
        getSystemService(android.app.NotificationManager::class.java).cancel(IntervalNotifications.ID_RUNNING)
    }

    private fun acquireWakeLock(plan: IntervalPlan) {
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // Bounded, so a stuck run can't hold the CPU forever.
            acquire((plan.totalDuration + 5.minutes).inWholeMilliseconds)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "dev.shashinki.app.action.START_INTERVAL"
        const val ACTION_STOP = "dev.shashinki.app.action.STOP_INTERVAL"
        private const val EXTRA_EVERY_MS = "every_ms"
        private const val EXTRA_COUNT = "count"
        private const val EXTRA_DELAY_MS = "delay_ms"
        private const val EXTRA_FOREGROUND = "foreground"
        internal const val WAKE_LOCK_TAG = "shashinki:interval"

        /** Starts [plan]. [foreground] must be false for the demo camera (no USB device to justify the type). */
        fun start(context: Context, plan: IntervalPlan, foreground: Boolean) {
            val intent = Intent(context, IntervalService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_EVERY_MS, plan.every.inWholeMilliseconds)
                .putExtra(EXTRA_COUNT, plan.count)
                .putExtra(EXTRA_DELAY_MS, plan.delay.inWholeMilliseconds)
                .putExtra(EXTRA_FOREGROUND, foreground)
            if (foreground) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, IntervalService::class.java).setAction(ACTION_STOP))
        }
    }
}
