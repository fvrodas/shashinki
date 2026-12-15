package dev.shashinki.app.data.develop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import dev.shashinki.app.data.DemoCamera
import dev.shashinki.develop.ExifData
import dev.shashinki.develop.JpegMetadata
import dev.shashinki.develop.CameraColour
import dev.shashinki.develop.NikonEncoder
import dev.shashinki.develop.Rational
import dev.shashinki.develop.RawDeveloper
import dev.shashinki.develop.RawMeta
import dev.shashinki.develop.RawSynth
import dev.shashinki.develop.TiffWriter
import dev.shashinki.ptp.nikon.fake.FakeCamera
import dev.shashinki.ptp.nikon.fake.FakeCard
import dev.shashinki.ptp.nikon.fake.FakeObject
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.random.Random

/**
 * The demo camera, with a card of rendered photos so the Develop tab has something to show:
 * gradients, a colour chart and skin tones, so LUT differences are visible. Each JPEG carries a
 * D70-like EXIF segment (with the exposure at the time of the shot) and a 160×120 thumbnail.
 * Everything is made in memory (D44). The card also holds a NEF on its own and a NEF+JPEG pair.
 */
class RenderedDemoCamera @Inject constructor() : DemoCamera {
    override fun create(): FakeCamera {
        val start = LocalDateTime.now().minusHours(2)
        val scenes = Scene.entries
        val card = FakeCard()
        // A little of a real body's per-file cost (the D70 takes ~260 ms), so progressive listing shows.
        val camera = FakeCamera(card).apply { objectInfoDelayMs = DEMO_INFO_DELAY_MS }
        scenes.forEachIndexed { i, scene ->
            val shotTime = start.plusMinutes(i * 7L)
            val name = "DSC_%04d".format(i + 1)
            if (i == scenes.lastIndex) {
                // A NEF+JPEG pair.
                card.add(nef("$name.NEF", scene, shotTime, camera))
            }
            card.add(photo("$name.JPG", scene, shotTime, camera))
        }
        // A NEF on its own: listed but not developable.
        val rawOnly = start.plusMinutes(scenes.size * 7L)
        card.add(nef("DSC_%04d.NEF".format(scenes.size + 1), Scene.DUSK, rawOnly, camera))
        card.shotFactory = { n -> photo("DSC_%04d.JPG".format(n), scenes[n % scenes.size], LocalDateTime.now(), camera) }
        return camera
    }

    private fun photo(name: String, scene: Scene, time: LocalDateTime, camera: FakeCamera): FakeObject {
        val bitmap = if (scene.tall) {
            // Shot with the camera turned: stored sideways with Orientation 6, as the D70 does.
            val upright = createBitmap(HEIGHT, WIDTH)
            scene.draw(Canvas(upright), HEIGHT.toFloat(), WIDTH.toFloat())
            Bitmap.createBitmap(upright, 0, 0, HEIGHT, WIDTH, Matrix().apply { setRotate(-90f) }, false).also { upright.recycle() }
        } else {
            createBitmap(WIDTH, HEIGHT).also { scene.draw(Canvas(it), WIDTH.toFloat(), HEIGHT.toFloat()) }
        }
        val thumb = thumbnail(bitmap)
        val jpeg = jpeg(bitmap, 90)
        bitmap.recycle()
        val exif = ExifData(
            make = "NIKON CORPORATION",
            model = "NIKON D70",
            software = "Shashinki demo",
            dateTime = exifDate(time),
            dateTimeOriginal = exifDate(time),
            // 0x500D counts in 1/10000 s; f-number × 100.
            exposureTime = Rational(camera.shutter, 10_000),
            fNumber = Rational(camera.fNumber, 100),
            iso = camera.iso.toInt(),
            orientation = if (scene.tall) 6 else 1,
        )
        val withExif = JpegMetadata.splice(jpeg, JpegMetadata.exifSegment(exif, thumbnail = thumb))
        return FakeObject(
            filename = name,
            format = dev.shashinki.ptp.Ptp.OFC_EXIF_JPEG,
            data = withExif,
            thumb = thumb,
            captureDate = ptpDate(time),
            width = WIDTH.toLong(),
            height = HEIGHT.toLong(),
        )
    }

