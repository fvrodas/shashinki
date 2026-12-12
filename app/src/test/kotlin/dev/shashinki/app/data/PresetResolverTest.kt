package dev.shashinki.app.data

import dev.shashinki.ptp.DataType
import dev.shashinki.ptp.PropDesc
import dev.shashinki.ptp.PropForm
import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.Lock
import dev.shashinki.ptp.nikon.Nikon
import dev.shashinki.ptp.nikon.Setting
import dev.shashinki.ptp.nikon.fake.FakeCamera
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PresetResolverTest {
    private fun setting(kind: Kind, code: Int, current: Long, values: List<Long>, mode: Long = ExposureMode.MANUAL) =
        Setting(kind, code, PropDesc(code, DataType.UINT32, true, current, current, PropForm.Enumeration(values)), Lock.forMode(kind, mode))

    /** The demo camera's value tables: f/3.5–f/22, whole-stop shutter 1/2000–30", ISO 200–1600. */
    private fun demo(
        mode: Long = ExposureMode.MANUAL,
        ap: Long = 800,
        ss: Long = 40,
        iso: Long = 200,
    ) = Exposure(
        mode,
        100,
        listOf(
            setting(Kind.APERTURE, Nikon.PROP_F_NUMBER, ap, FakeCamera.APERTURES, mode),
            setting(Kind.SHUTTER, Nikon.PROP_EXPOSURE_TIME, ss, FakeCamera.SHUTTERS, mode),
            setting(Kind.ISO, Nikon.PROP_EXPOSURE_INDEX, iso, FakeCamera.ISOS, mode),
        ),
    )

    @Test
    fun builtInsMissingAValueAreUnsupported() {
        val results = BuiltInPresets.all.associate { it.id to PresetResolver.resolve(it, demo()) }
        // The demo body has no 25" shutter.
        assertEquals(Resolution.Unsupported(Kind.SHUTTER, "25\""), results["b-milkyway"])
        assertEquals(5, results.values.count { it is Resolution.Ready })
    }

    @Test
    fun valuesAreMatchedToTheBodysRawEncoding() {
        val day = BuiltInPresets.all.first { it.id == "b-day" }
        assertEquals(Resolution.Ready(mapOf(Kind.APERTURE to 800L, Kind.SHUTTER to 40L, Kind.ISO to 200L)), PresetResolver.resolve(day, demo()))

        // Bodies that report shutter as 0xD100 (num << 16 | den) still match "1/250".
        val d100 = demo().let { e ->
            val shutters = listOf((1L shl 16) or 250, (1L shl 16) or 125, (30L shl 16) or 1)
            e.copy(settings = e.settings.toMutableList().also { it[1] = setting(Kind.SHUTTER, Nikon.PROP_NIKON_SHUTTER, shutters[0], shutters) })
        }
        val ready = PresetResolver.resolve(day, d100) as Resolution.Ready
        assertEquals((1L shl 16) or 250, ready.raws[Kind.SHUTTER])
    }

    @Test
    fun aModeDialLockIsReported() {
        val day = BuiltInPresets.all.first { it.id == "b-day" }
        assertEquals(Resolution.Locked(Kind.SHUTTER), PresetResolver.resolve(day, demo(mode = ExposureMode.APERTURE)))
    }

    @Test
    fun intervalOnlyPresetsAlwaysApply() {
        val p = Preset("u", "Every 5", interval = PresetInterval(5.seconds, 10))
        assertEquals(Resolution.Ready(emptyMap()), PresetResolver.resolve(p, null))
        assertEquals(Resolution.Ready(emptyMap()), PresetResolver.resolve(p, demo(mode = ExposureMode.PROGRAM)))
    }

    @Test
    fun noExposureYetMeansNoCamera() {
        assertEquals(Resolution.NoCamera, PresetResolver.resolve(BuiltInPresets.all.first(), null))
    }

    @Test
    fun currentNeedsExposureAndInterval() {
        val day = BuiltInPresets.all.first { it.id == "b-day" }
        assertTrue(PresetResolver.isCurrent(day, demo(), 5.seconds, 360))
        assertFalse(PresetResolver.isCurrent(day, demo(), 5.seconds, 10))
        assertFalse(PresetResolver.isCurrent(day, demo(iso = 400), 5.seconds, 360))
        val daylight = BuiltInPresets.all.first { it.id == "b-daylight" }
        assertTrue(PresetResolver.isCurrent(daylight, demo(ap = 560), null, null))
    }

    @Test
    fun captureUsesTheDisplayedText() {
        assertEquals(PresetExposure("f/8", "1/250", "ISO 200"), PresetResolver.capture(demo()))
    }
}
