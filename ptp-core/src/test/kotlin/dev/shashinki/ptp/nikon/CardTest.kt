package dev.shashinki.ptp.nikon

import dev.shashinki.ptp.Ptp
import dev.shashinki.ptp.nikon.fake.FakeCamera
import dev.shashinki.ptp.nikon.fake.FakeCard
import dev.shashinki.ptp.nikon.fake.FakeObject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val chunkConfig = testConfig.copy(downloadChunk = 1_000)

private fun card() = FakeCard(
    listOf(
        FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(10)),
        FakeObject.nef("DSC_0002.NEF", FakeObject.date(20)),
        FakeObject.jpeg("DSC_0002.JPG", FakeObject.date(20)),
        FakeObject.jpeg("DSC_0003.JPG", FakeObject.date(30), size = 4_321),
    ),
)

private fun <T> withCard(
    fake: FakeCamera = FakeCamera(card()),
    config: NikonCamera.Config = chunkConfig,
    block: suspend (NikonCamera, FakeCamera) -> T,
): T = runBlocking {
    val cam = NikonCamera.open(fake, fake.pid, config)
    try {
        block(cam, fake)
    } finally {
        cam.close()
    }
}

private suspend fun NikonCamera.readAll(obj: CardObject): ByteArray {
    val out = ByteArray(obj.size.toInt())
    download(obj.handle, obj.size).collect { it.bytes.copyInto(out, it.offset.toInt()) }
    return out
}

class CardTest {
    @Test
    fun `capabilities are resolved at open`() {
        withCard { cam, _ ->
            assertTrue(cam.canListObjects)
            assertEquals(DownloadMethod.PARTIAL, cam.downloadMethod)
        }
        withCard<Unit>(FakeCamera(card().apply { partialObjects = false })) { cam, _ ->
            assertEquals(DownloadMethod.WHOLE, cam.downloadMethod)
        }
        withCard(FakeCamera(card().apply { objectOps = false })) { cam, _ ->
            assertEquals(DownloadMethod.NONE, cam.downloadMethod)
            assertFailsWith<CardException.NotSupported> { cam.listObjects() }
        }
    }

    @Test
    fun `listing skips folders and sorts newest first`() = withCard<Unit> { cam, _ ->
        val list = cam.listObjects()
        assertEquals(listOf("DSC_0003.JPG", "DSC_0002.JPG", "DSC_0002.NEF", "DSC_0001.JPG"), list.map { it.filename })
        assertEquals(listOf(ObjectKind.JPEG, ObjectKind.JPEG, ObjectKind.RAW, ObjectKind.JPEG), list.map { it.kind })
        assertEquals(4_321L, list.first().size)
    }

    @Test
    fun `objects deleted while listing are skipped`() = withCard<Unit> { cam, f ->
        f.card.remove(FakeCard.PRELOADED_BASE) // DSC_0001
        assertEquals(3, cam.listObjects().size)
        assertFailsWith<CardException.ObjectGone> { cam.objectInfo(FakeCard.PRELOADED_BASE) }
    }

    @Test
    fun `no card`() = withCard<Unit>(FakeCamera(card()).apply { cardInserted = false }) { cam, _ ->
        assertFailsWith<CardException.NoCard> { cam.listObjects() }
    }

    @Test
    fun `no card without storage ops comes from the handle listing`() =
        withCard<Unit>(FakeCamera(card()).apply { cardInserted = false; storageOps = false }) { cam, _ ->
            assertFailsWith<CardException.NoCard> { cam.listObjects() }
        }

    @Test
    fun `thumbnails, and null when the body sends none`() {
        withCard { cam, _ ->
            val obj = cam.listObjects().first()
            assertContentEquals(FakeObject.pattern(256, obj.filename.hashCode() + 1), cam.thumbnail(obj.handle))
            assertFailsWith<CardException.ObjectGone> { cam.thumbnail(0xDEAD) }
        }
        withCard(FakeCamera(FakeCard(listOf(FakeObject.jpeg("A.JPG", FakeObject.date(1), thumb = false))))) { cam, _ ->
            assertNull(cam.thumbnail(cam.listObjects().single().handle))
        }
        withCard(FakeCamera(card().apply { thumbnails = false })) { cam, _ ->
            assertNull(cam.thumbnail(cam.listObjects().first().handle))
        }
    }

