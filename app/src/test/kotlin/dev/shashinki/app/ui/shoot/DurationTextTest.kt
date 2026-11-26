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
}
