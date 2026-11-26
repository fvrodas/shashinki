package dev.shashinki.ptp.android

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpProtocolException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class UsbPtpTransportTest {
    private fun data(size: Int) = Container(Ptp.TYPE_DATA, 0x1016, 7, ByteArray(size) { it.toByte() })

    @Test
    fun `small container is one write without a ZLP`() {
        val io = ScriptedUsbIo()
        UsbPtpTransport(io).send(Container.command(Ptp.OC_OPEN_SESSION, 0, 1))
        assertEquals(listOf(16), io.writes.map { it.size })
    }

    @Test
    fun `container of exactly one packet is followed by a ZLP`() {
        val io = ScriptedUsbIo()
        UsbPtpTransport(io).send(data(64 - Ptp.HEADER_LEN))
        assertEquals(listOf(64, 0), io.writes.map { it.size })
    }

    @Test
    fun `large containers are chunked and short writes are continued`() {
        val c = data(40_000)
        val io = ScriptedUsbIo()
        UsbPtpTransport(io).send(c)
        assertTrue(io.writes.all { it.size <= UsbPtpTransport.MAX_CHUNK })
        assertContentEquals(c.encode(), io.writes.reduce(ByteArray::plus))

        val slow = ScriptedUsbIo(maxWrite = 1000)
        UsbPtpTransport(slow).send(c)
        assertContentEquals(c.encode(), slow.writes.reduce(ByteArray::plus))
    }

    @Test
    fun `failed writes throw a transport error`() {
        val io = ScriptedUsbIo().apply { failWrites = true }
        assertFailsWith<PtpTransportException> { UsbPtpTransport(io).send(data(4)) }
    }

    @Test
    fun `receive reassembles a container across reads`() {
        val c = data(20_000)
        val bytes = c.encode()
        val io = ScriptedUsbIo().apply {
            reads += bytes.copyOfRange(0, 16_384)
            reads += bytes.copyOfRange(16_384, bytes.size)
        }
        val r = UsbPtpTransport(io).receive()
        assertEquals(c.code, r.code)
        assertContentEquals(c.payload, r.payload)
    }

    @Test
    fun `a header split across reads is handled`() {
        val bytes = Container(Ptp.TYPE_RESPONSE, Ptp.RC_OK, 3).encode()
        val io = ScriptedUsbIo().apply {
            reads += bytes.copyOfRange(0, 4)
            reads += bytes.copyOfRange(4, bytes.size)
        }
        assertEquals(Ptp.RC_OK, UsbPtpTransport(io).receive().code)
    }

    @Test
    fun `up to three stray ZLPs before a header are ignored`() {
        val bytes = Container(Ptp.TYPE_RESPONSE, Ptp.RC_OK, 3).encode()
        val ok = ScriptedUsbIo().apply { reads.addAll(listOf(0, 0, 0, bytes)) }
        assertEquals(Ptp.RC_OK, UsbPtpTransport(ok).receive().code)

        val bad = ScriptedUsbIo().apply { reads.addAll(listOf(0, 0, 0, 0, bytes)) }
        assertFailsWith<PtpProtocolException> { UsbPtpTransport(bad).receive() }
    }

    @Test
    fun `read errors and bad lengths are typed`() {
        assertFailsWith<PtpTransportException> { UsbPtpTransport(ScriptedUsbIo().apply { reads += -1 }).receive() }

        val partial = data(200).encode()
        val cut = ScriptedUsbIo().apply { reads.addAll(listOf(partial.copyOf(64), -1)) }
        assertFailsWith<PtpTransportException> { UsbPtpTransport(cut).receive() }

        val tiny = ScriptedUsbIo().apply { reads += byteArrayOf(4, 0, 0, 0, 3, 0, 1, 0x20, 0, 0, 0, 0) }
        assertFailsWith<PtpProtocolException> { UsbPtpTransport(tiny).receive() }
    }

    @Test
    fun `closed transport refuses I O and closes the connection`() {
        val io = ScriptedUsbIo()
        val t = UsbPtpTransport(io)
        t.close()
        assertTrue(io.closed)
        assertFailsWith<PtpTransportException> { t.send(data(1)) }
    }

    @Test
    fun `a full camera session runs over the simulated pipe`() = runBlocking {
        val fake = FakeCamera().apply { noEvents = true } // events arrive on the interrupt pipe, tested separately
        val io = FakeCameraUsbIo(fake)
        val cam = NikonCamera.open(
            UsbPtpTransport(io), fake.pid,
            NikonCamera.Config(pollInterval = 1.milliseconds, busyRetryDelay = 1.milliseconds),
        )
        val e = cam.readExposure()
        assertEquals(listOf("f/8", "1/250", "ISO 200"), e.settings.map { it.text })
        assertEquals(400L, cam.setExposure(Kind.ISO, 400))
        cam.capture()
        assertEquals(1, fake.shots)
        cam.close()
        assertTrue(io.closed)
    }
}
