package dev.shashinki.develop

import kotlin.math.exp
import kotlin.math.max

/**
 * Built-in film looks, generated in code (no third-party LUT files; AGENTS rule 8).
 *
 * Each look is a small parametric transform: an S-curve, a black/white point, saturation and
 * split toning, baked into a 33³ table on first use. They are tuned by eye against a colour chart
 * and skin tones, **not** measured from real film, so they carry generic names that only allude to
 * the stock they evoke (D46). A LUT maps colour to colour, so film grain and halation (a glow
 * around highlights) can't be part of a look.
 */
public enum class FilmLook(
    /** Shown in the picker. */
    public val title: String,
    private val transform: (Float, Float, Float, FloatArray) -> Unit,
) {
    /**
     * In the spirit of a 1980s consumer colour negative (Kodak Gold 200): warm yellow-gold
     * highlights, medium contrast, a little extra colour. For bright sun and golden hour.
     */
    GOLDEN_200("Golden 200", { r, g, b, out ->
        val y = luma(r, g, b)
        val sat = 1.08f
        var nr = y + (r - y) * sat
        var ng = y + (g - y) * sat
        var nb = y + (b - y) * sat
        // Gold in the highlights (red and some green up, blue down), a touch of warmth in the mids.
        val highlight = y * y
        val mid = y * (1f - y)
        nr += 0.060f * highlight + 0.020f * mid
        ng += 0.035f * highlight + 0.008f * mid
        nb -= 0.070f * highlight + 0.015f * mid
        out[0] = tone(nr, 4.5f, 0.025f, 0.985f)
        out[1] = tone(ng, 4.5f, 0.022f, 0.980f)
        out[2] = tone(nb, 4.5f, 0.020f, 0.950f)
    }),

    /**
     * In the spirit of a 1990s consumer colour negative (Fujifilm Superia 400): cool emerald-green
     * shadows, punchy contrast. For overcast light, shade and flash.
     */
    EMERALD_400("Emerald 400", { r, g, b, out ->
        val y = luma(r, g, b)
        // Greens a little richer; other colours close to neutral.
        val greenness = (g - max(r, b)).coerceIn(0f, 0.25f) * 4f
        val sat = 1.06f + 0.10f * greenness
        var nr = y + (r - y) * sat
        var ng = y + (g - y) * sat
        var nb = y + (b - y) * sat
        // Emerald (green-cyan) shadows, slightly cool mids, neutral highlights.
        val shadow = (1f - y) * (1f - y)
        nr -= 0.050f * shadow
        ng += 0.035f * shadow
        nb += 0.015f * shadow
        out[0] = tone(nr, 6.5f, 0.015f, 0.990f)
        out[1] = tone(ng, 6.5f, 0.020f, 0.995f)
        out[2] = tone(nb, 6.5f, 0.020f, 0.990f)
    }),

    /**
     * In the spirit of a tungsten-balanced motion-picture negative (Kodak Vision3 500T / 800T):
     * cyan-blue shadows, warm highlights, deep blacks, and a red push in the brightest highlights
     * where the film would glow. For night and tungsten-lit interiors.
     */
    CINE_800T("Cine 800T", { r, g, b, out ->
        val y = luma(r, g, b)
        val mid = 1f - 4f * (y - 0.5f) * (y - 0.5f) // 1 at mid-grey, 0 at the ends
        val sat = 0.92f - 0.12f * mid
        var nr = y + (r - y) * sat
        var ng = y + (g - y) * sat
        var nb = y + (b - y) * sat
        val shadow = (1f - y) * (1f - y)
        val highlight = y * y
        // The brightest tones lean red, as halation would tint them.
        val glow = ((y - 0.8f) / 0.2f).coerceIn(0f, 1f)
        nr += -0.070f * shadow + 0.060f * highlight + 0.050f * glow
        ng += 0.010f * shadow + 0.020f * highlight - 0.010f * glow
        nb += 0.080f * shadow - 0.060f * highlight - 0.030f * glow
        out[0] = tone(nr, 5.5f, 0.0f, 0.980f)
        out[1] = tone(ng, 5.5f, 0.0f, 0.980f)
        out[2] = tone(nb, 5.5f, 0.0f, 0.980f)
    }),

    /**
     * In the spirit of a classic high-speed black-and-white negative (Ilford HP5 Plus 400):
     * neutral silver monochrome, a panchromatic mix, flexible mid contrast with a soft toe.
     */
    SILVER_400("Silver 400", { r, g, b, out ->
        val y = 0.30f * r + 0.59f * g + 0.11f * b
        val v = tone(y, 5f, 0.025f, 0.990f)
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