    /**
     * A NEF shaped like a D70's (✅ layout from the probe): big-endian TIFF, IFD0 with a 160×120 RGB
     * thumbnail, a SubIFD with the full-size JPEG preview and one with a (filler) raw strip, and an
     * EXIF IFD with a Nikon type-3 MakerNote. Lets the demo develop a lone NEF from its preview.
     */
    private fun nef(name: String, scene: Scene, time: LocalDateTime, camera: FakeCamera): FakeObject {
        val bitmap = createBitmap(WIDTH, HEIGHT)
        scene.draw(Canvas(bitmap), WIDTH.toFloat(), HEIGHT.toFloat())
        val preview = jpeg(bitmap, 75)
        val thumbJpeg = thumbnail(bitmap)
        val scenePixels = IntArray(WIDTH * HEIGHT).also { bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
        val small = createBitmap(160, 120).also { Canvas(it).drawBitmap(bitmap.scale(160, 120), 0f, 0f, null) }
        val px = IntArray(160 * 120).also { small.getPixels(it, 0, 160, 0, 0, 160, 120) }
        val rgb = ByteArray(px.size * 3).also { b ->
            px.forEachIndexed { i, p ->
                b[i * 3] = (p shr 16).toByte()
                b[i * 3 + 1] = (p shr 8).toByte()
                b[i * 3 + 2] = p.toByte()
            }
        }
        small.recycle()
        bitmap.recycle()
        // Real raw data: the scene as a D70-like BGGR mosaic, so the raw method (stage B) works in the demo.
        val (matrix, _) = CameraColour.forModel("NIKON D70")
        val crop = RawDeveloper.centredCrop(SENSOR_W, SENSOR_H, WIDTH, HEIGHT)
        val meta = RawMeta("NIKON D70", intArrayOf(2, 1, 1, 0), 0, 4095, DEMO_WB, true, matrix, crop)
        val raw = NikonEncoder.encode(RawSynth.mosaic(scenePixels, WIDTH, HEIGHT, meta, SENSOR_W, SENSOR_H), SENSOR_W, SENSOR_H)
        val levels = IntArray(3) { (DEMO_WB[it] * 256).toInt() }
        val colorBalance = "0103".encodeToByteArray() + ByteArray(16) + levels.let { (r, g, b) ->
            byteArrayOf((r shr 8).toByte(), r.toByte(), (g shr 8).toByte(), g.toByte(), (b shr 8).toByte(), b.toByte(), (g shr 8).toByte(), g.toByte())
        }
        // Two passes: the IFDs come first in the file but point at data written after them.
        var at = mapOf("thumb" to 0L, "preview" to 0L, "raw" to 0L)
        var bytes = ByteArray(0)
        repeat(2) {
            val w = TiffWriter(big = true)
            val makerNote = TiffWriter(big = true).run {
                val ifd = ifd(listOf(short(0x0093, 1), undefined(0x0096, NikonEncoder.identityTable()), undefined(0x0097, colorBalance)))
                byteArrayOf('N'.code.toByte(), 'i'.code.toByte(), 'k'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 0, 2, 0x10, 0, 0) + finish(ifd)
            }
            val exif = w.ifd(
                listOf(
                    w.undefined(0x927C, makerNote), w.short(0x8827, camera.iso.toInt()),
                    w.rational(0x829A, Rational(camera.shutter, 10_000)), w.rational(0x829D, Rational(camera.fNumber, 100)),
                    w.ascii(0x9003, exifDate(time)),
                ),
            )
            val sub1 = w.ifd(listOf(w.long(0x00FE, 1), w.short(0x0103, 6), w.long(0x0201, at.getValue("preview")), w.long(0x0202, preview.size.toLong())))
            val sub2 = w.ifd(
                listOf(
                    w.long(0x00FE, 0), w.long(0x0100, SENSOR_W.toLong()), w.long(0x0101, SENSOR_H.toLong()), w.short(0x0102, 12), w.short(0x0103, 34_713),
                    w.long(0x0111, at.getValue("raw")), w.long(0x0117, raw.size.toLong()), w.short(0x828D, 2, 2), w.byte(0x828E, 2, 1, 1, 0),
                ),
            )
            val ifd0 = w.ifd(
                listOf(
                    w.long(0x00FE, 1), w.short(0x0100, 160), w.short(0x0101, 120), w.short(0x0102, 8, 8, 8), w.short(0x0103, 1),
                    w.ascii(0x010F, "NIKON CORPORATION"), w.ascii(0x0110, "NIKON D70"), w.short(0x0112, 1),
                    w.ascii(0x0132, exifDate(time)), w.ascii(0x0131, "Shashinki demo"),
                    w.long(0x0111, at.getValue("thumb")), w.long(0x0117, rgb.size.toLong()),
                    w.long(0x014A, sub1, sub2), w.long(0x8769, exif),
                ),
            )
            at = mapOf("thumb" to w.blob(rgb), "preview" to w.blob(preview), "raw" to w.blob(raw))
            bytes = w.finish(ifd0)
        }
        return FakeObject(
            filename = name,
            format = dev.shashinki.ptp.Ptp.OFC_UNDEFINED, // as the D70 reports NEF ✅
            data = bytes,
            thumb = thumbJpeg,
            captureDate = ptpDate(time),
            width = SENSOR_W.toLong(),
            height = SENSOR_H.toLong(),
        )
    }

    /** 160×120 like a D70 thumbnail: the 3:2 frame letterboxed on black. */
    private fun thumbnail(src: Bitmap): ByteArray {
        val out = createBitmap(160, 120)
        val c = Canvas(out)
        c.drawColor(Color.BLACK)
        val h = 160 * src.height / src.width
        val scaled = src.scale(160, h)
        c.drawBitmap(scaled, 0f, (120 - h) / 2f, null)
        scaled.recycle()
        return jpeg(out, 80).also { out.recycle() }
    }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    private fun ptpDate(t: LocalDateTime) = t.format(PTP_DATE)

    private fun exifDate(t: LocalDateTime) = t.format(EXIF_DATE)

    /** Simple procedural scenes with skies, skin tones, foliage and neutrals. */
    private enum class Scene {
        LANDSCAPE {
            override fun draw(c: Canvas, w: Float, h: Float) {
                sky(c, w, h * 0.6f, Color.rgb(70, 130, 210), Color.rgb(200, 225, 245))
                sun(c, w * 0.75f, h * 0.22f, h * 0.08f, Color.rgb(255, 245, 210))
                hills(c, w, h, h * 0.55f, Color.rgb(90, 140, 70), 1)
                hills(c, w, h, h * 0.68f, Color.rgb(50, 100, 45), 2)
            }
        },
        PORTRAIT {
            override val tall = true

            override fun draw(c: Canvas, w: Float, h: Float) {
                vertical(c, w, h, Color.rgb(120, 110, 100), Color.rgb(40, 38, 36))
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                val m = minOf(w, h)
                p.shader = RadialGradient(w * 0.5f, h * 0.42f, m * 0.3f, Color.rgb(236, 190, 160), Color.rgb(176, 120, 92), Shader.TileMode.CLAMP)
                c.drawOval(w * 0.5f - m * 0.18f, h * 0.42f - m * 0.28f, w * 0.5f + m * 0.18f, h * 0.42f + m * 0.28f, p)
                p.shader = null
                p.color = Color.rgb(60, 70, 110)
                c.drawRect(w * 0.25f, h * 0.72f, w * 0.75f, h, p)
            }
        },
        CHART {
            override fun draw(c: Canvas, w: Float, h: Float) {
                c.drawColor(Color.rgb(30, 30, 30))
                val p = Paint()
                val cols = 6
                val rows = 4
                val cw = w / (cols + 1)
                val ch = h / (rows + 1)
                PATCHES.forEachIndexed { i, color ->
                    p.color = color
                    val x = cw / 2 + (i % cols) * cw
                    val y = ch / 2 + (i / cols) * ch
                    c.drawRect(x + 4, y + 4, x + cw - 4, y + ch - 4, p)
                }
            }
        },
        SUNSET {
            override fun draw(c: Canvas, w: Float, h: Float) {
                sky(c, w, h * 0.7f, Color.rgb(60, 40, 110), Color.rgb(250, 150, 70))
                sun(c, w * 0.4f, h * 0.62f, h * 0.1f, Color.rgb(255, 210, 120))
                val p = Paint()
                p.shader = LinearGradient(0f, h * 0.7f, 0f, h, Color.rgb(200, 110, 60), Color.rgb(30, 25, 50), Shader.TileMode.CLAMP)
                c.drawRect(0f, h * 0.7f, w, h, p)
            }
        },
        FOREST {
            override fun draw(c: Canvas, w: Float, h: Float) {
                vertical(c, w, h, Color.rgb(170, 200, 160), Color.rgb(30, 60, 30))
                val rnd = Random(7)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                repeat(40) {
                    val x = rnd.nextFloat() * w
                    val top = h * (0.2f + rnd.nextFloat() * 0.4f)
                    p.color = Color.rgb(20 + rnd.nextInt(40), 70 + rnd.nextInt(80), 20 + rnd.nextInt(30))
                    val tree = Path().apply {
                        moveTo(x, top)
                        lineTo(x - w * 0.04f, h)
                        lineTo(x + w * 0.04f, h)
                        close()
                    }
                    c.drawPath(tree, p)
                }
            }
        },
        DUSK {
            override fun draw(c: Canvas, w: Float, h: Float) {
                sky(c, w, h, Color.rgb(10, 20, 50), Color.rgb(90, 80, 120))
                val rnd = Random(3)
                val p = Paint()
                repeat(30) {
                    val bw = w * (0.04f + rnd.nextFloat() * 0.06f)
                    val x = rnd.nextFloat() * w
                    val top = h * (0.4f + rnd.nextFloat() * 0.35f)
                    p.color = Color.rgb(15, 15, 25)
                    c.drawRect(x, top, x + bw, h, p)
                    p.color = Color.rgb(255, 200, 110)
                    repeat(4) { c.drawRect(x + bw * 0.3f, top + h * 0.05f * (it + 1), x + bw * 0.5f, top + h * 0.05f * (it + 1) + h * 0.015f, p) }
                }
            }
        };

        /** Drawn upright in a tall frame and stored turned, with EXIF Orientation 6. */
        open val tall: Boolean = false

        abstract fun draw(c: Canvas, w: Float, h: Float)
    }

    private companion object {
        const val WIDTH = 1200
        const val DEMO_INFO_DELAY_MS = 80L

        /** The demo NEFs' sensor: the rendered frame plus a border, like the D70's 3040×2014 around 3008×2000. */
        const val SENSOR_W = 1_216 // WIDTH + 16
        const val SENSOR_H = 806 // HEIGHT + 6

        /** As-shot white balance written into the demo NEFs' ColorBalance. */
        val DEMO_WB = floatArrayOf(1.9f, 1f, 1.45f)
        const val HEIGHT = 800
        val PTP_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
        val EXIF_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

        /** A colour chart's worth of patches: browns, skin, sky, foliage, primaries and a grey ramp. */
        val PATCHES = listOf(
            Color.rgb(115, 82, 68), Color.rgb(194, 150, 130), Color.rgb(98, 122, 157), Color.rgb(87, 108, 67),
            Color.rgb(133, 128, 177), Color.rgb(103, 189, 170), Color.rgb(214, 126, 44), Color.rgb(80, 91, 166),
            Color.rgb(193, 90, 99), Color.rgb(94, 60, 108), Color.rgb(157, 188, 64), Color.rgb(224, 163, 46),
            Color.rgb(56, 61, 150), Color.rgb(70, 148, 73), Color.rgb(175, 54, 60), Color.rgb(231, 199, 31),
            Color.rgb(187, 86, 149), Color.rgb(8, 133, 161), Color.rgb(243, 243, 242), Color.rgb(200, 200, 200),
            Color.rgb(160, 160, 160), Color.rgb(122, 122, 121), Color.rgb(85, 85, 85), Color.rgb(52, 52, 52),
        )

        fun sky(c: Canvas, w: Float, h: Float, top: Int, bottom: Int) {
            val p = Paint()
            p.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
        }

        fun vertical(c: Canvas, w: Float, h: Float, top: Int, bottom: Int) = sky(c, w, h, top, bottom)

        fun sun(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(x, y, r * 2.5f, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r * 2.5f, p)
            p.shader = null
            p.color = color
            c.drawCircle(x, y, r, p)
        }

        fun hills(c: Canvas, w: Float, h: Float, base: Float, color: Int, seed: Int) {
            val rnd = Random(seed)
            val path = Path().apply {
                moveTo(0f, h)
                lineTo(0f, base)
                var x = 0f
                while (x < w) {
                    val nx = x + w * (0.15f + rnd.nextFloat() * 0.2f)
                    quadTo((x + nx) / 2, base - h * (0.05f + rnd.nextFloat() * 0.12f), nx, base + h * (rnd.nextFloat() - 0.5f) * 0.05f)
                    x = nx
                }
                lineTo(w, h)
                close()
            }
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        }
    }
}
