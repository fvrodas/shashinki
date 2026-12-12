package dev.shashinki.develop

import kotlin.math.exp
import kotlin.math.max

/**
 * Built-in film-era looks, generated in code (no third-party LUT files; AGENTS rule 8).
 *
 * Each look is a small parametric transform: an S-curve, a black/white point, saturation,
 * split toning and, for some, hue-selective tweaks. It is baked into a 33³ table on first use.
 * The looks are tuned by eye against a colour chart and skin tones, **not** measured from real
 * film, so they carry generic names (D46).
 */
public enum class FilmLook(
    /** Shown in the picker. */
    public val title: String,
    private val transform: (Float, Float, Float, FloatArray) -> Unit,
) {
    /** Warm colour-negative portrait film: soft contrast, lifted shadows, warm skin, muted greens. */
    PORTRAIT_400("Portrait 400", { r, g, b, out ->
        val y = luma(r, g, b)
        // Muted greens: less saturation where green dominates.
        val greenness = (g - max(r, b)).coerceIn(0f, 0.25f) * 4f
        val sat = 0.88f * (1f - 0.3f * greenness)
        var nr = y + (r - y) * sat
        var ng = y + (g - y) * sat
        var nb = y + (b - y) * sat
        // Warm midtones and highlights.
        val warm = y * (1.4f - y)
        nr += 0.045f * warm
        ng += 0.012f * warm
        nb -= 0.035f * warm
        out[0] = tone(nr, 3.2f, 0.045f, 0.975f)
        out[1] = tone(ng, 3.2f, 0.040f, 0.970f)
        out[2] = tone(nb, 3.2f, 0.045f, 0.955f)
    }),

    /** Saturated daylight slide film: deep contrast, dense blacks, strong blues and greens, cool shadows. */
    SLIDE_50("Slide 50", { r, g, b, out ->
        val y = luma(r, g, b)
        // Blues and greens get extra saturation.
        val coolness = (max(g, b) - r).coerceIn(0f, 0.3f) / 0.3f
        val sat = 1.3f + 0.15f * coolness
        var nr = y + (r - y) * sat
        var ng = y + (g - y) * sat
        var nb = y + (b - y) * sat
        val shadow = (1f - y) * (1f - y)
        nr -= 0.020f * shadow
        nb += 0.025f * shadow
        out[0] = tone(nr, 7f, 0f, 1f)
        out[1] = tone(ng, 7f, 0f, 1f)
        out[2] = tone(nb, 7f, 0f, 1f)
    }),

    /** Tungsten motion-picture negative: teal shadows, warm highlights, quieter midtones, a slight fade. */
    CINE_500T("Cine 500T", { r, g, b, out ->
        val y = luma(r, g, b)
        val mid = 1f - 4f * (y - 0.5f) * (y - 0.5f) // 1 at mid-grey, 0 at the ends
        val sat = 0.95f - 0.2f * mid
        var nr = y + (r - y) * sat
        var ng = y + (g - y) * sat
        var nb = y + (b - y) * sat
        val shadow = (1f - y) * (1f - y)
        val highlight = y * y
        nr += -0.06f * shadow + 0.07f * highlight
        ng += 0.02f * shadow + 0.015f * highlight
        nb += 0.07f * shadow - 0.06f * highlight
        out[0] = tone(nr, 4.5f, 0.05f, 0.96f)
        out[1] = tone(ng, 4.5f, 0.05f, 0.96f)
        out[2] = tone(nb, 4.5f, 0.05f, 0.96f)
    }),

    /** Classic high-speed black-and-white negative: panchromatic mix with a slight red bias, punchy S-curve. */
    MONO_400("Mono 400", { r, g, b, out ->
        val y = 0.33f * r + 0.56f * g + 0.11f * b
        val v = tone(y, 6f, 0.03f, 1f)
        out[0] = v
        out[1] = v
        out[2] = v
    });

    /** The generated table (33³), built on first use and kept for the process. */
    public val lut: Lut.Lut3D by lazy { Lut.Lut3D.generate(SIZE, title, transform) }

    /** A stable ID for storing a selection. */
    public val id: String get() = "film:" + name.lowercase()

    public companion object {
        /** Grid points per axis. */
        public const val SIZE: Int = 33

        /** Finds a look by [id], or `null`. */
        public fun byId(id: String): FilmLook? = entries.firstOrNull { it.id == id }
    }
}

/** Rec. 709 luma of gamma-encoded values; good enough to steer a look. */
private fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

/**
 * A normalized logistic S-curve with contrast [k] (k → 0 is linear), then mapped onto
 * [black]..[white]. Clamped to 0..1.
 */
private fun tone(x: Float, k: Float, black: Float, white: Float): Float {
    val v = x.coerceIn(0f, 1f)
    val lo = sigmoid(0f, k)
    val hi = sigmoid(1f, k)
    val s = (sigmoid(v, k) - lo) / (hi - lo)
    return (black + s * (white - black)).coerceIn(0f, 1f)
}

private fun sigmoid(x: Float, k: Float) = 1f / (1f + exp(-k * (x - 0.5f)))
