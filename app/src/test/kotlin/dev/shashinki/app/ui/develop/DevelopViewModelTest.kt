package dev.shashinki.app.ui.develop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.FakeCameraLink
import dev.shashinki.app.data.develop.ImageDecoder
import dev.shashinki.app.data.develop.LibraryState
import dev.shashinki.app.data.develop.PhotoLibrary
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.ptp.nikon.fake.FakeObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Decoding needs Android; these tests only follow the steps. */
private object NoDecoder : ImageDecoder {
    var previews = 0
    override suspend fun thumbnail(bytes: ByteArray): ImageBitmap? = null
    override suspend fun preview(bytes: ByteArray, maxEdge: Int, orientation: Int): ImageBitmap? {
        previews++
        return null
    }
}

@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
class DevelopViewModelTest {
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val link = FakeCameraLink().apply { config = testCameraConfig.copy(downloadChunk = 1_000) }
    private val running = MutableStateFlow(false)
    private lateinit var repo: CameraRepository
    private lateinit var library: PhotoLibrary
    private lateinit var vm: DevelopViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        link.plug().card.apply {
            add(FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(10), size = 5_000))
            add(FakeObject.nef("DSC_0002.NEF", FakeObject.date(20)))
        }
        repo = CameraRepository(link, testCameraConfig, scope)
        library = PhotoLibrary(repo, running, scope)
        vm = DevelopViewModel(library, NoDecoder, SavedStateHandle())
    }

    @After
    fun tearDown() {
        scope.cancel()
        vm.viewModelScope.cancel()
        runBlocking { kotlinx.coroutines.withContext(main) {} }
        var reset = false
        repeat(50) {
            if (!reset) {
                try {
                    Dispatchers.resetMain()
                    reset = true
                } catch (_: IllegalStateException) {
                    Thread.sleep(20)
                }
            }
        }
        main.close()
    }

    private suspend fun await(predicate: (DevelopUiState) -> Boolean) = withTimeout(5_000) { vm.state.first(predicate) }

    private suspend fun photos() = (await { it.library is LibraryState.Ready }.library as LibraryState.Ready).photos

    @Test
    fun `selecting a JPEG downloads it and opens the picker`() = runBlocking<Unit> {
        val jpeg = photos().first { it.developable }
        vm.select(jpeg)
        val s = await { it.step == DevelopStep.PICKER }
        assertEquals(jpeg, s.photo)
        assertNull(s.downloading)
        assertEquals(5_000, vm.original?.size)
        assertEquals(jpeg.key, library.editingKey)
    }

    @Test
    fun `a lone NEF is not opened`() = runBlocking<Unit> {
        val raw = photos().first { !it.developable }
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.select(raw)
        assertEquals(DevelopMessage.RawOnly, message.await())
        assertEquals(DevelopStep.LIBRARY, vm.state.value.step)
    }

    @Test
    fun `back closes the photo and frees the original`() = runBlocking<Unit> {
        vm.select(photos().first { it.developable })
        await { it.step == DevelopStep.PICKER }
        assertTrue(vm.back())
        val s = await { it.step == DevelopStep.LIBRARY }
        assertNull(s.photo)
        assertNull(vm.original)
        assertNull(library.editingKey)
        assertFalse(vm.back())
    }

    @Test
    fun `a download can be cancelled`() = runBlocking<Unit> {
        // One-byte chunks make the download slow enough to cancel mid-way.
        link.config = testCameraConfig.copy(downloadChunk = 1)
        repo.disconnect()
        repo.retry()
        val jpeg = photos().first { it.developable }
        vm.select(jpeg)
        await { it.downloading != null && it.downloading!!.fraction > 0f }
        vm.cancelDownload()
        val s = await { it.downloading == null }
        assertEquals(DevelopStep.LIBRARY, s.step)
        assertFalse(library.isDownloaded(jpeg))
    }

    @Test
    fun `downloads are refused during an interval run`() = runBlocking<Unit> {
        val jpeg = photos().first { it.developable }
        running.value = true
        await { it.paused }
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.select(jpeg)
        assertIs<DevelopMessage.Paused>(message.await())
        assertEquals(DevelopStep.LIBRARY, vm.state.value.step)
    }

    @Test
    fun `disconnecting returns to the grid`() = runBlocking<Unit> {
        vm.select(photos().first { it.developable })
        await { it.step == DevelopStep.PICKER }
        repo.disconnect()
        val s = await { it.step == DevelopStep.LIBRARY && it.library == LibraryState.Idle }
        assertNull(s.photo)
        assertNull(vm.original)
    }

    @Test
    fun `a saved selection reopens after process death`() = runBlocking<Unit> {
        val jpeg = photos().first { it.developable }
        vm.select(jpeg)
        await { it.step == DevelopStep.PICKER }
        val saved = SavedStateHandle(mapOf("develop.photo" to jpeg.key))
        val restored = DevelopViewModel(library, NoDecoder, saved)
        try {
            val s = withTimeout(5_000) { restored.state.first { it.step == DevelopStep.PICKER } }
            assertEquals(jpeg, s.photo)
            assertNotNull(restored.original)
        } finally {
            restored.viewModelScope.cancel()
        }
    }
}
