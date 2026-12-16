package dev.shashinki.app.data.develop

import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.CameraState
import dev.shashinki.app.data.FakeCameraLink
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.develop.ExifData
import dev.shashinki.develop.JpegMetadata
import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.nikon.ObjectKind
import dev.shashinki.ptp.nikon.fake.FakeCamera
import dev.shashinki.ptp.nikon.fake.FakeObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhotoLibraryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val link = FakeCameraLink().apply { config = testCameraConfig.copy(downloadChunk = 1_000) }
    private val running = MutableStateFlow(false)

    @After
    fun tearDown() = scope.cancel()

    private fun card(fake: FakeCamera) = fake.card.apply {
        add(FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(10), size = 3_500))
        add(FakeObject.nef("DSC_0002.NEF", FakeObject.date(20)))
        add(FakeObject.jpeg("DSC_0002.JPG", FakeObject.date(20)))
        add(FakeObject.nef("DSC_0003.NEF", FakeObject.date(30)))
        add(FakeObject("NCFL.DAT", Ptp.OFC_UNDEFINED, ByteArray(10), captureDate = FakeObject.date(40)))
    }

    private fun setup(): Triple<FakeCamera, CameraRepository, PhotoLibrary> {
        val fake = link.plug()
        card(fake)
        val repo = CameraRepository(link, testCameraConfig, scope)
        return Triple(fake, repo, PhotoLibrary(repo, running, scope))
    }

    private suspend fun PhotoLibrary.ready(count: Int? = null): LibraryState.Ready = withTimeout(5_000) {
        state.filterIsInstance<LibraryState.Ready>().first { !it.refreshing && it.pending == 0 && (count == null || it.photos.size == count) }
    }

    @Test
    fun `lists the card with NEF+JPEG pairs folded and other files left out`() = runBlocking<Unit> {
        val (_, _, lib) = setup()
        val photos = lib.ready().photos
        assertEquals(listOf("DSC_0003.NEF", "DSC_0002.JPG", "DSC_0001.JPG"), photos.map { it.filename })
        assertEquals(listOf(ObjectKind.RAW, ObjectKind.JPEG, ObjectKind.JPEG), photos.map { it.kind })
        assertEquals(listOf(false, true, false), photos.map { it.rawSibling })
        // A lone NEF is developable through its embedded preview (D47).
        assertEquals(listOf(true, true, true), photos.map { it.developable })
        assertEquals(listOf(true, false, false), photos.map { it.fromPreview })
    }

    @Test
    fun `a capture adds a tile through ObjectAdded without listing again`() = runBlocking<Unit> {
        val (fake, repo, lib) = setup()
        lib.ready(3)
        val listings = fake.count(Ptp.OC_GET_OBJECT_HANDLES)
        repo.capture()
        val photos = lib.ready(4).photos
        assertEquals("DSC_0006.JPG", photos.first().filename)
        assertEquals(listings, fake.count(Ptp.OC_GET_OBJECT_HANDLES))
    }

    @Test
    fun `a new shot's tile is found once its details are read`() = runBlocking<Unit> {
        val (_, repo, lib) = setup()
        lib.ready(3)
        val handle = repo.capture().objectHandle!!
        val photo = assertNotNull(lib.awaitPhoto(handle, timeoutMs = 5_000))
        assertEquals("DSC_0006.JPG", photo.filename)
        assertTrue(photo.loaded)
    }

    @Test
    fun `a NEF+JPEG shot resolves to the pair's JPEG tile, whichever file is reported`() = runBlocking<Unit> {
        val (fake, _, lib) = setup()
        lib.ready(3)
        val files = ArrayDeque(listOf(FakeObject.nef("DSC_0100.NEF", FakeObject.date(100)), FakeObject.jpeg("DSC_0100.JPG", FakeObject.date(100))))
        fake.card.shotFactory = { files.removeFirst() }
        val nef = fake.pressShutter()
        val jpeg = fake.pressShutter()
        for (h in listOf(nef, jpeg)) {
            val photo = assertNotNull(lib.awaitPhoto(h, waitForRaw = true, timeoutMs = 5_000))
            assertEquals("DSC_0100.JPG", photo.filename)
            assertEquals(nef, photo.rawHandle)
        }
    }

    @Test
    fun `a lone NEF shot is returned after the pair wait`() = runBlocking<Unit> {
        val (fake, _, lib) = setup()
        lib.ready(3)
        fake.card.shotFactory = { FakeObject.nef("DSC_0100.NEF", FakeObject.date(100)) }
        val photo = assertNotNull(lib.awaitPhoto(fake.pressShutter(), timeoutMs = 5_000, pairMs = 200))
        assertEquals(ObjectKind.RAW, photo.kind)
    }

    @Test
    fun `a shot that never reaches the grid times out`() = runBlocking<Unit> {
        val (_, _, lib) = setup()
        lib.ready(3)
        assertNull(lib.awaitPhoto(0x7777, timeoutMs = 300))
    }

    @Test
    fun `thumbnails are cached in memory`() = runBlocking<Unit> {
        val (fake, _, lib) = setup()
        val photo = lib.ready().photos.last()
        val first = lib.thumbnail(photo)
        assertContentEquals(FakeObject.pattern(256, "DSC_0001.JPG".hashCode() + 1), first)
        assertContentEquals(first, lib.thumbnail(photo))
        assertEquals(1, fake.count(Ptp.OC_GET_THUMB))
        assertContentEquals(first, lib.cachedThumbnail(photo))
    }

    @Test
    fun `orientation is read once from the file's head, not the whole file`() = runBlocking<Unit> {
        val (fake, _, lib) = setup()
        val exif = JpegMetadata.exifSegment(ExifData(model = "NIKON D70", orientation = 6))
        val body = ByteArray(20_000)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + body + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        fake.card.add(FakeObject("DSC_0009.JPG", Ptp.OFC_EXIF_JPEG, jpeg, captureDate = FakeObject.date(90), width = 3008, height = 2000))
        lib.refresh()
        val photos = lib.ready(4).photos
        val tall = photos.first { it.filename == "DSC_0009.JPG" }

        val before = fake.objectBytesSent
        assertEquals(6, lib.orientation(tall))
        assertTrue(fake.objectBytesSent - before <= PhotoLibrary.ORIENTATION_HEAD)
        val reads = fake.count(Ptp.OC_GET_PARTIAL_OBJECT)
        assertEquals(6, lib.orientation(tall))
        assertEquals(reads, fake.count(Ptp.OC_GET_PARTIAL_OBJECT))
        // A file without EXIF is upright.
        assertEquals(1, lib.orientation(photos.first { it.filename == "DSC_0001.JPG" }))
    }

    @Test
    fun `downloads are exact, kept for the last three photos, and not repeated`() = runBlocking<Unit> {
        val (fake, repo, lib) = setup()
        lib.ready()
        repeat(2) { repo.capture() }
        val jpegs = lib.ready(5).photos.filter { it.kind == ObjectKind.JPEG }
        assertEquals(4, jpegs.size)

        val oldest = jpegs.last() // DSC_0001: 3 500 bytes in 4 chunks
        val states = lib.download(oldest).toList()
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 3_500L), states.filterIsInstance<DownloadState.Progress>().map { it.received })
        assertContentEquals(FakeObject.pattern(3_500, "DSC_0001.JPG".hashCode()), assertIs<DownloadState.Done>(states.last()).bytes)

        val reads = fake.count(Ptp.OC_GET_PARTIAL_OBJECT)
        assertIs<DownloadState.Done>(lib.download(oldest).toList().single())
        assertEquals(reads, fake.count(Ptp.OC_GET_PARTIAL_OBJECT))

        jpegs.dropLast(1).forEach { lib.download(it).last() }
        assertEquals(3, lib.heldOriginals)
        assertFalse(lib.isDownloaded(oldest))
        assertTrue(jpegs.dropLast(1).all(lib::isDownloaded))
    }

    @Test
    fun `a cancelled download keeps nothing`() = runBlocking<Unit> {
        val (_, _, lib) = setup()
        val photo = lib.ready().photos.last()
        assertEquals(2, lib.download(photo).take(2).toList().size)
        assertFalse(lib.isDownloaded(photo))
        assertEquals(0, lib.heldOriginals)
    }

    @Test
    fun `disconnecting drops everything`() = runBlocking<Unit> {
        val (_, repo, lib) = setup()
        val photo = lib.ready().photos.last()
        lib.thumbnail(photo)
        lib.download(photo).last()
        assertTrue(lib.heldBytes > 0)
        repo.disconnect()
        withTimeout(5_000) { lib.state.first { it == LibraryState.Idle } }
        assertEquals(0L, lib.heldBytes)
        assertNull(lib.cachedThumbnail(photo))
    }

    @Test
    fun `card reads pause during an interval run and catch up after`() = runBlocking<Unit> {
        val (fake, repo, lib) = setup()
        val photos = lib.ready(3).photos
        val cached = photos.last()
        lib.thumbnail(cached)
        lib.download(cached).last()
        running.value = true
        withTimeout(5_000) { lib.paused.first { it } }

        val thumbs = fake.count(Ptp.OC_GET_THUMB)
        assertNull(lib.thumbnail(photos[1]))
        assertEquals(thumbs, fake.count(Ptp.OC_GET_THUMB))
        assertFailsWith<LibraryPausedException> { lib.download(photos[1]).toList() }
        // Cached data still serves.
        assertTrue(lib.thumbnail(cached) != null)
        assertIs<DownloadState.Done>(lib.download(cached).toList().single())

        // A shot during the run is listed only once the run ends.
        val infos = fake.count(Ptp.OC_GET_OBJECT_INFO)
        repo.capture()
        // The new shot shows at once as a placeholder; its details wait for the run to end.
        val during = withTimeout(5_000) { lib.state.filterIsInstance<LibraryState.Ready>().first { it.photos.size == 4 } }
        assertEquals(1, during.pending)
        kotlinx.coroutines.delay(200)
        assertEquals(infos, fake.count(Ptp.OC_GET_OBJECT_INFO))
        running.value = false
        assertEquals("DSC_0006.JPG", lib.ready(4).photos.first().filename)
    }

    @Test
    fun `a lost link during a download fails the camera`() = runBlocking<Unit> {
        val (fake, repo, lib) = setup()
        val photo = lib.ready().photos.last()
        assertFailsWith<Exception> {
            lib.download(photo).collect { if (it is DownloadState.Progress) fake.close() }
        }
        withTimeout(5_000) { repo.state.first { it is CameraState.Failed } }
        withTimeout(5_000) { lib.state.first { it == LibraryState.Idle } }
        assertFalse(lib.isDownloaded(photo))
    }

    @Test
    fun `no card`() = runBlocking<Unit> {
        val fake = link.plug()
        fake.cardInserted = false
        val repo = CameraRepository(link, testCameraConfig, scope)
        val lib = PhotoLibrary(repo, running, scope)
        withTimeout(5_000) { lib.state.first { it == LibraryState.NoCard } }
    }

    @Test
    fun `low memory keeps only the original being edited`() = runBlocking<Unit> {
        val (_, repo, lib) = setup()
        lib.ready()
        repo.capture()
        val jpegs = lib.ready(4).photos.filter { it.kind == ObjectKind.JPEG }
        jpegs.forEach { lib.download(it).last() }
        assertEquals(3, lib.heldOriginals)
        lib.editingKey = jpegs.first().key
        @Suppress("DEPRECATION")
        lib.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(1, lib.heldOriginals)
        assertTrue(lib.isDownloaded(jpegs.first()))
        @Suppress("DEPRECATION")
        lib.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertEquals(0L, lib.heldBytes)
    }

    @Test
    fun `byte LRU bounds bytes and entries`() {
        val lru = ByteLru(maxBytes = 10)
        lru.put("a", ByteArray(4))
        lru.put("b", ByteArray(4))
        lru["a"] // touch a
        lru.put("c", ByteArray(4))
        assertFalse("b" in lru)
        assertTrue("a" in lru && "c" in lru)
        assertEquals(8, lru.totalBytes)
        // A single entry larger than the cap is still kept.
        lru.put("big", ByteArray(20))
        assertEquals(listOf(true), listOf("big" in lru))
        assertEquals(1, lru.size)
    }

    private fun bigCard(fake: FakeCamera, n: Int) = repeat(n) { i ->
        fake.card.add(FakeObject.jpeg("DSC_%04d.JPG".format(i + 1), FakeObject.date(i * 10)))
    }

    @Test
    fun `tiles appear before any details are read, then fill in`() = runBlocking<Unit> {
        val fake = link.plug()
        bigCard(fake, 10)
        fake.objectInfoDelayMs = 100
        val repo = CameraRepository(link, testCameraConfig, scope)
        val lib = PhotoLibrary(repo, running, scope)
        val first = withTimeout(5_000) { lib.state.filterIsInstance<LibraryState.Ready>().first() }
        // The folder and ten files, all placeholders, newest first.
        assertTrue(first.pending >= 10, "$first")
        assertTrue(first.photos.all { !it.loaded })
        assertTrue(fake.count(Ptp.OC_GET_OBJECT_INFO) <= 1)
        val done = lib.ready(10)
        assertEquals((10 downTo 1).map { "DSC_%04d.JPG".format(it) }, done.photos.map { it.filename })
    }

    @Test
    fun `visible tiles are read first`() = runBlocking<Unit> {
        val fake = link.plug()
        bigCard(fake, 12)
        fake.objectInfoDelayMs = 80
        val repo = CameraRepository(link, testCameraConfig, scope)
        val lib = PhotoLibrary(repo, running, scope)
        val first = withTimeout(5_000) { lib.state.filterIsInstance<LibraryState.Ready>().first() }
        // The oldest file (not the folder, which is never a photo) is read last in the default order.
        val oldest = first.photos.map { it.handle }.filter { it != dev.shashinki.ptp.nikon.fake.FakeCard.FOLDER }.min()
        lib.prioritize(listOf(oldest))
        val seen = withTimeout(5_000) {
            lib.state.filterIsInstance<LibraryState.Ready>().first { s -> s.photos.any { it.handle == oldest && it.loaded } }
        }
        assertTrue(seen.pending >= 6, "the oldest tile was read early: ${seen.pending} still pending")
    }

    @Test
    fun `a refresh reads details only for new files`() = runBlocking<Unit> {
        val (fake, _, lib) = setup()
        lib.ready(3)
        val infos = fake.count(Ptp.OC_GET_OBJECT_INFO)
        lib.refresh()
        lib.ready(3)
        assertEquals(infos, fake.count(Ptp.OC_GET_OBJECT_INFO))
        fake.card.add(FakeObject.jpeg("DSC_0004.JPG", FakeObject.date(50)))
        lib.refresh()
        assertEquals("DSC_0004.JPG", lib.ready(4).photos.first().filename)
        assertEquals(infos + 1, fake.count(Ptp.OC_GET_OBJECT_INFO))
    }

    private fun nefLibrary(partial: Boolean = true): Triple<FakeCamera, CameraRepository, PhotoLibrary> {
        val fake = link.plug()
        fake.card.partialObjects = partial
        fake.card.add(FakeObject("DSC_5055.NEF", Ptp.OFC_UNDEFINED, dev.shashinki.develop.TestNef.build(), captureDate = FakeObject.date(5)))
        val repo = CameraRepository(link, testCameraConfig.copy(downloadChunk = 64 * 1024), scope)
        return Triple(fake, repo, PhotoLibrary(repo, running, scope))
    }

    @Test
    fun `a lone NEF downloads as its preview with the NEF's EXIF, reading only what it needs`() = runBlocking<Unit> {
        link.config = testCameraConfig.copy(downloadChunk = 64 * 1024)
        val (fake, _, lib) = nefLibrary()
        val nef = lib.ready(1).photos.single()
        assertTrue(nef.fromPreview)
        val states = lib.download(nef).toList()
        val jpeg = assertIs<DownloadState.Done>(states.last()).bytes
        // Progress covers the 300 KB preview, not the 2.3 MB file.
        assertEquals(dev.shashinki.develop.TestNef.PREVIEW_SIZE.toLong(), states.filterIsInstance<DownloadState.Progress>().last().total)
        assertTrue(fake.objectBytesSent < 450_000, "read ${fake.objectBytesSent} B")
        val exif = assertNotNull(dev.shashinki.develop.JpegMetadata.readExif(jpeg))
        assertEquals("NIKON D70", exif.model)
        assertEquals(400, exif.iso)
        assertEquals("2026:12:07 23:05:38", exif.dateTimeOriginal)
        // The pixels are the embedded preview's.
        val preview = dev.shashinki.develop.fakeJpeg(3_008, 2_000, dev.shashinki.develop.TestNef.PREVIEW_SIZE)
        assertContentEquals(preview.copyOfRange(preview.size - 1_000, preview.size), jpeg.copyOfRange(jpeg.size - 1_000, jpeg.size))
        assertTrue(lib.isDownloaded(nef))
    }

    @Test
    fun `without GetPartialObject the whole NEF is read and sliced`() = runBlocking<Unit> {
        val (fake, _, lib) = nefLibrary(partial = false)
        val nef = lib.ready(1).photos.single()
        val jpeg = assertIs<DownloadState.Done>(lib.download(nef).last()).bytes
        assertEquals("NIKON D70", dev.shashinki.develop.JpegMetadata.readExif(jpeg)?.model)
        assertEquals(dev.shashinki.develop.TestNef.build().size.toLong(), fake.objectBytesSent)
    }

    @Test
    fun `a file named NEF that isn't one fails cleanly`() = runBlocking<Unit> {
        val (_, _, lib) = setup()
        val fakeNef = lib.ready().photos.first { it.fromPreview } // pattern bytes, not a TIFF
        assertFailsWith<RawException.NotNef> { lib.download(fakeNef).toList() }
        assertFalse(lib.isDownloaded(fakeNef))
    }

    @Test
    fun `pairs and lone NEFs know their raw file, and the raw download is the whole NEF`() = runBlocking<Unit> {
        val (fake, _, lib) = setup()
        val photos = lib.ready(3).photos
        val lone = photos.first { it.fromPreview }
        val pair = photos.first { it.rawSibling }
        val plain = photos.first { !it.rawSibling && !it.fromPreview }
        assertEquals(lone.handle, lone.rawHandle)
        assertTrue(pair.rawHandle != null && pair.rawHandle != pair.handle)
        assertNull(plain.rawHandle)
        assertTrue(pair.hasRaw && lone.hasRaw && !plain.hasRaw)
        val nef = assertIs<DownloadState.Done>(lib.downloadRaw(pair).last()).bytes
        assertContentEquals(FakeObject.pattern(6_000, "DSC_0002.NEF".hashCode()), nef)
        val sent = fake.objectBytesSent
        assertIs<DownloadState.Done>(lib.downloadRaw(pair).toList().single()) // from memory
        assertEquals(sent, fake.objectBytesSent)
    }
}
