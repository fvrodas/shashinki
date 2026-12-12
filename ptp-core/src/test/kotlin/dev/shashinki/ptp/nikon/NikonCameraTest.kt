package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.PtpResponseException
import dev.shashinki.ptp.PtpTransportException
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** Short timings so capture tests run in real time quickly (the event pump is a real thread). */
internal val testConfig = NikonCamera.Config(
    pollInterval = 1.milliseconds,
    captureTimeout = 300.milliseconds,
    fixedWait = 20.milliseconds,
    busyRetryDelay = 1.milliseconds,
    eventReadTimeout = 20.milliseconds,
)

internal fun <T> withCamera(fake: FakeCamera = FakeCamera(), block: suspend (NikonCamera, FakeCamera) -> T): T =
    runBlocking {
        val cam = NikonCamera.open(fake, fake.pid, testConfig)
        try {
            block(cam, fake)
        } finally {
            cam.close()
        }
    }

class NikonCameraTest {
    @Test
    fun `open reads DeviceInfo and resolves capabilities`() = withCamera { cam, _ ->
        assertEquals("D70 (emulated)", cam.model)
        assertEquals("D70", cam.knownModel?.name)
        assertEquals(CaptureMethod.INITIATE_CAPTURE, cam.captureMethod)
        assertEquals(CompletionMethod.INTERRUPT, cam.completionMethod)
    }

    @Test
    fun `completion method follows the advertised event paths`() {
        fun method(setup: FakeCamera.() -> Unit) = withCamera(FakeCamera().apply(setup)) { cam, _ -> cam.completionMethod }
        assertEquals(CompletionMethod.CHECK_EVENT, method { eventsViaCheck = true })
        assertEquals(CompletionMethod.DEVICE_READY, method { noEvents = true })
        assertEquals(CompletionMethod.FIXED_WAIT, method { noEvents = true; deviceReady = false })
    }

    @Test
    fun `read exposure and mode-dial locks`() = withCamera { cam, f ->
        var e = cam.readExposure()
        assertEquals("M (manual)", e.modeText)
        assertEquals(80L, e.battery)
        Kind.entries.forEach { assertTrue(e[it].editable, "$it should be editable in M: ${e[it].lock}") }
        assertEquals(listOf("f/8", "1/250", "ISO 200"), e.settings.map { it.text })

        f.mode = ExposureMode.APERTURE
        e = cam.readExposure()
        assertTrue(e[Kind.APERTURE].editable)
        assertFalse(e[Kind.SHUTTER].editable)
        assertEquals(Lock.ModeDial(Kind.SHUTTER, ExposureMode.APERTURE), e[Kind.SHUTTER].lock)
        assertTrue(e[Kind.ISO].editable)

        f.mode = 0x8010
        e = cam.readExposure()
        Kind.entries.forEach { assertFalse(e[it].editable, "$it should be locked in Auto") }
        // The camera itself refuses too.
        val err = assertFailsWith<ExposureException.Refused> { cam.setExposure(Kind.APERTURE, 560) }
        assertEquals(Nikon.RC_INVALID_STATUS, err.code)
    }

    @Test
    fun `step and match`() = withCamera { cam, f ->
        val e = cam.readExposure()
        val sh = e[Kind.SHUTTER]
        assertEquals("1/125", sh.step(1)?.let { ExposureFormat.format(sh.code, it) })
        assertEquals("1/500", sh.step(-1)?.let { ExposureFormat.format(sh.code, it) })
        mapOf("1/60" to "1/60", "2" to "2\"", "30\"" to "30\"", "bulb" to "Bulb", "0.5s" to "0.5\"").forEach { (text, want) ->
            assertEquals(want, ExposureFormat.format(sh.code, sh.match(text)), "shutter \"$text\"")
        }
        val ap = e[Kind.APERTURE]
        mapOf("5.6" to "f/5.6", "f/11" to "f/11", "F8" to "f/8").forEach { (text, want) ->
            assertEquals(want, ExposureFormat.format(ap.code, ap.match(text)), "aperture \"$text\"")
        }
        val noMatch = assertFailsWith<ExposureException.NoMatch> { e[Kind.ISO].match("3200") }
        assertEquals("ISO 1600", noMatch.offered.last())
        assertFailsWith<ExposureException.Unparseable> { e[Kind.ISO].match("lots") }

        // Apply and read back.
        assertEquals(560L, cam.setExposure(Kind.APERTURE, ap.match("5.6")))
        assertEquals(560L, f.fNumber)
        assertEquals(800L, cam.setExposure(Kind.ISO, e[Kind.ISO].match("iso 800")))
        assertEquals(800L, f.iso)
    }

