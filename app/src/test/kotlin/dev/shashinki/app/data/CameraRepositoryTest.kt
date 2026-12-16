package dev.shashinki.app.data

import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.android.ConnectException
import dev.shashinki.ptp.android.UsbMode
import dev.shashinki.ptp.nikon.CaptureException
import dev.shashinki.ptp.nikon.ExposureException
import dev.shashinki.ptp.nikon.ExposureMode
import dev.shashinki.ptp.nikon.Kind
import dev.shashinki.ptp.nikon.fake.FakeCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CameraRepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val link = FakeCameraLink()
    private fun repository() = CameraRepository(link, testCameraConfig, scope)

    @After
    fun tearDown() = scope.cancel()

    private suspend inline fun <reified T : CameraState> CameraRepository.await(): T =
        withTimeout(5_000) { state.first { it is T } as T }

    private suspend fun CameraRepository.awaitExposure(): CameraState.Connected =
        withTimeout(5_000) { state.first { it is CameraState.Connected && it.exposure != null } as CameraState.Connected }

    @Test
    fun `no camera, then auto-connect when one with permission is plugged in`() = runBlocking<Unit> {
        val repo = repository()
        repo.await<CameraState.NoCamera>()
        link.plug()
        val c = repo.awaitExposure()
        assertEquals("D70 (emulated)", c.info.model)
        assertTrue(c.info.verified)
        assertFalse(c.info.demo)
        assertEquals("f/8", c.exposure!![Kind.APERTURE].text)
    }

    @Test
    fun `permission is requested before connecting`() = runBlocking<Unit> {
        link.plug(permission = false)
        val repo = repository()
        repo.await<CameraState.NeedsPermission>()
        link.grantOnRequest = false
        repo.connectAttached()
        assertTrue(repo.await<CameraState.NeedsPermission>().denied)
        link.grantOnRequest = true
        repo.connectAttached()
        repo.awaitExposure()
    }

    @Test
    fun `mass storage mode is reported`() = runBlocking<Unit> {
        link.plug(mode = UsbMode.MASS_STORAGE)
        repository().await<CameraState.MassStorage>()
    }

    @Test
    fun `unplugging closes the camera`() = runBlocking<Unit> {
        val fake = link.plug()
        val repo = repository()
        repo.awaitExposure()
        link.unplug()
        repo.await<CameraState.Lost>()
        assertTrue(fake.closed)
        // Plugging it back in reconnects.
        link.plug()
        repo.awaitExposure()
    }

    @Test
    fun `manual disconnect leaves the camera available`() = runBlocking<Unit> {
        link.plug()
        val repo = repository()
        repo.awaitExposure()
        repo.disconnect()
        repo.await<CameraState.Available>()
        repo.connectAttached()
        repo.awaitExposure()
        assertEquals(2, link.opens)
    }

    @Test
    fun `open failures are shown until retry`() = runBlocking<Unit> {
        link.failOpen = ConnectException.ClaimFailed()
        link.plug()
        val repo = repository()
        assertIs<ConnectException.ClaimFailed>(repo.await<CameraState.Failed>().error)
        link.failOpen = null
        repo.retry()
        repo.awaitExposure()
    }

    @Test
    fun `demo mode uses the emulated camera`() = runBlocking<Unit> {
        val repo = repository()
        repo.await<CameraState.NoCamera>()
        repo.connectDemo()
        val c = repo.awaitExposure()
        assertTrue(c.info.demo)
        assertEquals(CameraRepository.DEMO_NAME, c.info.model)
        assertTrue(repo.capture().confirmed)
        repo.disconnect()
        repo.await<CameraState.NoCamera>()
    }

    @Test
    fun `exposure changes are applied and re-read`() = runBlocking<Unit> {
        val fake = link.plug()
        val repo = repository()
        repo.awaitExposure()
        repo.setExposure(Kind.ISO, 400)
        assertEquals("ISO 400", (repo.state.value as CameraState.Connected).exposure!![Kind.ISO].text)
        assertEquals(400L, fake.iso)

        fake.mode = 0x8010
        assertFailsWith<ExposureException.Refused> { repo.setExposure(Kind.APERTURE, 560) }
        // The failed set still refreshed the state, so the UI now shows the locks.
        val e = (repo.state.value as CameraState.Connected).exposure!!
        assertEquals(0x8010L, e.mode)
        assertFalse(e[Kind.APERTURE].editable)
        assertEquals(ExposureMode.name(0x8010), e.modeText)
    }

    @Test
    fun `capture marks the camera busy and maps errors`() = runBlocking<Unit> {
        val fake = link.plug()
        val repo = repository()
        repo.awaitExposure()
        val r = repo.capture()
        assertTrue(r.confirmed)
        assertEquals(1, fake.shots)
        assertFalse((repo.state.value as CameraState.Connected).busy)

        fake.failCaptures += Ptp.RC_STORE_FULL
        assertFailsWith<CaptureException.StoreFull> { repo.capture() }
        assertIs<CameraState.Connected>(repo.state.value) // not a link failure
    }

    @Test
    fun `a broken link during an operation fails the connection`() = runBlocking<Unit> {
        val fake = link.plug()
        val repo = repository()
        repo.awaitExposure()
        fake.close() // like a cable pulled before the detach broadcast arrives
        assertFails { repo.capture() }
        repo.await<CameraState.Failed>()
    }

    private suspend fun assertFails(block: suspend () -> Unit) {
        val failed = try {
            block()
            false
        } catch (_: Exception) {
            true
        }
        assertTrue(failed, "expected an exception")
    }

    @Test
    fun `frames left are read on connect and after each shot`() = runBlocking<Unit> {
        val fake = link.plug()
        val repo = repository()
        withTimeout(5_000) { repo.state.first { it is CameraState.Connected && it.framesLeft == FakeCamera.FREE_IMAGES } }
        repo.capture()
        withTimeout(5_000) { repo.state.first { (it as? CameraState.Connected)?.framesLeft == FakeCamera.FREE_IMAGES - 1 } }
        fake.cardInserted = false
        repo.refreshExposure()
        withTimeout(5_000) { repo.state.first { it is CameraState.Connected && it.framesLeft == null } }
    }

    @Test
    fun `camera details list the raw shutter values with their labels`() = runBlocking<Unit> {
        link.plug()
        val repo = repository()
        repo.awaitExposure()
        val report = repo.cameraDetails()!!
        assertTrue("Shutter property in use: 0x500D" in report, report)
        assertTrue("0x500D: type 0x0006, writable, current 40 (1/250)" in report, report)
        assertTrue("  enum of ${FakeCamera.SHUTTERS.size}, in camera order:" in report, report)
        assertTrue("  40 -> 1/250" in report, report)
        assertTrue("0xD100: not advertised" in report, report)
    }

    @Test
    fun `camera details report the card`() = runBlocking<Unit> {
        val fake = link.plug()
        fake.card.add(dev.shashinki.ptp.nikon.fake.FakeObject.jpeg("DSC_0001.JPG", "20260101T120000"))
        val repo = repository()
        repo.awaitExposure()
        val report = repo.cameraDetails()!!
        assertTrue("  0x101B GetPartialObject: yes" in report, report)
        assertTrue("  Download method: PARTIAL" in report, report)
        assertTrue("  Files: 1 (1 JPEG, 0 RAW, 0 OTHER)" in report, report)
        assertTrue("  DSC_0001.JPG: format 0x3801, 4000 B, thumb 0x3801 160x120 (256 B), image 3008x2000, 20260101T120000" in report, report)
        assertTrue("  GetThumb DSC_0001.JPG: 256 B in" in report, report)
        assertTrue("  GetPartialObject 4000 B in" in report, report)
    }

    @Test
    fun `camera details probe the first NEF without reading it whole`() = runBlocking<Unit> {
        val fake = link.plug()
        val nef = dev.shashinki.develop.TestNef.build()
        fake.card.add(dev.shashinki.ptp.nikon.fake.FakeObject("DSC_0002.NEF", Ptp.OFC_UNDEFINED, nef, captureDate = "20260101T120000"))
        val repo = repository()
        repo.awaitExposure()
        val report = repo.cameraDetails()!!
        assertTrue("NEF DSC_0002.NEF (${nef.size} B, format 0x3000)" in report, report)
        assertTrue("  PREVIEW: 3008x2000, 300000 B" in report, report)
        assertTrue("  RAW: 3008x2000, 2000000 B" in report, report)
        assertTrue("MakerNote v0210" in report && "NEFCompression 1" in report, report)
        val read = Regex("""Read (\d+) B in (\d+) requests""").find(report)!!.groupValues[1].toLong()
        assertTrue(read < 200_000, "read $read of ${nef.size}")
    }

    @Test
    fun `camera details say when there is no NEF or it isn't one`() = runBlocking<Unit> {
        val fake = link.plug()
        val repo = repository()
        repo.awaitExposure()
        assertTrue("NEF: none on the card" in repo.cameraDetails()!!)
        fake.card.add(dev.shashinki.ptp.nikon.fake.FakeObject.nef("DSC_0009.NEF", "20260101T120000"))
        assertTrue("  Not a NEF: no TIFF header" in repo.cameraDetails()!!)
    }

    @Test
    fun `files added outside an app capture are body shots`() = runBlocking<Unit> {
        var now = 0L
        val fake = link.plug()
        val repo = CameraRepository(link, testCameraConfig.copy(clock = { now }), scope)
        repo.awaitExposure()
        val body = mutableListOf<Long>()
        val all = mutableListOf<Long>()
        val jobs = listOf(
            scope.launch(start = CoroutineStart.UNDISPATCHED) { repo.bodyShots.collect { body += it } },
            scope.launch(start = CoroutineStart.UNDISPATCHED) { repo.objectsAdded.collect { all += it } },
        )
        val app = repo.capture().objectHandle!!
        val late = fake.pressShutter() // inside the grace: the second file of the app's shot
        withTimeout(5_000) { while (all.size < 2) delay(10) }
        now += CameraRepository.APP_SHOT_GRACE_MS
        val pressed = fake.pressShutter()
        withTimeout(5_000) { while (all.size < 3) delay(10) }
        assertEquals(listOf(app, late, pressed), all)
        assertEquals(listOf(pressed), body)
        jobs.forEach { it.cancel() }
    }
}
