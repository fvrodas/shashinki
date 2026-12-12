package dev.shashinki.ptp.nikon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExposureFormatTest {
    @Test
    fun `a reading two speeds share shows both`() {
        // ✅ D70: the body reports 1 at both 1/8000 and 1/6400.
        assertEquals("1/8000|6400", ExposureFormat.formatReading(Nikon.PROP_EXPOSURE_TIME, 1))
        assertEquals("1/5000|4000", ExposureFormat.formatReading(Nikon.PROP_EXPOSURE_TIME, 2))
        assertEquals("1/3200", ExposureFormat.formatReading(Nikon.PROP_EXPOSURE_TIME, 3))
        assertEquals("1/250", ExposureFormat.formatReading(Nikon.PROP_EXPOSURE_TIME, 40))
        assertEquals("Bulb", ExposureFormat.formatReading(Nikon.PROP_EXPOSURE_TIME, Nikon.SHUTTER_BULB))
        assertEquals("f/5.6", ExposureFormat.formatReading(Nikon.PROP_F_NUMBER, 560))
    }

    @Test
    fun `values format as the camera displays them`() {
        val cases = listOf(
            Triple(Nikon.PROP_F_NUMBER, 560L, "f/5.6"),
            Triple(Nikon.PROP_F_NUMBER, 800L, "f/8"),
            Triple(Nikon.PROP_F_NUMBER, 2200L, "f/22"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 40L, "1/250"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 167L, "1/60"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 5000L, "0.5\""),
            Triple(Nikon.PROP_EXPOSURE_TIME, 25000L, "2.5\""),
            Triple(Nikon.PROP_EXPOSURE_TIME, 300000L, "30\""),
            // D70 raw values: 1/10000 s units truncate the fast speeds. 1/8000 and 1/6400 both
            // truncate to 1, 1/5000 and 1/4000 to 2; written back, the D70 sets the slower one
            // (verified on hardware), so that is the label.
            Triple(Nikon.PROP_EXPOSURE_TIME, 1L, "1/6400"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 2L, "1/4000"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 3L, "1/3200"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 4L, "1/2500"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 6L, "1/1600"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 31L, "1/320"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 62L, "1/160"),
            Triple(Nikon.PROP_EXPOSURE_TIME, 3333L, "0.3\""),
            Triple(Nikon.PROP_EXPOSURE_TIME, Nikon.SHUTTER_BULB, "Bulb"),
            Triple(Nikon.PROP_NIKON_SHUTTER, (1L shl 16) or 250, "1/250"),
            Triple(Nikon.PROP_NIKON_SHUTTER, (30L shl 16) or 1, "30\""),
            Triple(Nikon.PROP_NIKON_SHUTTER, Nikon.SHUTTER_BULB, "Bulb"),
            Triple(Nikon.PROP_EXPOSURE_INDEX, 400L, "ISO 400"),
            Triple(Nikon.PROP_EXPOSURE_PROGRAM, ExposureMode.APERTURE, "A (aperture priority)"),
            Triple(Nikon.PROP_EXPOSURE_PROGRAM, 0x8016L, "Auto (flash off)"),
            Triple(Nikon.PROP_BATTERY_LEVEL, 80L, "80%"),
        )
        for ((code, v, want) in cases) {
            assertEquals(want, ExposureFormat.format(code, v), "format(0x%04X, %d)".format(code, v))
        }
    }

    @Test
    fun `seconds formatting switches to fractions below 0_3 s`() {
        assertEquals("1/4", ExposureFormat.formatSeconds(0.25))
        assertEquals("0.3\"", ExposureFormat.formatSeconds(0.3))
        assertEquals("1.3\"", ExposureFormat.formatSeconds(1.3))
        assertEquals("0", ExposureFormat.formatSeconds(0.0))
    }

    @Test
    fun `parsing accepts the documented forms`() {
        val p = ExposureFormat::parseMagnitude
        assertEquals(5.6, p(Kind.APERTURE, "5.6"))
        assertEquals(8.0, p(Kind.APERTURE, "f/8"))
        assertEquals(8.0, p(Kind.APERTURE, "F8"))
        assertEquals(1 / 250.0, p(Kind.SHUTTER, "1/250"))
        assertEquals(30.0, p(Kind.SHUTTER, "30\""))
        assertEquals(0.5, p(Kind.SHUTTER, "0.5s"))
        assertEquals(Double.POSITIVE_INFINITY, p(Kind.SHUTTER, "Bulb"))
        assertEquals(400.0, p(Kind.ISO, "iso 400"))
        assertEquals(400.0, p(Kind.ISO, "ISO400"))
        for (bad in listOf("", "abc", "-1", "0", "1/0", "5.6f", "Infinity", "1e3")) {
            assertNull(p(Kind.SHUTTER, bad), bad)
        }
    }

    @Test
    fun `mode-dial locks follow the D70 rules`() {
        fun editable(kind: Kind, mode: Long) = Lock.forMode(kind, mode) == null
        val m = ExposureMode
        assertEquals(listOf(true, false, true, false), listOf(m.MANUAL, m.PROGRAM, m.APERTURE, m.SHUTTER).map { editable(Kind.APERTURE, it) })
        assertEquals(listOf(true, false, false, true), listOf(m.MANUAL, m.PROGRAM, m.APERTURE, m.SHUTTER).map { editable(Kind.SHUTTER, it) })
        assertEquals(listOf(true, true, true, true), listOf(m.MANUAL, m.PROGRAM, m.APERTURE, m.SHUTTER).map { editable(Kind.ISO, it) })
        Kind.entries.forEach { assertEquals(false, editable(it, 0x8010), "$it in Auto") }
        assertEquals("set by camera in A mode — use S/M", Lock.forMode(Kind.SHUTTER, m.APERTURE)?.describe())
    }

    @Test
    fun `speeds the D70 can't set through 0x500D don't match`() {
        val values = listOf(1L, 2L, 3L, 4L, 5L, 40L)
        val shutter = Setting(Kind.SHUTTER, Nikon.PROP_EXPOSURE_TIME, dev.shashinki.ptp.PropDesc(Nikon.PROP_EXPOSURE_TIME, dev.shashinki.ptp.DataType.UINT32, true, 40, 40, dev.shashinki.ptp.PropForm.Enumeration(values)))
        assertEquals(listOf("1/6400", "1/4000", "1/3200", "1/2500", "1/2000", "1/250"), shutter.values.map { ExposureFormat.format(shutter.code, it) })
        assertEquals(1L, shutter.match("1/6400"))
        assertEquals(2L, shutter.match("1/4000"))
        kotlin.test.assertFailsWith<ExposureException.NoMatch> { shutter.match("1/8000") }
    }
}