    @Test
    fun `step from a value that is not in the list goes to the nearest one`() {
        val desc = dev.shashinki.ptp.PropDesc(
            Nikon.PROP_EXPOSURE_INDEX, dev.shashinki.ptp.DataType.UINT16, true, 300, 300,
            dev.shashinki.ptp.PropForm.Enumeration(listOf(200L, 250, 320, 400)),
        )
        val s = Setting(Kind.ISO, Nikon.PROP_EXPOSURE_INDEX, desc)
        assertEquals(320L, s.step(1))
        assertEquals(250L, s.step(-1))
        assertNull(s.copy(desc = desc.copy(current = 400)).step(1))
        assertNull(s.copy(desc = desc.copy(current = 200)).step(-1))
    }

    @Test
    fun `range forms are expanded`() {
        val desc = dev.shashinki.ptp.PropDesc(
            Nikon.PROP_EXPOSURE_INDEX, dev.shashinki.ptp.DataType.UINT16, true, 200, 200,
            dev.shashinki.ptp.PropForm.Range(200, 400, 100),
        )
        assertEquals(listOf(200L, 300, 400), Setting(Kind.ISO, desc.code, desc).values)
    }

    @Test
    fun `values not offered are rejected before sending`() = withCamera { cam, _ ->
        val e = assertFailsWith<ExposureException.NotOffered> { cam.setExposure(Kind.ISO, 3200) }
        assertEquals(FakeCamera.ISOS, e.offered)
    }

    @Test
    fun `capture is confirmed through each event path`() {
        val paths = mapOf<String, FakeCamera.() -> Unit>(
            "interrupt" to {},
            "checkevent" to { eventsViaCheck = true },
            "nikon capture op" to { nikonCaptureOnly = true },
        )
        for ((name, setup) in paths) {
            withCamera(FakeCamera().apply(setup)) { cam, f ->
                val res = cam.capture()
                assertEquals(1, f.shots, name)
                assertTrue(res.confirmed, "$name: $res")
                assertEquals(0x10001L, res.objectHandle, name)
                assertNull(res.unconfirmed, name)
            }
        }
    }

    @Test
    fun `capture without events finishes unconfirmed`() {
        withCamera(FakeCamera().apply { noEvents = true }) { cam, f ->
            val res = cam.capture()
            assertEquals(1, f.shots)
            assertFalse(res.confirmed)
            assertEquals(Unconfirmed.CAMERA_READY_AGAIN, res.unconfirmed)
        }
        withCamera(FakeCamera().apply { noEvents = true; deviceReady = false }) { cam, _ ->
            val res = cam.capture()
            assertEquals(Unconfirmed.ASSUMED_AFTER_WAIT, res.unconfirmed)
            assertTrue(res.took >= testConfig.fixedWait)
        }
    }

    @Test
    fun `stale events from earlier shots are ignored`() = withCamera { cam, _ ->
        assertEquals(0x10001L, cam.capture().objectHandle)
        assertEquals(0x10002L, cam.capture().objectHandle)
    }

