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

            val jpeg = photos.first { it.developable }
            val bytes = cam.download(jpeg.handle, jpeg.size).toList().fold(ByteArray(0)) { acc, c -> acc + c.bytes }
            val bitmap = assertNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            assertEquals(1200 to 800, bitmap.width to bitmap.height)
            val exif = assertNotNull(JpegMetadata.readExif(bytes))
            assertEquals("NIKON D70", exif.model)
            assertEquals(Rational(fake.fNumber, 100), exif.fNumber)
            assertTrue(exif.hasThumbnail)

            val thumb = assertNotNull(cam.thumbnail(jpeg.handle))
            val t = assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
            assertEquals(160 to 120, t.width to t.height)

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
