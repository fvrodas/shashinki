package dev.shashinki.app.data.develop

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.shashinki.develop.ExifData
import dev.shashinki.develop.FilmLook
import dev.shashinki.develop.JpegMetadata
import dev.shashinki.develop.LutApplier
import dev.shashinki.develop.Rational
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryExporterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val makerNote = ByteArray(400) { (it * 7).toByte() }

    /** A 600×400 camera-like JPEG: gradients, with D70 EXIF, a MakerNote blob and an embedded thumbnail. */
    private fun fixture(): ByteArray {
        val bitmap = createBitmap(600, 400)
        val px = IntArray(600 * 400) { i ->
            val x = i % 600
            val y = i / 600
            (0xFF shl 24) or ((x * 255 / 599) shl 16) or ((y * 255 / 399) shl 8) or (((x + y) * 255 / 998))
        }
        bitmap.setPixels(px, 0, 600, 0, 0, 600, 400)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray()
        val exif = ExifData(
            make = "NIKON CORPORATION", model = "NIKON D70", orientation = 6,
            dateTime = "2026:12:12 18:30:05", dateTimeOriginal = "2026:12:12 18:30:05",
            exposureTime = Rational(1, 250), fNumber = Rational(56, 10), iso = 400,
        )
        return JpegMetadata.splice(jpeg, JpegMetadata.exifSegment(exif, makerNote = makerNote, thumbnail = ByteArray(300) { 1 }))
    }

    @Test
    fun `develop keeps the camera EXIF byte for byte, unlinks the thumbnail and notes the look`() = runBlocking<Unit> {
        val original = fixture()
        val progress = mutableListOf<Float>()
        val out = GalleryExporter.develop(original, FilmLook.SILVER_400.lut, "Silver 400", 0.7f) { progress += it }

        val originalExif = assertNotNull(JpegMetadata.exifSegment(original))
        assertContentEquals(JpegMetadata.withoutThumbnail(originalExif), JpegMetadata.exifSegment(out))
        val exif = assertNotNull(JpegMetadata.readExif(out))
        assertEquals("NIKON D70", exif.model)
        assertEquals(6, exif.orientation) // pixels stay unrotated, so the tag is kept
        assertEquals(Rational(1, 250), exif.exposureTime)
        assertTrue(exif.hasMakerNote)
        assertFalse(exif.hasThumbnail)
        assertEquals("Silver 400 70%", JpegMetadata.readXmpDescription(out))
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a } && progress.last() >= 0.9f, "$progress")

        // Pixels match LutApplier on the decoded original, within JPEG tolerance.
        val src = BitmapFactory.decodeByteArray(original, 0, original.size)
        val dst = BitmapFactory.decodeByteArray(out, 0, out.size)
        assertEquals(600 to 400, dst.width to dst.height)
        val want = IntArray(600 * 400).also { src.getPixels(it, 0, 600, 0, 0, 600, 400) }
        LutApplier(FilmLook.SILVER_400.lut).apply(want, 0.7f)
        val got = IntArray(600 * 400).also { dst.getPixels(it, 0, 600, 0, 0, 600, 400) }
        var error = 0L
        for (i in want.indices) for (shift in intArrayOf(16, 8, 0)) error += abs(((want[i] shr shift) and 0xFF) - ((got[i] shr shift) and 0xFF))
        val mean = error.toDouble() / (want.size * 3)
        assertTrue(mean < 2.0, "mean error $mean")
    }

    @Test
    fun `export inserts a pending gallery entry, writes it and publishes it`() = runBlocking<Unit> {
        val resolver: ContentResolver = context.contentResolver
        val exported = GalleryExporter(context).export(fixture(), "DSC_0003.JPG", FilmLook.EMERALD_400.lut, "Emerald 400", 1f)
        assertEquals("DSC_0003_emerald-400.jpg", exported.displayName)

        val insert = shadowOf(resolver).insertStatements.single()
        val values = insert.contentValues
        assertEquals("DSC_0003_emerald-400.jpg", values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals("image/jpeg", values.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertEquals("Pictures/Shashinki", values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals(1, values.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertEquals("Emerald 400 100%", values.getAsString(MediaStore.Images.ImageColumns.DESCRIPTION))
        assertEquals(GalleryExporter.exifMillis("2026:12:12 18:30:05"), values.getAsLong(MediaStore.Images.ImageColumns.DATE_TAKEN))
        val update = shadowOf(resolver).updateStatements.single()
        assertEquals(exported.uri, update.uri.toString())
        assertEquals(0, update.contentValues.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        // Nothing went through the app's cache folder (D44).
        assertTrue(context.cacheDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `Original saves the camera's file untouched, named and described as Original`() = runBlocking<Unit> {
        val original = fixture()
        val resolver: ContentResolver = context.contentResolver
        val out = java.io.ByteArrayOutputStream()
        val exported = GalleryExporter(context).export(original, "DSC_0003.JPG", null, "Original", 1f)
        assertEquals("DSC_0003_original.jpg", exported.displayName)
        val values = shadowOf(resolver).insertStatements.single().contentValues
        assertEquals("Original", values.getAsString(MediaStore.Images.ImageColumns.DESCRIPTION))
        resolver.openInputStream(android.net.Uri.parse(exported.uri))?.use { it.copyTo(out) }
        // What reached the gallery is the original, byte for byte.
        assertContentEquals(original, out.toByteArray())
    }

    @Test
    fun `a portrait photo's stamp sits where it would on a landscape shot`() = runBlocking<Unit> {
        val original = fixture() // 600 × 400 stored, Orientation 6: upright it is 400 × 600
        val typeface = StampPainter.typeface(context)
        val plain = GalleryExporter.develop(original, null, "Original", 1f)
        val stamped = GalleryExporter.develop(original, null, "Original", 1f, Stamp("'26 12 12", StampPosition.BOTTOM_RIGHT), typeface)
        val a = BitmapFactory.decodeByteArray(plain, 0, plain.size)
        val b = BitmapFactory.decodeByteArray(stamped, 0, stamped.size)
        fun diff(x0: Int, y0: Int, x1: Int, y1: Int): Double {
            var sum = 0L
            for (y in y0 until y1) for (x in x0 until x1) {
                val p = a.getPixel(x, y)
                val q = b.getPixel(x, y)
                for (shift in intArrayOf(16, 8, 0)) sum += abs(((p shr shift) and 0xFF) - ((q shr shift) and 0xFF))
            }
            return sum.toDouble() / ((x1 - x0) * (y1 - y0) * 3)
        }
        // Bottom right of the stored (sensor) frame, level there, as on a landscape shot; it turns 90° with the photo upright.
        assertTrue(diff(440, 360, 580, 380) > 4.0, "stamp region ${diff(440, 360, 580, 380)}")
        assertTrue(diff(440, 18, 580, 36) < 1.0, "upright bottom right ${diff(440, 18, 580, 36)}")
        assertTrue(diff(10, 10, 160, 60) < 1.0, "far corner ${diff(10, 10, 160, 60)}")
        assertEquals(6, JpegMetadata.readExif(stamped)?.orientation)
    }

    @Test
    fun `Original with a stamp is re-encoded with the camera's EXIF`() = runBlocking<Unit> {
        val original = fixture()
        val resolver: ContentResolver = context.contentResolver
        val out = ByteArrayOutputStream()
        val exported = GalleryExporter(context).export(original, "DSC_0003.JPG", null, "Original", 1f, Stamp("'26 12 12", StampPosition.TOP_LEFT))
        resolver.openInputStream(android.net.Uri.parse(exported.uri))?.use { it.copyTo(out) }
        assertFalse(original.contentEquals(out.toByteArray()))
        assertEquals("NIKON D70", JpegMetadata.readExif(out.toByteArray())?.model)
    }

    @Test
    fun `storedToUpright maps the stored corners where each Orientation shows them`() {
        fun map(o: Int, x: Float, y: Float): Pair<Float, Float> {
            val m = StampPainter.storedToUpright(o, 600f, 400f)
            return (m[0] * x + m[1] * y + m[2]) to (m[3] * x + m[4] * y + m[5])
        }
        // The stored top-left pixel, as seen upright.
        assertEquals(0f to 0f, map(1, 0f, 0f))
        assertEquals(600f to 0f, map(2, 0f, 0f))
        assertEquals(600f to 400f, map(3, 0f, 0f))
        assertEquals(0f to 400f, map(4, 0f, 0f))
        assertEquals(0f to 0f, map(5, 0f, 0f))
        assertEquals(400f to 0f, map(6, 0f, 0f)) // turned clockwise: top left goes top right
        assertEquals(400f to 600f, map(7, 0f, 0f))
        assertEquals(0f to 600f, map(8, 0f, 0f))
        // Orientation 6: the stored top-right corner ends up bottom right.
        assertEquals(400f to 600f, map(6, 600f, 0f))
    }

    @Test
    fun `names and dates`() {
        assertEquals("DSC_0042_cine-800t.jpg", GalleryExporter.displayName("DSC_0042.JPG", "Cine 800T"))
        assertEquals("DSC_0042_teal-orange.jpg", GalleryExporter.displayName("DSC_0042.JPG", "Teal & Orange!"))
        assertEquals("IMG_lut.jpg", GalleryExporter.displayName("IMG.jpg", "★★"))
        assertEquals("Golden 200 35%", GalleryExporter.description("Golden 200", 0.349f))
        assertEquals(null, GalleryExporter.exifMillis("not a date"))
        assertTrue((GalleryExporter.exifMillis("2026:01:02 03:04:05") ?: 0) > 0)
    }

    @Test
    fun `raw data develops to a full-size JPEG with the NEF's EXIF and a raw note`() = runBlocking<Unit> {
        val pixels = IntArray(64 * 48) { i -> if ((i % 64) < 32) 0xFF4060A0.toInt() else 0xFFC08040.toInt() }
        val nef = dev.shashinki.develop.TestNef.withRaw(pixels, 64, 48)
        val decoded = dev.shashinki.develop.NefRaw.decode(nef)
        val exif = dev.shashinki.develop.NefExif.app1(dev.shashinki.develop.SparseBytes.of(nef))
        val raw = dev.shashinki.develop.RawSettings(exposure = 1f)
        val description = GalleryExporter.description("Silver 400", 0.5f) + GalleryExporter.rawNote(raw)
        val out = GalleryExporter.developRaw(decoded, raw, exif, FilmLook.SILVER_400.lut, description, 0.5f)
        val bitmap = assertNotNull(BitmapFactory.decodeByteArray(out, 0, out.size))
        assertEquals(64 to 48, bitmap.width to bitmap.height)
        assertEquals("NIKON D70", JpegMetadata.readExif(out)?.model)
        assertEquals("Silver 400 50% · raw +1.0 EV", JpegMetadata.readXmpDescription(out))
        assertEquals(" · raw", GalleryExporter.rawNote(dev.shashinki.develop.RawSettings()))
    }
}
