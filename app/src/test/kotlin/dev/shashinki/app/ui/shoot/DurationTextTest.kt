package dev.shashinki.app.ui.shoot

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DurationTextTest {
    @Test
    fun parsesSecondsAndClockForms() {
        assertEquals(10.seconds, parseDurationInput("10"))
        assertEquals(2500.milliseconds, parseDurationInput("2.5"))
        assertEquals(10.seconds, parseDurationInput(" 10s "))
        assertEquals(90.seconds, parseDurationInput("1:30"))
        assertEquals(1.hours + 2.minutes + 3.seconds, parseDurationInput("1:02:03"))
        assertEquals(0.seconds, parseDurationInput("0"))
        listOf("", "abc", "-5", "1:60", "1:2:3:4", "1e3", "1:x").forEach { assertNull(parseDurationInput(it), it) }
    }

    @Test
    fun formatsClockAndSeconds() {
        assertEquals("0:09", formatClock(9.seconds))
        assertEquals("19:50", formatClock(19.minutes + 50.seconds))
        assertEquals("1:39:00", formatClock(99.minutes))
        assertEquals("2", formatSeconds(2.seconds))
        assertEquals("2.5", formatSeconds(2500.milliseconds))
    }

    @Test
    fun clockDigitsFillFromTheRight() {
        assertEquals(30.seconds, parseClockDigits("30"))
        assertEquals(15.minutes, parseClockDigits("1500"))
        assertEquals(90.seconds, parseClockDigits("130"))
        assertEquals(5.seconds, parseClockDigits("5"))
        assertEquals(0.seconds, parseClockDigits("0"))
        assertEquals(99.minutes + 59.seconds, parseClockDigits("9959"))
        listOf("", "12345", "1:30", "2.5").forEach { assertNull(parseClockDigits(it), it) }
    }

    @Test
    fun secondsPast59CarryIntoMinutes() {
        assertEquals(16.minutes + 20.seconds, parseClockDigits("1580"))
        assertEquals(75.seconds, parseClockDigits("75"))
        assertEquals(99.minutes + 59.seconds, parseClockDigits("9999")) // capped at what four digits show
        assertEquals("1620", normalizeClockDigits("1580"))
        assertEquals("115", normalizeClockDigits("75"))
        assertEquals("9959", normalizeClockDigits("9999"))
        assertEquals("1500", normalizeClockDigits("1500"))
        assertEquals("", normalizeClockDigits(""))
    }

    @Test
    fun clockFieldTextIsDigitsOnly() {
        assertEquals("1500", clockDigits("15:00"))
        assertEquals("1234", clockDigits("12345"))
        assertEquals("", clockDigits("abc"))
        assertEquals("00:30", clockMask("30"))
        assertEquals("15:00", clockMask("1500"))
        assertEquals("00:00", clockMask(""))
        assertEquals("1500", clockDigitsOf(15.minutes))
        assertEquals("30", clockDigitsOf(30.seconds))
        assertEquals("3", clockDigitsOf(2500.milliseconds)) // whole seconds, rounded up
        assertEquals("9959", clockDigitsOf(3.hours))
    }

    @Test
    fun legacySavedFieldsAreConverted() {
        assertEquals("210", legacyToClockDigits("130")) // the old form meant 130 seconds
        assertEquals("130", legacyToClockDigits("1:30"))
        assertEquals("10", legacyToClockDigits("10"))
        assertEquals("", legacyToClockDigits("junk"))
    }
}
