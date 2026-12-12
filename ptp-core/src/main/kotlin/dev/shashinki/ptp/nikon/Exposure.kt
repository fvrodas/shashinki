package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.PropDesc
import dev.shashinki.ptp.PropForm
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** An adjustable exposure setting, in display order. */
public enum class Kind(private val label: String) {
    APERTURE("Aperture"),
    SHUTTER("Shutter"),
    ISO("ISO"),
    ;

    override fun toString(): String = label
}

/** Why a setting can't be changed right now. */
public sealed interface Lock {
    /** An English description for logs and tests. The app shows its own localized text. */
    public fun describe(): String

    /** The camera reports the property as read-only. */
    public data object ReadOnly : Lock {
        override fun describe(): String = "read-only"
    }

    /** Reading the property failed; see [Setting.error]. */
    public data object Unreadable : Lock {
        override fun describe(): String = "unreadable"
    }

    /** The mode dial makes the camera choose this value. */
    public data class ModeDial(val kind: Kind, val mode: Long) : Lock {
        override fun describe(): String {
            val use = when (kind) {
                Kind.APERTURE -> "A/M"
                Kind.SHUTTER -> "S/M"
                Kind.ISO -> "P/S/A/M"
            }
            return "set by camera in ${ExposureMode.shortName(mode)} mode — use $use"
        }
    }

    public companion object {
        /** The mode-dial lock for [kind] in [mode], or `null` if the dial allows changing it. */
        public fun forMode(kind: Kind, mode: Long): Lock? {
            val editable = when (kind) {
                Kind.APERTURE -> mode == ExposureMode.MANUAL || mode == ExposureMode.APERTURE
                Kind.SHUTTER -> mode == ExposureMode.MANUAL || mode == ExposureMode.SHUTTER
                Kind.ISO -> mode <= ExposureMode.SHUTTER
            }
            return if (editable) null else ModeDial(kind, mode)
        }
    }
}

/** One exposure setting as the camera currently describes it. */
public data class Setting(
    val kind: Kind,
    /** The property used on this body, or 0 if the camera has none. */
    val code: Int,
    /** `null` if unsupported or unreadable. */
    val desc: PropDesc?,
    /** Why it can't change now, or `null` if it can. */
    val lock: Lock? = null,
    /** The read error, if reading failed. */
    val error: Throwable? = null,
) {
    /** Whether the camera exposes this setting. */
    val supported: Boolean get() = desc != null

    /** Whether the value can be changed now. */
    val editable: Boolean get() = desc != null && lock == null && values.isNotEmpty()

    /** The raw current value (0 if unsupported). */
    val value: Long get() = desc?.current ?: 0

    /**
     * The current value as read, or `—`. A reading that could be two speeds shows both
     * (`1/8000|6400`, see [ExposureFormat.formatReading]).
     */
    val text: String get() = desc?.let { ExposureFormat.formatReading(code, it.current) } ?: "—"

    /**
     * Allowed raw values, sorted by magnitude: aperture wide → narrow, shutter fast → slow
     * (Bulb last), ISO low → high. A range form is expanded (at most 1000 values).
     */
    val values: List<Long> by lazy {
        val raw = when (val form = desc?.form) {
            is PropForm.Enumeration -> form.values
            is PropForm.Range -> buildList {
                val step = if (form.step > 0) form.step else 1
                var x = form.min
                while (x <= form.max && size < 1000) {
                    add(x)
                    x += step
                }
            }
            PropForm.None, null -> emptyList()
        }
        raw.sortedBy { ExposureFormat.magnitude(code, it) }
    }

    /**
     * The allowed value [dir] steps (±1) from the current one, or `null` at either end.
     * If the current value isn't in the list, it steps to the nearest value in that direction.
     */
    public fun step(dir: Int): Long? {
        val vals = values
        if (vals.isEmpty()) return null
        val cur = ExposureFormat.magnitude(code, value)
        var i = vals.indexOfFirst { ExposureFormat.magnitude(code, it) >= cur }.let { if (it < 0) vals.size else it }
        if (i < vals.size && vals[i] != value && dir > 0) i-- // not in the list: the next one up is vals[i]
        return vals.getOrNull(i + dir)
    }

    /**
     * Parses user text (`5.6`, `f/8`, `1/250`, `2.5`, `30"`, `0.5s`, `bulb`, `iso 400`) and returns
     * the closest offered value within 6% (|ln ratio| ≤ 0.06).
     *
     * @throws ExposureException.Unparseable or [ExposureException.NoMatch].
     */
    public fun match(text: String): Long {
        val vals = values
        if (vals.isEmpty()) throw ExposureException.NoMatch(kind, text, emptyList())
        val want = ExposureFormat.parseMagnitude(kind, text) ?: throw ExposureException.Unparseable(kind, text)
        var best = 0L
        var bestD = Double.POSITIVE_INFINITY
        for (v in vals) {
            val m = ExposureFormat.magnitude(code, v)
            val d = when {
                want.isInfinite() && m.isInfinite() -> 0.0
                want.isInfinite() || m.isInfinite() -> Double.POSITIVE_INFINITY
                else -> abs(ln(m / want))
            }
            if (d < bestD) {
                best = v
                bestD = d
            }
        }
        if (bestD > MATCH_TOLERANCE) {
            throw ExposureException.NoMatch(kind, text, vals.map { ExposureFormat.format(code, it) })
        }
        return best
    }

    private companion object {
        const val MATCH_TOLERANCE = 0.06
    }
}

