package dev.shashinki.app.data.develop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.withMatrix
import dev.shashinki.app.R
import java.time.LocalDateTime
import java.util.Locale
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** The corner the date stamp is printed in, as the photo is seen (upright). */
enum class StampPosition { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/**
 * How the date stamp reads, in the style of a film camera's date back: the date, with the month's
 * short name in the phone's language (upper case, no trailing period), and the time.
 */
enum class StampFormat(private val pattern: String) {
    /** `15 DEC 2026 14:30` */
    DMY_TIME("dd MMM yyyy HH:mm"),

    /** `DEC 15 2026 14:30` */
    MDY_TIME("MMM dd yyyy HH:mm"),

    /** `2026 DEC 15 14:30` */
    YMD_TIME("yyyy MMM dd HH:mm"),
    ;

    /** [time] in this format, the month named in [locale]. */
    fun format(time: LocalDateTime, locale: Locale = Locale.getDefault()): String {
        val month = DateTimeFormatter.ofPattern("MMM", locale).format(time).replace(".", "").trim().uppercase(locale)
        // ROOT for the rest: ASCII digits whatever the phone's language, so the segment face draws them.
        return DateTimeFormatter.ofPattern(pattern.replace("MMM", "'$MONTH'"), Locale.ROOT).format(time).replace(MONTH, month)
    }

    companion object {
        /** A saved format by name; formats from earlier versions map to the one with the same order. */
        fun named(name: String): StampFormat? = entries.firstOrNull { it.name == name } ?: when (name) {
            "DMY", "D_MON_Y" -> DMY_TIME
            "MDY", "MON_D_Y" -> MDY_TIME
            "YMD", "Y_MON_D" -> YMD_TIME
            else -> null
        }

        /** Stands in for the month name while the rest is formatted. */
        private const val MONTH = "\u0001"
    }
}

/** The date stamp setting: whether exports (and the editor's preview) carry the capture date, where and how. */
data class DateStamp(
    val enabled: Boolean = false,
    val position: StampPosition = StampPosition.BOTTOM_RIGHT,
    val format: StampFormat = StampFormat.YMD_TIME,
)

/**
 * A stamp to print on one photo: its text and corner, and the photo's EXIF [orientation] (1..8).
 * On a portrait photo (5..8) the corner is one of the camera's landscape frame, as with a film date back.
 */
data class Stamp(val text: String, val position: StampPosition, val orientation: Int = 1)

/**
 * Draws a [Stamp] in DSEG14 with a soft glow, like the LEDs of a film camera's date back. Sizes
 * are fractions of the image's short edge, so the editor's preview and the full-size export match.
 */
object StampPainter {
    /** Text size, as a fraction of the short edge. */
    const val TEXT_SIZE = 0.042f

    /** Distance from the edges, as a fraction of the short edge. */
    const val MARGIN = 0.045f

    /** Warm orange of a date back's LEDs. */
    const val COLOR = 0xFFFF9A3C.toInt()

    /** The DSEG14 face, or monospace if it can't be loaded. */
    fun typeface(context: Context): Typeface =
        runCatching { ResourcesCompat.getFont(context, R.font.dseg14_classic_regular) }.getOrNull() ?: Typeface.MONOSPACE

    /**
     * Draws [stamp] on [canvas], whose upright drawing area is [width] × [height]. On a portrait photo
     * (EXIF [orientation] 5..8) the stamp's corner is one of the camera's landscape frame and the text
     * turns 90° with the photo, the way a film camera's date back prints it.
     */
    fun draw(canvas: Canvas, width: Float, height: Float, stamp: Stamp, typeface: Typeface, orientation: Int = stamp.orientation) {
        if (orientation !in 5..8) return drawLevel(canvas, width, height, stamp, typeface)
        // Landscape frame → upright: a pure rotation (the mirrored 5 and 7 turn like 8 and 6), so the text isn't mirrored.
        val turn = if (orientation == 6 || orientation == 7) 6 else 8
        val toUpright = Matrix().apply { setValues(storedToUpright(turn, height, width)) }
        // The corner is one of the landscape frame: the stamp sits where it would on a landscape shot and turns with the photo.
        canvas.withMatrix(toUpright) { drawLevel(this, height, width, stamp, typeface) }
    }

    /** Draws [stamp] level in a [width] × [height] area. */
    private fun drawLevel(canvas: Canvas, width: Float, height: Float, stamp: Stamp, typeface: Typeface) {
        val short = minOf(width, height)
        val margin = short * MARGIN
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = short * TEXT_SIZE
            color = COLOR
            setShadowLayer(textSize * 0.25f, 0f, 0f, COLOR)
        }
        val right = stamp.position == StampPosition.TOP_RIGHT || stamp.position == StampPosition.BOTTOM_RIGHT
        val top = stamp.position == StampPosition.TOP_LEFT || stamp.position == StampPosition.TOP_RIGHT
        paint.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        // Segment digits sit on the baseline: their height is the space they take above it.
        val bounds = Rect().also { paint.getTextBounds("8", 0, 1, it) }
        val x = if (right) width - margin else margin
        val baseline = if (top) margin - bounds.top else height - margin - bounds.bottom
        canvas.drawText(stamp.text, x, baseline, paint)
    }

    /**
     * Draws [stamp] on a stored (unrotated) image of [width] × [height] whose EXIF [orientation]
     * turns it upright, so the stamp shows as [draw] places it once the gallery applies the Orientation tag.
     */
    fun drawStored(canvas: Canvas, width: Int, height: Int, orientation: Int, stamp: Stamp, typeface: Typeface) {
        val swapped = orientation in 5..8
        val uprightW = if (swapped) height else width
        val uprightH = if (swapped) width else height
        val toDisplay = Matrix().apply { setValues(storedToUpright(orientation, width.toFloat(), height.toFloat())) }
        val toStored = Matrix().also { toDisplay.invert(it) }
        canvas.withMatrix(toStored) { draw(this, uprightW.toFloat(), uprightH.toFloat(), stamp, typeface, orientation) }
    }

    /**
     * The 3×3 matrix (row-major) taking a stored pixel of a [w] × [h] image to where it shows once
     * EXIF [orientation] (1..8) is applied. Unknown values are treated as 1.
     */
    fun storedToUpright(orientation: Int, w: Float, h: Float): FloatArray = when (orientation) {
        2 -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f, 0f, 0f, 1f)
        3 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h, 0f, 0f, 1f)
        4 -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h, 0f, 0f, 1f)
        5 -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        6 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f, 0f, 0f, 1f)
        7 -> floatArrayOf(0f, -1f, h, -1f, 0f, w, 0f, 0f, 1f)
        8 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w, 0f, 0f, 1f)
        else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }
}

/** EXIF `yyyy:MM:dd HH:mm:ss` → time, or `null`. */
fun exifDateTime(text: String): LocalDateTime? = try {
    LocalDateTime.parse(text.trim(), EXIF_DATE)
} catch (_: DateTimeParseException) {
    null
}

private val EXIF_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
