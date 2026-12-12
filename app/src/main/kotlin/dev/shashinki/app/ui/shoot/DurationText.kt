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

/** Digits a minutes:seconds field holds: `MMSS`, so at most 99:59. */
const val CLOCK_DIGITS = 4

/** Keeps only digits, at most [CLOCK_DIGITS]; extra digits typed into a full field are ignored. */
fun clockDigits(text: String): String = text.filter { it in '0'..'9' }.take(CLOCK_DIGITS)

/** Longest time a four-digit field can show: 99:59. */
private const val MAX_CLOCK_SECONDS = 99L * 60 + 59

/**
 * Reads the digits of a minutes:seconds field, filled from the right: `30` is 0:30, `130` is 1:30,
 * `1500` is 15:00. Seconds past 59 carry into minutes (`1580` is 16:20), capped at 99:59.
 * Returns `null` for no digits or anything that isn't up to four digits.
 */
fun parseClockDigits(digits: String): Duration? {
    if (digits.isEmpty() || digits.length > CLOCK_DIGITS || digits.any { it !in '0'..'9' }) return null
    val padded = digits.padStart(CLOCK_DIGITS, '0')
    val total = (padded.take(2).toLong() * 60 + padded.takeLast(2).toLong()).coerceAtMost(MAX_CLOCK_SECONDS)
    return (total * 1000).milliseconds
}

/** Rewrites field digits with seconds carried into minutes: `1580` → `1620`, `80` → `120`. Empty stays empty. */
fun normalizeClockDigits(digits: String): String = parseClockDigits(digits)?.let(::clockDigitsOf) ?: digits

/** The field digits for [d] (whole seconds, rounded up, at most 99:59): 30 s → `30`, 15 min → `1500`. */
fun clockDigitsOf(d: Duration): String {
    val total = ((d.inWholeMilliseconds + 999) / 1000).coerceIn(0, MAX_CLOCK_SECONDS)
    return (total / 60 * 100 + total % 60).toString()
}

/** Shows field digits as `MM:SS`, e.g. `130` → `01:30`. */
fun clockMask(digits: String): String {
    val p = digits.padStart(CLOCK_DIGITS, '0')
    return p.take(2) + ":" + p.takeLast(2)
}

/** Converts a field saved in the old free-text form (`10` seconds, `2.5`, `1:30`) to digits, or `""`. */
fun legacyToClockDigits(text: String): String = parseDurationInput(text)?.let(::clockDigitsOf) ?: ""