/** A snapshot of the camera's exposure state. */
public data class Exposure(
    /** Mode dial value (see [ExposureMode]), or `null` if the body doesn't report it. */
    val mode: Long?,
    /** Battery percent, or `null` if unknown. */
    val battery: Long?,
    /** One entry per [Kind], in [Kind] order. */
    val settings: List<Setting>,
) {
    public operator fun get(kind: Kind): Setting = settings[kind.ordinal]

    /** The mode as text, or `unknown`. */
    val modeText: String get() = mode?.let(ExposureMode::name) ?: "unknown"

    /** Whether the shutter is set to Bulb. */
    val isBulb: Boolean
        get() = this[Kind.SHUTTER].let { it.supported && ExposureFormat.magnitude(it.code, it.value).isInfinite() }

    /** The current shutter time, or [Duration.ZERO] if unknown or Bulb. */
    val shutter: Duration
        get() {
            val s = this[Kind.SHUTTER]
            if (!s.supported) return Duration.ZERO
            val m = ExposureFormat.magnitude(s.code, s.value)
            return if (m.isInfinite()) Duration.ZERO else m.seconds
        }
}

/** Converts raw exposure values to magnitudes and display text, as the camera shows them. */
public object ExposureFormat {
    /** The standard 1/3-stop shutter series, in seconds. */
    private val nominalShutter: List<Double> =
        listOf(30.0, 25.0, 20.0, 15.0, 13.0, 10.0, 8.0, 6.0, 5.0, 4.0, 3.0, 2.5, 2.0, 1.6, 1.3, 1.0, 0.8, 0.6, 0.5, 0.4, 0.3) +
            listOf(
                4, 5, 6, 8, 10, 13, 15, 20, 25, 30, 40, 50, 60, 80, 100, 125, 160, 200, 250,
                320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000,
            ).map { 1.0 / it }

    /** A sortable, comparable number for a raw value: f-number, seconds (Bulb = +∞) or ISO. */
    public fun magnitude(code: Int, v: Long): Double = when (code) {
        Nikon.PROP_F_NUMBER -> v / 100.0
        Nikon.PROP_EXPOSURE_TIME -> if (v == Nikon.SHUTTER_BULB) Double.POSITIVE_INFINITY else nominalSeconds(v / 10000.0)
        Nikon.PROP_NIKON_SHUTTER -> {
            val u = v and 0xFFFFFFFFL
            val num = (u ushr 16).toDouble()
            val den = (u and 0xFFFF).toDouble()
            if (u == Nikon.SHUTTER_BULB || den == 0.0) Double.POSITIVE_INFINITY else num / den
        }
        else -> v.toDouble()
    }

