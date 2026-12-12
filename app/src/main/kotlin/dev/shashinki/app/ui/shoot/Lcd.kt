package dev.shashinki.app.ui.shoot

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.shashinki.app.R
import dev.shashinki.app.ui.theme.Dseg14
import dev.shashinki.app.ui.theme.Shashinki
import dev.shashinki.app.ui.theme.SquareShape
import dev.shashinki.ptp.nikon.ExposureFormat
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import kotlin.math.ceil

/** What the camera-style LCD shows, as the camera's own top display would. */
data class LcdReadout(
    /**
     * `250` for 1/250, `30"` for 30 s, `--` when unknown. A reading that could be two speeds
     * is `8000|6400`; the display alternates between them.
     */
    val shutter: String,
    /** `5.6`, without `f/`. */
    val aperture: String,
    val iso: String,
    /** `M`, `A`, `S`, `P` or a scene-mode name; `null` if the body doesn't report it. */
    val mode: String?,
    /** Settings being written (blinking digits and the WR flag). */
    val writing: Set<Kind>,
    /** A single shot is exposing: the shutter digits blink. */
    val exposing: Boolean,
    /** Shots finished and the run's length while an interval runs. */
    val interval: Pair<Int, Int>?,
    val battery: Int?,
    /** Frames left on the card, e.g. `412` or `12K`, or `--`. */
    val frames: String,
    /** The full shutter text (`1/250`), for screen readers. */
    val shutterSpoken: String,
    val framesLeft: Long?,
)

/** Builds the LCD readout from the Shoot state; pending (debounced) values are shown, as on the controls. */
fun lcdReadout(state: ShootUiState): LcdReadout {
    val e = state.exposure
    fun text(kind: Kind): String? {
        val s = e?.get(kind)?.takeIf { it.supported } ?: return null
        // A pending value is one the app is writing, so its speed is known; a reading may not be.
        return state.pending[kind]?.let { ExposureFormat.format(s.code, it) } ?: s.text
    }
    val shutter = text(Kind.SHUTTER)
    return LcdReadout(
        shutter = shutter?.let { if (it == "Bulb") "bulb" else it.removePrefix("1/") } ?: NONE,
        aperture = text(Kind.APERTURE)?.removePrefix("f/") ?: NONE,
        iso = text(Kind.ISO)?.removePrefix("ISO ") ?: NONE,
        mode = e?.mode?.let { m -> ExposureMode.shortName(m).let { if (it.length <= 4) it else it.substringBefore(' ').uppercase().take(6) } },
        writing = state.pending.keys,
        exposing = state.capturing && !state.intervalRunning,
        interval = if (state.intervalRunning) state.intervalDone to state.intervalCount else null,
        battery = e?.battery?.toInt(),
        frames = state.framesLeft?.let(::framesText) ?: NONE,
        shutterSpoken = shutter?.replace("|", " or 1/") ?: NONE,
        framesLeft = state.framesLeft,
    )
}

/** Four digits fit the display; larger cards show thousands with `K`, like Nikon bodies do. */
internal fun framesText(n: Long): String = if (n <= 9999) n.toString() else "${n / 1000}K"

private const val NONE = "--"

/**
 * The camera-style top LCD from the prototype: shutter, aperture and ISO in segment digits over
 * ghost `8`s, and a status line with mode, PTP, WR and INT flags, battery and frames left.
 * Tapping it toggles the backlight. [compact] lays it out on one line for the landscape header.
 */
@Composable
fun Lcd(
    readout: LcdReadout,
    backlight: Boolean,
    onBacklight: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val c = Shashinki.colors
    val glass by animateColorAsState(if (backlight) c.lcdLit else c.lcd, tween(240), label = "backlight")
    val ink = c.lcdInk
    val ghost = ink.copy(alpha = if (backlight) 0.13f else 0.10f)
    // DSEG14 digits are wider than the UI font; these sizes keep the status flags visible during a run.
    val big = if (compact) 19.sp else 33.sp
    val small = if (compact) 14.sp else 22.sp
    val framesSize = if (compact) 14.sp else 19.sp
    val description = lcdDescription(readout, backlight)
    Box(
        modifier
            .background(c.lcdBezel, SquareShape)
            .padding(4.dp)
            .background(glass, SquareShape)
            .border(1.dp, Color.Black.copy(alpha = 0.45f), SquareShape)
            .drawBehind { drawRect(Color.Black.copy(alpha = 0.18f), size = Size(size.width, 3.dp.toPx())) }
            .toggleable(value = backlight, role = Role.Switch, onValueChange = onBacklight)
            .testTag("lcd")
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Switch
                toggleableState = ToggleableState(backlight)
            }
            .clipToBounds(),
    ) {
        val main: @Composable RowScope.() -> Unit = {
            // An ambiguous reading (8000|6400) shows each speed for half a second in turn.
            val speeds = readout.shutter.split('|')
            val shown = if (speeds.size > 1) speeds[if (blinkAlpha(true) > 0.5f) 0 else 1] else speeds[0]
            Seg(shown, "~~~~", big, ink, ghost, blink = Kind.SHUTTER in readout.writing || readout.exposing, tag = "lcd-shutter")
            LcdUnit("F", ink, Modifier.padding(start = 8.dp))
            Seg(readout.aperture, "~.~", big, ink, ghost, blink = Kind.APERTURE in readout.writing, tag = "lcd-aperture")
        }
        val iso: @Composable RowScope.() -> Unit = {
            LcdUnit("ISO", ink)
            Seg(readout.iso, "~~~~", small, ink, ghost, blink = Kind.ISO in readout.writing, tag = "lcd-iso")
        }
        val flags: @Composable RowScope.() -> Unit = {
            val iv = readout.interval
            Flag(readout.mode ?: "M", on = readout.mode != null, ink, ghost)
            Flag("PTP", on = true, ink, ghost)
            Flag("WR", on = readout.writing.isNotEmpty(), ink, ghost, blink = true)
            Flag(if (iv != null) "INT %03d/%03d".format(iv.first, iv.second) else "INT", on = iv != null, ink, ghost, tag = "lcd-int")
        }
        val tail: @Composable RowScope.() -> Unit = {
            Battery(readout.battery, ink, ghost)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Seg(readout.frames, "~~~~", framesSize, ink, ghost, blink = false, tag = "lcd-frames")
                LcdUnit(stringResource(R.string.lcd_left), ink)
            }
        }
        if (compact) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) { main(); Spacer(Modifier.width(8.dp)); iso() }
                // The flags give way first when the header is narrow.
                Row(Modifier.weight(1f).clipToBounds(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { flags() }
                tail()
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    main()
                    Spacer(Modifier.weight(1f))
                    iso()
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).clipToBounds(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { flags() }
                    tail()
                }
            }
        }
    }
}

