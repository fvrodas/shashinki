package dev.shashinki.ptp.android

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.nikon.DownloadMethod
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.fake.FakeCamera
import dev.shashinki.ptp.nikon.fake.FakeCard
import dev.shashinki.ptp.nikon.fake.FakeObject
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** Card reads over the packet-level pipe: multi-megabyte containers and chunked downloads (Develop M2). */
class UsbObjectTransferTest {
    private val config = NikonCamera.Config(
        pollInterval = 1.milliseconds,
        captureTimeout = 300.milliseconds,
        fixedWait = 20.milliseconds,
        busyRetryDelay = 1.milliseconds,
        eventReadTimeout = 20.milliseconds,
    )

    private fun <T> session(card: FakeCard, chunk: Int = 512 * 1024, block: suspend (NikonCamera, FakeCameraUsbIo) -> T): T =
        runBlocking {
            val io = FakeCameraUsbIo(FakeCamera(card))
            val cam = NikonCamera.open(UsbPtpTransport(io), 0x0406, config.copy(downloadChunk = chunk))
            try {
                block(cam, io)
            } finally {
                cam.close()
            }
        }

    @Test
    fun `a 3 MB object arrives whole over 64-byte packets`() {
        val big = FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(1), size = 3_000_000)
        session(FakeCard(listOf(big)).apply { partialObjects = false }) { cam, _ ->
            assertEquals(DownloadMethod.WHOLE, cam.downloadMethod)
            val obj = cam.listObjects().single()
            val chunks = cam.download(obj.handle, obj.size).toList()
            assertContentEquals(big.data, chunks.single().bytes)
            // The session is still in step afterwards.
            assertEquals("f/8", cam.readExposure()[Kind.APERTURE].text)
        }
    }

    @Test
    fun `chunks whose containers end on a packet boundary are followed by ZLPs`() {
        // 1 012 data bytes + 12 header bytes = 1 024 = 16 packets of 64: every chunk needs a ZLP.
        val obj = FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(1), size = 1_012 * 5 + 300)
        session(FakeCard(listOf(obj)), chunk = 1_012) { cam, _ ->
            assertEquals(DownloadMethod.PARTIAL, cam.downloadMethod)
            val listed = cam.listObjects().single()
            val out = ByteArray(listed.size.toInt())
            val chunks = cam.download(listed.handle, listed.size).toList()
            chunks.forEach { it.bytes.copyInto(out, it.offset.toInt()) }
            assertEquals(6, chunks.size)
            assertContentEquals(obj.data, out)
            assertEquals("f/8", cam.readExposure()[Kind.APERTURE].text)
        }
    }

    @Test
    fun `a capture between chunks is confirmed over the interrupt pipe`() {
        val obj = FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(1), size = 50_000)
        session(FakeCard(listOf(obj)), chunk = 10_000) { cam, _ ->
            val listed = cam.listObjects().single()
            var shotConfirmed = false
            cam.download(listed.handle, listed.size).collect {
                if (it.offset == 10_000L) shotConfirmed = cam.capture().confirmed
            }
            assertTrue(shotConfirmed)
            assertEquals(2, cam.listObjects().size)
        }
    }

    @Test
    fun `the read timeout applies to each bulk read, not to the whole container`() {
        val bytes = Container(Ptp.TYPE_DATA, Ptp.OC_GET_OBJECT, 3, ByteArray(40_000) { it.toByte() }).encode()
        val io = ScriptedUsbIo().apply {
            var pos = 0
            while (pos < bytes.size) {
                val n = minOf(UsbPtpTransport.MAX_CHUNK, bytes.size - pos)
                reads += bytes.copyOfRange(pos, pos + n)
                pos += n
            }
        }
        val received = UsbPtpTransport(io, readTimeoutMs = 1_234).receive()
        assertEquals(40_000, received.payload.size)
        assertEquals(List(3) { 1_234 }, io.inTimeouts)
    }
}