    @Test
    fun `capture errors are mapped and classified`() {
        val f = FakeCamera().apply {
            failCaptures += listOf(Ptp.RC_STORE_FULL, Nikon.RC_OUT_OF_FOCUS, Ptp.RC_STORE_NOT_AVAILABLE, Ptp.RC_GENERAL_ERROR)
        }
        withCamera(f) { cam, _ ->
            assertIs<CaptureException.StoreFull>(assertFails { cam.capture() }).also { assertTrue(Intervalometer.isFatal(it)) }
            assertIs<CaptureException.OutOfFocus>(assertFails { cam.capture() }).also { assertFalse(Intervalometer.isFatal(it)) }
            assertIs<CaptureException.NoCard>(assertFails { cam.capture() }).also { assertTrue(Intervalometer.isFatal(it)) }
            assertIs<PtpResponseException>(assertFails { cam.capture() }).also { assertFalse(Intervalometer.isFatal(it)) }
            assertEquals(0, f.shots)
        }
    }

    @Test
    fun `transport failures are fatal`() {
        assertTrue(Intervalometer.isFatal(PtpTransportException("detached")))
        assertTrue(Intervalometer.isFatal(CaptureException.NoCapture()))
        assertFalse(Intervalometer.isFatal(ExposureException.NotSupported(Kind.ISO)))
    }

    @Test
    fun `busy camera is retried once`() = withCamera { cam, f ->
        f.busy = 1
        assertNotNull(cam.readExposure().mode)
        f.busy = 1
        assertEquals(400L, cam.setExposure(Kind.ISO, 400))
    }

    @Test
    fun `close stops the event pump and closes the transport`() {
        val f = FakeCamera()
        withCamera(f) { _, _ -> }
        assertTrue(f.closed)
        assertFalse(Thread.getAllStackTraces().keys.any { it.name == "ptp-events" && it.isAlive })
    }

    private suspend fun assertFails(block: suspend () -> Unit): Throwable =
        try {
            block()
            throw AssertionError("expected an exception")
        } catch (e: AssertionError) {
            throw e
        } catch (e: Throwable) {
            e
        }

    @Test
    fun `free images come from GetStorageInfo and drop after a shot`() = withCamera { cam, f ->
        assertEquals(FakeCamera.FREE_IMAGES, cam.freeImages())
        cam.capture()
        assertEquals(FakeCamera.FREE_IMAGES - 1, cam.freeImages())
        f.freeImages = 0
        assertEquals(0L, cam.freeImages())
    }

    @Test
    fun `free images are unknown without a card or storage ops`() {
        withCamera(FakeCamera().apply { cardInserted = false }) { cam, _ -> assertNull(cam.freeImages()) }
        withCamera(FakeCamera().apply { storageOps = false }) { cam, _ -> assertNull(cam.freeImages()) }
        withCamera(FakeCamera().apply { freeImages = StorageInfoUnknown }) { cam, _ -> assertNull(cam.freeImages()) }
    }

    @Test
    fun `shutter prefers 0xD100 when the body offers it`() = withCamera(FakeCamera().apply { nikonShutter = true }) { cam, f ->
        assertEquals(Nikon.PROP_NIKON_SHUTTER, cam.propFor(Kind.SHUTTER))
        val s = cam.readExposure()[Kind.SHUTTER]
        assertEquals(listOf("1/8000", "1/6400", "1/250", "30\"", "Bulb"), s.values.map { ExposureFormat.format(s.code, it) })
        // 1/8000 and 1/6400 are distinct values here, unlike on 0x500D.
        val fastest = s.match("1/8000")
        assertEquals(fastest, cam.setExposure(Kind.SHUTTER, fastest))
        assertEquals(FakeCamera.NIKON_SHUTTERS[0], f.nikonShutterValue)
        assertEquals("1/8000", cam.readExposure()[Kind.SHUTTER].text)
        withCamera { plain, _ -> assertEquals(Nikon.PROP_EXPOSURE_TIME, plain.propFor(Kind.SHUTTER)) }
    }
}

private const val StorageInfoUnknown = 0xFFFFFFFFL