    @Test
    fun `partial download reassembles exactly with monotonic progress`() = withCard<Unit> { cam, f ->
        val obj = cam.listObjects().first() // 4 321 bytes: not a multiple of the 1 000-byte chunk
        val chunks = cam.download(obj.handle, obj.size).toList()
        assertEquals(5, chunks.size)
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 4_000L, 4_321L), chunks.map { it.received })
        assertTrue(chunks.all { it.total == 4_321L })
        assertContentEquals(FakeObject.pattern(4_321, obj.filename.hashCode()), cam.readAll(obj))
        assertEquals(10, f.count(Ptp.OC_GET_PARTIAL_OBJECT))
        assertEquals(0, f.count(Ptp.OC_GET_OBJECT))
    }

    @Test
    fun `whole download when GetPartialObject is not offered`() =
        withCard(FakeCamera(card().apply { partialObjects = false })) { cam, f ->
            val obj = cam.listObjects().first()
            val chunks = cam.download(obj.handle, obj.size).toList()
            assertEquals(1, chunks.size)
            assertEquals(obj.size, chunks.single().total)
            assertContentEquals(FakeObject.pattern(4_321, obj.filename.hashCode()), chunks.single().bytes)
            assertEquals(1, f.count(Ptp.OC_GET_OBJECT))
        }

    @Test
    fun `a missing object fails the download`() = withCard<Unit> { cam, _ ->
        assertFailsWith<CardException.ObjectGone> { cam.download(0xDEAD, 100).toList() }
    }

    @Test
    fun `cancelling a download leaves the session usable`() = withCard<Unit> { cam, f ->
        val obj = cam.listObjects().first()
        assertEquals(2, cam.download(obj.handle, obj.size).take(2).toList().size)
        assertEquals(2, f.count(Ptp.OC_GET_PARTIAL_OBJECT))
        assertEquals("f/8", cam.readExposure()[Kind.APERTURE].text)
        assertContentEquals(FakeObject.pattern(4_321, obj.filename.hashCode()), cam.readAll(obj))
    }

    @Test
    fun `a capture runs between download chunks`() = withCard<Unit> { cam, f ->
        val obj = cam.listObjects().first()
        var shot: CaptureResult? = null
        coroutineScope {
            var job: Job? = null
            cam.download(obj.handle, obj.size).collect {
                if (job == null) job = launch { shot = cam.capture() }
                yield()
            }
            job!!.join()
        }
        assertNotNull(shot).also { assertTrue(it.confirmed) }
        val log = f.opLog
        val capture = log.indexOf(Ptp.OC_INITIATE_CAPTURE)
        assertTrue(capture in log.indexOf(Ptp.OC_GET_PARTIAL_OBJECT)..log.lastIndexOf(Ptp.OC_GET_PARTIAL_OBJECT), "$log")
    }

    @Test
    fun `a capture adds a file whose handle matches the event`() = withCard<Unit> { cam, _ ->
        val before = cam.listObjects().size
        val res = cam.capture()
        val list = cam.listObjects()
        assertEquals(before + 1, list.size)
        assertEquals(res.objectHandle, list.first().handle)
        assertEquals("DSC_0005.JPG", list.first().filename)
    }

    @Test
    fun `object kinds`() {
        fun kind(name: String, format: Int) = ObjectKind.of(dev.shashinki.ptp.ObjectInfo(format = format, filename = name))
        assertEquals(ObjectKind.JPEG, kind("DSC_0001.JPG", Ptp.OFC_EXIF_JPEG))
        assertEquals(ObjectKind.JPEG, kind("dsc_0001.jpeg", Ptp.OFC_UNDEFINED))
        assertEquals(ObjectKind.RAW, kind("DSC_0001.NEF", Ptp.OFC_UNDEFINED))
        assertEquals(ObjectKind.RAW, kind("DSC_0001.NEF", 0xB002))
        assertEquals(ObjectKind.OTHER, kind("NCFL.DAT", Ptp.OFC_UNDEFINED))
    }

    @Test
    fun `object handles cost one request and include folders`() = withCard<Unit> { cam, f ->
        val handles = cam.objectHandles()
        assertEquals(5, handles.size) // the folder and four files
        assertTrue(FakeCard.FOLDER in handles)
        assertEquals(0, f.count(Ptp.OC_GET_OBJECT_INFO))
        assertEquals(1, f.count(Ptp.OC_GET_OBJECT_HANDLES))
    }

    @Test
    fun `a byte range is read in chunks without the rest of the file`() = withCard<Unit> { cam, f ->
        val obj = cam.listObjects().first() // 4 321 bytes
        val chunks = cam.downloadRange(obj.handle, 1_500, 2_200).toList()
        assertEquals(listOf(0L, 1_000L, 2_000L), chunks.map { it.offset })
        assertTrue(chunks.all { it.total == 2_200L })
        val want = FakeObject.pattern(4_321, obj.filename.hashCode()).copyOfRange(1_500, 3_700)
        assertContentEquals(want, cam.readRange(obj.handle, 1_500, 2_200))
        assertEquals(4_400L, f.objectBytesSent)
    }

    @Test
    fun `range reads need GetPartialObject`() =
        withCard<Unit>(FakeCamera(card().apply { partialObjects = false })) { cam, _ ->
            assertFailsWith<CardException.NotSupported> { cam.readRange(cam.listObjects().first().handle, 0, 10) }
        }

    @Test
    fun `a shot from the body's shutter button adds a file and an unsolicited ObjectAdded`() = withCard<Unit> { cam, f ->
        coroutineScope {
            val added = async { cam.events.first { it.code == Ptp.EC_OBJECT_ADDED } }
            yield()
            val handle = f.pressShutter()
            assertEquals(handle, added.await().params.first())
            assertTrue(handle in cam.objectHandles())
            assertEquals(1, f.shots)
            assertEquals(0, f.count(Ptp.OC_INITIATE_CAPTURE))
        }
    }
}
