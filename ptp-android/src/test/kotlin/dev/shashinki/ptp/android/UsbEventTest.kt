package dev.shashinki.ptp.android

import dev.shashinki.ptp.Container
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpProtocolException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.CompletionMethod
import dev.shashinki.ptp.nikon.NikonCamera
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class UsbEventTest {
    private val event = Container(Ptp.TYPE_EVENT, Ptp.EC_OBJECT_ADDED, 0, Container.command(0, 0, 0x10001).payload)

    @Test
    fun `an event in one packet is decoded`() {
        val io = ScriptedUsbIo().apply { interrupts += event.encode() }
        val c = UsbPtpTransport(io).readEvent(100)!!
        assertEquals(Ptp.EC_OBJECT_ADDED, c.code)
        assertEquals(listOf(0x10001L), c.params)
    }

    @Test
    fun `an event split across packets is reassembled, even across a timeout`() {
        val bytes = event.encode()
        val io = ScriptedUsbIo().apply {
            interrupts.addAll(listOf(bytes.copyOfRange(0, 8), 0, bytes.copyOfRange(8, bytes.size)))
        }
        val t = UsbPtpTransport(io)
        assertNull(t.readEvent(100)) // timeout after the first packet
        assertEquals(Ptp.EC_OBJECT_ADDED, t.readEvent(100)?.code)
    }

    @Test
    fun `timeouts return null and errors throw`() {
        val io = ScriptedUsbIo().apply { interrupts.addAll(listOf(0, -1)) }
        val t = UsbPtpTransport(io)
        assertNull(t.readEvent(100))
        assertFailsWith<PtpTransportException> { t.readEvent(100) }
        assertFailsWith<PtpProtocolException> {
            UsbPtpTransport(ScriptedUsbIo().apply { interrupts += byteArrayOf(0, 0x10, 0, 0) }).readEvent(100)
        }
    }

    @Test
    fun `no interrupt endpoint means no events`() {
        assertFalse(UsbPtpTransport(ScriptedUsbIo().apply { hasInterrupt = false }).hasEvents)
    }

    @Test
    fun `capture is confirmed through the interrupt pipe`() = runBlocking {
        val fake = FakeCamera()
        val io = FakeCameraUsbIo(fake)
        val cam = NikonCamera.open(
            UsbPtpTransport(io), fake.pid,
            NikonCamera.Config(pollInterval = 1.milliseconds, eventReadTimeout = 20.milliseconds),
        )
        assertEquals(CompletionMethod.INTERRUPT, cam.completionMethod)
        val r1 = cam.capture()
        val r2 = cam.capture()
        assertTrue(r1.confirmed && r2.confirmed)
        assertEquals(listOf(0x10001L, 0x10002L), listOf(r1.objectHandle, r2.objectHandle))
        cam.close()
        assertTrue(io.closed)
    }
}
