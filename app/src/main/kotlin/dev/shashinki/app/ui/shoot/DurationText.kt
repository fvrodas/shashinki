package dev.shashinki.app.ui.shoot

import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Parses a duration typed by the user: seconds (`10`, `2.5`, `10s`) or clock form (`1:30`, `1:02:03`).
 * Returns `null` for anything else, including negative values.
 */
fun parseDurationInput(text: String): Duration? {
    val t = text.trim().removeSuffix("s").trim()
    if (t.isEmpty()) return null
    if (':' in t) {
        val parts = t.split(':')
        if (parts.size > 3 || parts.any { !it.matches(Regex("""\d+""")) }) return null
        val nums = parts.map { it.toLong() }
        if (nums.drop(1).any { it >= 60 }) return null
        val seconds = nums.fold(0L) { acc, n -> acc * 60 + n }
        return (seconds * 1000).milliseconds
    }
    if (!t.matches(Regex("""\d+(\.\d+)?|\.\d+"""))) return null
    val seconds = t.toDouble()
    if (seconds > MAX_SECONDS) return null
    return (seconds * 1000).roundToLong().milliseconds
}

/** `m:ss`, or `h:mm:ss` from one hour. */
fun formatClock(d: Duration): String {
    val total = d.inWholeSeconds.coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Seconds with at most one decimal: `2`, `2.5`. */
fun formatSeconds(d: Duration): String {
    val tenths = (d.inWholeMilliseconds / 100.0).roundToLong()
    return if (tenths % 10 == 0L) (tenths / 10).toString() else "%.1f".format(tenths / 10.0)
}

private const val MAX_SECONDS = 1_000_000.0