/**
 * Digits over unlit segments, right-aligned as on the camera. In DSEG14 `~` lights all 14 segments
 * and `.` takes no width, so `~~~~` and `~.~` sit exactly behind the digits.
 */
@Composable
private fun Seg(value: String, ghostText: String, size: TextUnit, ink: Color, ghost: Color, blink: Boolean, tag: String) {
    val style = TextStyle(fontFamily = Dseg14, fontSize = size, lineHeight = size * 1.15f, textAlign = TextAlign.End)
    Box(Modifier.testTag(tag), contentAlignment = Alignment.BottomEnd) {
        Text(ghostText, style = style, color = ghost, maxLines = 1, softWrap = false)
        Text(value, style = style, color = ink, maxLines = 1, softWrap = false, modifier = Modifier.alpha(blinkAlpha(blink)))
    }
}

@Composable
private fun LcdUnit(text: String, ink: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        style = Shashinki.type.xs.copy(lineHeight = 13.sp, letterSpacing = 0.04.em),
        color = ink,
        maxLines = 1,
        modifier = modifier.padding(bottom = 3.dp),
    )
}

@Composable
private fun Flag(text: String, on: Boolean, ink: Color, ghost: Color, blink: Boolean = false, tag: String? = null) {
    Text(
        text,
        style = Shashinki.type.xs.copy(lineHeight = 13.sp, letterSpacing = 0.04.em),
        color = if (on) ink else ghost,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.alpha(blinkAlpha(on && blink)).then(if (tag != null) Modifier.testTag(tag) else Modifier),
    )
}

/** Four bars, as on the camera; unlit bars stay as ghost segments. */
@Composable
private fun Battery(pct: Int?, ink: Color, ghost: Color) {
    val bars = if (pct == null) 0 else ceil(pct / 25.0).toInt().coerceIn(0, 4)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // A low battery blinks, as on the camera's own display.
        Row(Modifier.alpha(blinkAlpha(pct != null && pct < LOW_BATTERY)), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.border(2.dp, ink).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                repeat(4) { i -> Box(Modifier.size(4.dp, 8.dp).background(if (i < bars) ink else ghost)) }
            }
            Box(Modifier.size(3.dp, 6.dp).background(ink))
        }
        Text(
            pct?.let { "$it%" } ?: NONE,
            style = Shashinki.type.xs.copy(lineHeight = 13.sp, letterSpacing = 0.04.em),
            color = ink,
            maxLines = 1,
        )
    }
}

/** A hard on/off blink every half second (no fade), like LCD segments. */
@Composable
private fun blinkAlpha(blink: Boolean): Float {
    if (!blink) return 1f
    val a by rememberInfiniteTransition(label = "lcd").animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = 1000
                1f at 0
                1f at 499
                0f at 500
                0f at 999
            },
            RepeatMode.Restart,
        ),
        label = "blink",
    )
    return a
}

@Composable
private fun lcdDescription(r: LcdReadout, backlight: Boolean): String {
    val parts = buildList {
        add(stringResource(R.string.lcd_desc_exposure, r.shutterSpoken, r.aperture, r.iso))
        r.mode?.let { add(stringResource(R.string.lcd_desc_mode, it)) }
        r.battery?.let { add(stringResource(R.string.lcd_desc_battery, it)) }
        r.framesLeft?.let { add(pluralStringResource(R.plurals.lcd_desc_frames, it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it)) }
        r.interval?.let { add(stringResource(R.string.lcd_desc_interval, it.first, it.second)) }
    }
    val light = stringResource(if (backlight) R.string.lcd_backlight_on else R.string.lcd_backlight_off)
    return stringResource(R.string.lcd_description, parts.joinToString(", "), light)
}
