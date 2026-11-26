package dev.shashinki.ptp.android

import android.os.SystemClock
import dev.shashinki.ptp.MonotonicClock

/** [MonotonicClock] on Android: `SystemClock.elapsedRealtime()`, which keeps counting in deep sleep. */
public val AndroidClock: MonotonicClock = MonotonicClock { SystemClock.elapsedRealtime() }
