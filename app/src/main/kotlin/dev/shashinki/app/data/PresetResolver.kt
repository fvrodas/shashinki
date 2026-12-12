package dev.shashinki.app.data

import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.ExposureFormat
import dev.shashinki.ptp.nikon.ExposureException
import dev.shashinki.ptp.nikon.Kind
import kotlin.time.Duration

/** Whether a preset can be applied to the connected camera, and the raw values to write if so. */
sealed interface Resolution {
    /** Write these values (empty for an interval-only preset). */
    data class Ready(val raws: Map<Kind, Long>) : Resolution

    /** The camera doesn't offer [text] for [kind] (or doesn't have the setting at all). */
    data class Unsupported(val kind: Kind, val text: String) : Resolution

    /** The camera offers the value but [kind] can't change now (mode dial, read-only). */
    data class Locked(val kind: Kind) : Resolution

    /** The exposure hasn't been read yet. */
    data object NoCamera : Resolution
}

/** Matches presets against the camera's offered values with [dev.shashinki.ptp.nikon.Setting.match]. */
object PresetResolver {
    fun resolve(preset: Preset, exposure: Exposure?): Resolution {
        val wanted = wanted(preset)
        if (wanted.isEmpty()) return Resolution.Ready(emptyMap())
        if (exposure == null) return Resolution.NoCamera
        val raws = mutableMapOf<Kind, Long>()
        for ((kind, text) in wanted) {
            raws[kind] = match(exposure, kind, text) ?: return Resolution.Unsupported(kind, text)
        }
        // Report missing values before locks: an unsupported preset stays unusable whatever the dial says.
        wanted.keys.firstOrNull { !exposure[it].editable }?.let { return Resolution.Locked(it) }
        return Resolution.Ready(raws)
    }

    /** Whether the camera and the interval fields already hold everything [preset] sets. */
    fun isCurrent(preset: Preset, exposure: Exposure?, every: Duration?, count: Int?): Boolean {
        val wanted = wanted(preset)
        if (wanted.isNotEmpty()) {
            if (exposure == null) return false
            if (wanted.any { (kind, text) -> match(exposure, kind, text) != exposure[kind].value }) return false
        }
        val iv = preset.interval ?: return true
        return iv.every == every && iv.count == count
    }

    /**
     * Captures the camera's supported settings as preset text: the value applying it would write
     * (an ambiguous D70 reading such as `1/8000|6400` is saved as `1/6400`, what a write sets).
     */
    fun capture(exposure: Exposure): PresetExposure {
        fun text(kind: Kind) = exposure[kind].takeIf { it.supported }?.let { ExposureFormat.format(it.code, it.value) }
        return PresetExposure(text(Kind.APERTURE), text(Kind.SHUTTER), text(Kind.ISO))
    }

    private fun wanted(preset: Preset): Map<Kind, String> {
        val e = preset.exposure ?: return emptyMap()
        return buildMap {
            e.aperture?.let { put(Kind.APERTURE, it) }
            e.shutter?.let { put(Kind.SHUTTER, it) }
            e.iso?.let { put(Kind.ISO, it) }
        }
    }

    private fun match(exposure: Exposure, kind: Kind, text: String): Long? {
        val setting = exposure[kind].takeIf { it.supported } ?: return null
        return try {
            setting.match(text)
        } catch (_: ExposureException) {
            null
        }
    }
}
