package dev.shashinki.app.data

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A named exposure and/or interval setup.
 *
 * Exposure values are kept as the text the camera displays (`f/5.6`, `1/250`, `25"`, `ISO 400`), not
 * raw values: raw encodings differ between bodies (0x500D vs 0xD100), so they are matched against the
 * connected camera's offered values when applied (D34).
 */
data class Preset(
    val id: String,
    val name: String,
    val exposure: PresetExposure? = null,
    val interval: PresetInterval? = null,
    val builtIn: Boolean = false,
)

/** Exposure text per setting; `null` leaves that setting as it is. */
data class PresetExposure(
    val aperture: String? = null,
    val shutter: String? = null,
    val iso: String? = null,
)

/** Every [every], [count] shots. The start delay is not part of a preset. */
data class PresetInterval(val every: Duration, val count: Int)

/** Presets shipped with the app. They are listed only when the camera offers all their values. */
object BuiltInPresets {
    val all: List<Preset> = listOf(
        builtIn("b-milkyway", "Milky Way", "f/3.5", "25\"", "ISO 1600", 30, 120),
        builtIn("b-trails", "Star trails", "f/5.6", "30\"", "ISO 400", 32, 240),
        builtIn("b-day", "Day timelapse", "f/8", "1/250", "ISO 200", 5, 360),
        builtIn("b-sunset", "Sunset timelapse", "f/8", "1/60", "ISO 200", 10, 180),
        builtIn("b-city", "Night city", "f/8", "8\"", "ISO 200", 10, 200),
        builtIn("b-daylight", "Daylight", "f/5.6", "1/250", "ISO 200", null, null),
    )

    private fun builtIn(id: String, name: String, ap: String, ss: String, iso: String, everySec: Int?, count: Int?) = Preset(
        id = id,
        name = name,
        exposure = PresetExposure(ap, ss, iso),
        interval = if (everySec != null && count != null) PresetInterval(everySec.seconds, count) else null,
        builtIn = true,
    )
}