    /**
     * Restores the nominal speed for a 0x500D value. 0x500D counts in 1/10000 s and the D70 drops
     * the fraction, so fast speeds can share a value: 1/8000 and 1/6400 both arrive as 1, 1/5000 and
     * 1/4000 as 2. Written back, the D70 sets the *slower* speed of the pair (✅ D70 hardware), so a
     * value that some nominal speeds truncate to is labelled as the slowest of them. Other values
     * (e.g. 3333 for 0.3") snap to the nearest nominal speed within half a stop.
     */
    internal fun nominalSeconds(s: Double): Double {
        if (s <= 0) return s
        val truncating = truncatingTo(s)
        if (truncating.isNotEmpty()) return truncating.max()
        var best = s
        var bestD = 0.5
        for (n in nominalShutter) {
            val d = abs(log2(s / n))
            if (d < bestD) {
                best = n
                bestD = d
            }
        }
        return best
    }

    /** The nominal speeds whose 0x500D value is [s] after truncation, slowest first. */
    private fun truncatingTo(s: Double): List<Double> {
        val units = (s * 10000).roundToLong()
        return nominalShutter.filter { floor(it * 10000 + 1e-9).toLong() == units }.sortedDescending()
    }

    /**
     * Renders a value read from the camera. Like [format], except that a 0x500D value two speeds
     * share shows both, fastest first: the D70 reports 1 at 1/8000 and at 1/6400 alike (✅ D70
     * hardware), so `1/8000|6400`, and `1/5000|4000` for 2. [format] gives the speed a write sets.
     */
    public fun formatReading(code: Int, v: Long): String {
        if (code != Nikon.PROP_EXPOSURE_TIME || v == Nikon.SHUTTER_BULB || v <= 0) return format(code, v)
        val speeds = truncatingTo(v / 10000.0)
        if (speeds.size < 2) return format(code, v)
        return speeds.reversed().joinToString("|") { formatSeconds(it) }.replace("|1/", "|")
    }

    /** Renders a raw value: `f/5.6`, `1/250`, `2.5"`, `Bulb`, `ISO 400`, `80%`. */
    public fun format(code: Int, v: Long): String = when (code) {
        Nikon.PROP_F_NUMBER -> "f/" + number(v / 100.0)
        Nikon.PROP_EXPOSURE_TIME, Nikon.PROP_NIKON_SHUTTER -> {
            val s = magnitude(code, v)
            if (s.isInfinite()) "Bulb" else formatSeconds(s)
        }
        Nikon.PROP_EXPOSURE_INDEX -> "ISO $v"
        Nikon.PROP_EXPOSURE_PROGRAM -> ExposureMode.name(v)
        Nikon.PROP_BATTERY_LEVEL -> "$v%"
        else -> v.toString()
    }

    /** Renders an exposure time: below 0.3 s as `1/N`, otherwise seconds with one decimal and `"`. */
    public fun formatSeconds(s: Double): String = when {
        s <= 0 -> "0"
        s < 0.3 -> "1/${(1 / s).roundToLong()}"
        else -> number((s * 10).roundToLong() / 10.0) + "\""
    }

    /** Parses user text into a magnitude for [kind], or `null` if it isn't one. Bulb is +∞. */
    internal fun parseMagnitude(kind: Kind, text: String): Double? {
        var t = text.trim().lowercase()
        when (kind) {
            Kind.APERTURE -> t = t.removePrefix("f/").removePrefix("f")
            Kind.SHUTTER -> {
                if (t == "bulb" || t == "b") return Double.POSITIVE_INFINITY
                t = t.removeSuffix("\"").removeSuffix("s")
                if ('/' in t) {
                    val n = positive(t.substringBefore('/')) ?: return null
                    val d = positive(t.substringAfter('/')) ?: return null
                    return n / d
                }
            }
            Kind.ISO -> t = t.removePrefix("iso").trim()
        }
        return positive(t)
    }

    private val decimal = Regex("""\d+(\.\d*)?|\.\d+""")

    private fun positive(s: String): Double? =
        s.trim().takeIf { decimal.matches(it) }?.toDouble()?.takeIf { it > 0 }

    /** Shortest decimal text: 8.0 → `8`, 5.6 → `5.6`. */
    private fun number(d: Double): String =
        if (d == d.roundToLong().toDouble()) d.roundToLong().toString()
        else BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
}
