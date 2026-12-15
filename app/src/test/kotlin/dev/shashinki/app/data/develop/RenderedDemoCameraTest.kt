package dev.shashinki.app.data.develop

import android.graphics.BitmapFactory
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.develop.JpegMetadata
import dev.shashinki.develop.Rational
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.ObjectKind
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderedDemoCameraTest {
    @Test
    fun `the demo card holds decodable JPEGs with D70 EXIF, a lone NEF and a pair`() = runBlocking<Unit> {
        val fake = RenderedDemoCamera().create()
        val cam = NikonCamera.open(fake, fake.pid, testCameraConfig)
        try {
            val objects = cam.listObjects()
            val photos = CardPhoto.from(objects)
            assertEquals(6, photos.count { it.kind == ObjectKind.JPEG })
            assertEquals(1, photos.count { it.kind == ObjectKind.RAW })
            assertEquals(1, photos.count { it.rawSibling })

            val jpeg = photos.first { it.kind == ObjectKind.JPEG }
            val bytes = cam.download(jpeg.handle, jpeg.size).toList().fold(ByteArray(0)) { acc, c -> acc + c.bytes }
            val bitmap = assertNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(1200 to 800, bitmap.width to bitmap.height)
            val exif = assertNotNull(JpegMetadata.readExif(bytes))
            assertEquals("NIKON D70", exif.model)
            assertEquals(Rational(fake.fNumber, 100), exif.fNumber)
            assertTrue(exif.hasThumbnail)

            // The portrait scene is a vertical shot: stored sideways, with Orientation 6.
            val tall = photos.first { it.filename == "DSC_0002.JPG" }
            val tallBytes = cam.download(tall.handle, tall.size).toList().fold(ByteArray(0)) { acc, c -> acc + c.bytes }
            assertEquals(6, JpegMetadata.readExif(tallBytes)?.orientation)
            assertEquals(1, exif.orientation)

            val thumb = assertNotNull(cam.thumbnail(jpeg.handle))
            val t = assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
            assertEquals(160 to 120, t.width to t.height)

            // The lone NEF is a real NEF: its embedded preview is the full-size rendered scene.
            val lone = photos.first { it.fromPreview }
            val nef = cam.download(lone.handle, lone.size).toList().fold(ByteArray(0)) { acc, c -> acc + c.bytes }
            val layout = assertIs<dev.shashinki.develop.NefParse.Parsed>(dev.shashinki.develop.NefLayout.parse(dev.shashinki.develop.SparseBytes.of(nef))).layout
            val preview = assertNotNull(layout.preview)
            val p = assertNotNull(BitmapFactory.decodeByteArray(nef, preview.dataOffset.toInt(), preview.dataLength.toInt()))
            assertEquals(1200 to 800, p.width to p.height)
            assertEquals("NIKON D70", assertNotNull(dev.shashinki.develop.NefExif.app1(dev.shashinki.develop.SparseBytes.of(nef))).let { JpegMetadata.readExifSegment(it)?.model })

            // ... and real raw data that develops to the same scene (stage B).
            val decoded = dev.shashinki.develop.NefRaw.decode(nef)
            assertTrue(decoded.meta.wbFromFile)
            val dev = dev.shashinki.develop.RawDeveloper(decoded.raw, decoded.meta)
            assertEquals(1200 to 800, dev.fullWidth to dev.fullHeight)
            val half = IntArray(dev.halfWidth * dev.halfHeight).also { dev.renderHalf(it) }
            val px = IntArray(1).also { p.getPixels(it, 0, 1, 600, 400, 1, 1) }[0]
            val got = half[200 * dev.halfWidth + 300]
            for (shift in intArrayOf(16, 8, 0)) {
                assertTrue(kotlin.math.abs(((px shr shift) and 0xFF) - ((got shr shift) and 0xFF)) <= 24, "%06X vs %06X".format(px and 0xFFFFFF, got and 0xFFFFFF))
            }

            // A shot renders a new photo with the current exposure.
            fake.iso = 800
            val shot = cam.capture()
            val added = cam.listObjects().first { it.handle == shot.objectHandle }
            val shotBytes = cam.download(added.handle, added.size).toList().fold(ByteArray(0)) { acc, c -> acc + c.bytes }
            assertEquals(800, JpegMetadata.readExif(shotBytes)?.iso)
        } finally {
            cam.close()
        }
    }
}
