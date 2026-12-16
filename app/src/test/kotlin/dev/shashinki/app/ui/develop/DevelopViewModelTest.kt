package dev.shashinki.app.ui.develop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.shashinki.app.data.CameraRepository
import dev.shashinki.app.data.FakeCameraLink
import dev.shashinki.app.data.develop.CardPhoto
import dev.shashinki.app.data.develop.DateStamp
import dev.shashinki.app.data.develop.Stamp
import dev.shashinki.app.data.develop.StampFormat
import dev.shashinki.app.data.develop.StampPosition
import dev.shashinki.app.data.develop.ExportException
import dev.shashinki.app.data.develop.Exported
import dev.shashinki.app.data.develop.ImageDecoder
import dev.shashinki.app.data.develop.PhotoExporter
import dev.shashinki.app.data.develop.ImportProblem
import dev.shashinki.app.data.develop.ImportSkip
import dev.shashinki.app.data.develop.ImportSource
import dev.shashinki.app.data.develop.ImportSummary
import dev.shashinki.app.data.develop.LutEntry
import dev.shashinki.app.data.develop.LutStore
import dev.shashinki.app.data.develop.PixelImage
import dev.shashinki.develop.FilmLook
import dev.shashinki.develop.Lut
import dev.shashinki.app.data.develop.LibraryState
import dev.shashinki.app.data.develop.PhotoLibrary
import dev.shashinki.app.data.testCameraConfig
import dev.shashinki.ptp.nikon.ObjectKind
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

/** Android can't decode on the JVM: "decoding" gives a grey 300×200 image, and images are counted, not drawn. */
private class FakeDecoder : ImageDecoder {
    val rendered = java.util.Collections.synchronizedList(mutableListOf<PixelImage>())
    override suspend fun thumbnail(bytes: ByteArray, orientation: Int): ImageBitmap? = null
    override suspend fun preview(bytes: ByteArray, maxEdge: Int, orientation: Int): ImageBitmap? = null
    override suspend fun pixels(bytes: ByteArray, maxEdge: Int, orientation: Int): PixelImage =
        PixelImage(300, 200, IntArray(300 * 200) { 0xFF808080.toInt() })
    override fun image(pixels: PixelImage): ImageBitmap? {
        rendered += pixels
        return null
    }
}

/** Settings in memory. */
internal class FakeSettingsStore(method: dev.shashinki.app.data.DevelopMethod = dev.shashinki.app.data.DevelopMethod.PREVIEW) : dev.shashinki.app.data.SettingsStore {
    override val settings = MutableStateFlow(dev.shashinki.app.data.Settings(developMethod = method))
    override suspend fun setKeepScreenOn(on: Boolean) = Unit
    override suspend fun setVibrateOnShot(on: Boolean) = Unit
    override suspend fun saveLastPlan(plan: dev.shashinki.app.data.PlanFields) = Unit
    override suspend fun setDevelopMethod(method: dev.shashinki.app.data.DevelopMethod) {
        settings.value = settings.value.copy(developMethod = method)
    }
    override suspend fun setDateStamp(stamp: dev.shashinki.app.data.develop.DateStamp) {
        settings.value = settings.value.copy(dateStamp = stamp)
    }
    override suspend fun setOpenAfterShot(value: dev.shashinki.app.data.OpenAfterShot) {
        settings.value = settings.value.copy(openAfterShot = value)
    }
}

/** Records exports instead of writing to the gallery. */
internal class FakeExporter : PhotoExporter {
    val calls = java.util.Collections.synchronizedList(mutableListOf<Triple<String, String, Float>>())
    /** Whether each export had a LUT. */
    val hadLut = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
    val rawCalls = java.util.Collections.synchronizedList(mutableListOf<dev.shashinki.develop.RawSettings>())
    var fail: Exception? = null
    /** When set, exports wait for it, so tests can act while one runs. */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** The stamp each export carried. */
    val stamps = java.util.Collections.synchronizedList(mutableListOf<dev.shashinki.app.data.develop.Stamp?>())
    override suspend fun exportRaw(
        decoded: dev.shashinki.develop.DecodedNef,
        raw: dev.shashinki.develop.RawSettings,
        exif: ByteArray?,
        filename: String,
        lut: Lut?,
        lutName: String,
        strength: Float,
        stamp: dev.shashinki.app.data.develop.Stamp?,
        onProgress: (Float) -> Unit,
    ): Exported {
        rawCalls += raw
        stamps += stamp
        return Exported("content://media/2", "raw.jpg")
    }
    override suspend fun export(
        original: ByteArray,
        filename: String,
        lut: Lut?,
        lutName: String,
        strength: Float,
        stamp: dev.shashinki.app.data.develop.Stamp?,
        onProgress: (Float) -> Unit,
    ): Exported {
        stamps += stamp
        onProgress(0.5f)
        gate?.await()
        fail?.let { throw it }
        calls += Triple(filename, lutName, strength)
        hadLut += lut != null
        return Exported("content://media/1", "x.jpg")
    }
}

/** An in-memory LUT library with the film looks and one import. */
internal class FakeLutStore : LutStore {
    private val imported = LutEntry("mine", "Mine", builtIn = false, size = 2)
    private val invert = Lut.Lut3D.generate(2) { r, g, b, out -> out[0] = 1 - r; out[1] = 1 - g; out[2] = 1 - b }
    override val luts = MutableStateFlow(FilmLook.entries.map { LutEntry(it.id, it.title, true, 33) } + imported)
    val imports = mutableListOf<List<ImportSource>>()
    override suspend fun import(sources: List<ImportSource>): ImportSummary {
        imports += sources
        return ImportSummary(emptyList(), sources.map { ImportSkip(it.name, ImportProblem.NotCube) })
    }
    override suspend fun delete(id: String): Boolean {
        if (id != imported.id) return false
        luts.value = luts.value.filterNot { it.id == id }
        return true
    }
    override suspend fun load(id: String): Lut? = FilmLook.byId(id)?.lut ?: invert.takeIf { id == imported.id && luts.value.any { it.id == id } }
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
    private val decoder = FakeDecoder()
    private val luts = FakeLutStore()
    private val exporter = FakeExporter()
    private val settings = FakeSettingsStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        link.plug().card.apply {
            add(FakeObject.jpeg("DSC_0001.JPG", FakeObject.date(10), size = 5_000))
            add(FakeObject.nef("DSC_0002.NEF", FakeObject.date(20)))
        }
        repo = CameraRepository(link, testCameraConfig, scope)
        library = PhotoLibrary(repo, running, scope)
        vm = DevelopViewModel(library, decoder, luts, exporter, scope, settings, SavedStateHandle())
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

    private suspend fun photos() =
        (await { (it.library as? LibraryState.Ready)?.pending == 0 }.library as LibraryState.Ready).photos

    @Test
    fun `selecting a JPEG downloads it and opens the picker`() = runBlocking<Unit> {
        val jpeg = photos().first { it.kind == ObjectKind.JPEG }
        vm.select(jpeg)
        val s = await { it.step == DevelopStep.PICKER }
        assertEquals(jpeg, s.photo)
        assertNull(s.downloading)
        assertEquals(5_000, vm.original?.size)
        assertEquals(jpeg.key, library.editingKey)
    }

    @Test
    fun `a file named NEF that isn't a NEF reports an error`() = runBlocking<Unit> {
        val raw = photos().first { it.fromPreview } // pattern bytes in the fake card
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.select(raw)
        assertIs<dev.shashinki.app.data.develop.RawException.NotNef>(assertIs<DevelopMessage.Failed>(message.await()).error)
        assertEquals(DevelopStep.LIBRARY, vm.state.value.step)
    }

    @Test
    fun `a real NEF opens in the picker from its preview`() = runBlocking<Unit> {
        link.cameras.getValue("d70").card.add(
            FakeObject("DSC_5055.NEF", dev.shashinki.ptp.Ptp.OFC_UNDEFINED, dev.shashinki.develop.TestNef.build(), captureDate = FakeObject.date(99)),
        )
        library.refresh()
        val nef = withTimeout(5_000) {
            vm.state.first { s -> (s.library as? LibraryState.Ready)?.let { r -> r.pending == 0 && r.photos.any { it.filename == "DSC_5055.NEF" } } == true }
        }.let { (it.library as LibraryState.Ready).photos.first { p -> p.filename == "DSC_5055.NEF" } }
        vm.select(nef)
        val s = await { it.step == DevelopStep.PICKER }
        assertEquals(nef, s.photo)
        assertEquals("NIKON D70", s.exif?.model)
    }

    @Test
    fun `back closes the photo and frees the original`() = runBlocking<Unit> {
        vm.select(photos().first { it.kind == ObjectKind.JPEG })
        await { it.step == DevelopStep.PICKER }
        assertTrue(vm.back())
        val s = await { it.step == DevelopStep.LIBRARY }
        assertNull(s.photo)
        assertNull(vm.original)
        assertNull(library.editingKey)
        assertFalse(vm.back())
    }

    @Test
    fun `a new shot opens in the picker, and back from there leaves the Dark Room`() = runBlocking<Unit> {
        photos()
        val handle = repo.capture().objectHandle!!
        vm.openCaptured(handle)
        val s = await { it.step == DevelopStep.PICKER }
        assertEquals(handle, s.photo?.handle)
        assertTrue(s.fromShot)
        // Choosing a look and coming back keeps the flag; Back from the picker clears it.
        vm.chooseLut(s.luts.first { it.name == "Silver 400" })
        await { it.step == DevelopStep.EDITOR }
        vm.back()
        assertTrue(await { it.step == DevelopStep.PICKER }.fromShot)
        vm.back()
        assertFalse(await { it.step == DevelopStep.LIBRARY }.fromShot)
    }

    @Test
    fun `a new shot replaces the photo being developed, which isn't flagged as a shot`() = runBlocking<Unit> {
        openPhoto()
        assertFalse(vm.state.value.fromShot)
        vm.chooseLut(vm.state.value.luts.first { it.name == "Silver 400" })
        await { it.step == DevelopStep.EDITOR }
        val handle = repo.capture().objectHandle!!
        vm.openCaptured(handle)
        val s = await { it.step == DevelopStep.PICKER && it.photo?.handle == handle }
        assertNull(s.lut)
    }

    @Test
    fun `a new shot during an export is only offered`() = runBlocking<Unit> {
        openPhoto()
        vm.chooseLut(vm.state.value.luts.first { it.name == "Silver 400" })
        await { it.step == DevelopStep.EDITOR }
        exporter.gate = kotlinx.coroutines.CompletableDeferred()
        vm.export()
        await { it.exporting != null }
        val handle = repo.capture().objectHandle!!
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.openCaptured(handle)
        assertEquals(DevelopMessage.NewShot(handle), message.await())
        assertEquals("DSC_0001.JPG", vm.state.value.photo?.filename)
        assertEquals(DevelopStep.EDITOR, vm.state.value.step)
        exporter.gate!!.complete(Unit)
    }

    @Test
    fun `the latest of several shots wins`() = runBlocking<Unit> {
        photos()
        val first = repo.capture().objectHandle!!
        val second = repo.capture().objectHandle!!
        vm.openCaptured(first)
        vm.openCaptured(second)
        assertEquals(second, await { it.step == DevelopStep.PICKER }.photo?.handle)
    }

    @Test
    fun `a download can be cancelled`() = runBlocking<Unit> {
        // One-byte chunks make the download slow enough to cancel mid-way.
        link.config = testCameraConfig.copy(downloadChunk = 1)
        repo.disconnect()
        repo.retry()
        val jpeg = photos().first { it.kind == ObjectKind.JPEG }
        vm.select(jpeg)
        await { it.downloading != null && it.downloading!!.fraction > 0f }
        vm.cancelDownload()
        val s = await { it.downloading == null }
        assertEquals(DevelopStep.LIBRARY, s.step)
        assertFalse(library.isDownloaded(jpeg))
    }

    @Test
    fun `downloads are refused during an interval run`() = runBlocking<Unit> {
        val jpeg = photos().first { it.kind == ObjectKind.JPEG }
        running.value = true
        await { it.paused }
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.select(jpeg)
        assertIs<DevelopMessage.Paused>(message.await())
        assertEquals(DevelopStep.LIBRARY, vm.state.value.step)
    }

    @Test
    fun `disconnecting returns to the grid`() = runBlocking<Unit> {
        vm.select(photos().first { it.kind == ObjectKind.JPEG })
        await { it.step == DevelopStep.PICKER }
        repo.disconnect()
        val s = await { it.step == DevelopStep.LIBRARY && it.library == LibraryState.Idle }
        assertNull(s.photo)
        assertNull(vm.original)
    }

    @Test
    fun `a saved selection reopens after process death`() = runBlocking<Unit> {
        val jpeg = photos().first { it.kind == ObjectKind.JPEG }
        vm.select(jpeg)
        await { it.step == DevelopStep.PICKER }
        val saved = SavedStateHandle(mapOf("develop.photo" to jpeg.key))
        val restored = DevelopViewModel(library, decoder, luts, exporter, scope, settings, saved)
        try {
            val s = withTimeout(5_000) { restored.state.first { it.step == DevelopStep.PICKER } }
            assertEquals(jpeg, s.photo)
            assertNotNull(restored.original)
        } finally {
            restored.viewModelScope.cancel()
        }
    }

    private suspend fun openPhoto() {
        vm.select(photos().first { it.kind == ObjectKind.JPEG })
        await { it.step == DevelopStep.PICKER }
    }

    @Test
    fun `the picker lists the film looks and imports and renders previews at picker size`() = runBlocking<Unit> {
        openPhoto()
        assertEquals(FilmLook.entries.map { it.title } + "Mine", vm.state.value.luts.map { it.name })
        val base = assertNotNull(vm.base)
        assertEquals(300 to 200, base.width to base.height)
        decoder.rendered.clear()
        vm.lutPreview(vm.state.value.luts.first())
        val rendered = decoder.rendered.single()
        assertEquals(256 to 170, rendered.width to rendered.height)
        // Golden 200 lifts mid-grey slightly and warms it: not the input any more.
        assertTrue(rendered.pixels[0] != 0xFF808080.toInt())
    }

    @Test
    fun `choosing a LUT opens the editor, and back returns to the picker`() = runBlocking<Unit> {
        openPhoto()
        val mono = vm.state.value.luts.first { it.name == "Silver 400" }
        vm.chooseLut(mono)
        val s = await { it.step == DevelopStep.EDITOR }
        assertEquals(mono, s.lut)
        assertTrue(vm.back())
        assertEquals(DevelopStep.PICKER, await { it.step == DevelopStep.PICKER }.step)
    }

    @Test
    fun `deleting the chosen LUT returns to the picker`() = runBlocking<Unit> {
        openPhoto()
        val mine = vm.state.value.luts.first { !it.builtIn }
        vm.chooseLut(mine)
        await { it.step == DevelopStep.EDITOR }
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.deleteLut(mine)
        assertEquals(DevelopMessage.Deleted("Mine"), message.await())
        val s = await { it.step == DevelopStep.PICKER && it.luts.none { l -> l.id == "mine" } }
        assertNull(s.lut)
    }

    @Test
    fun `imports report their summary`() = runBlocking<Unit> {
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.import(listOf(ImportSource("a.txt") { null }))
        val summary = assertIs<DevelopMessage.Imported>(message.await()).summary
        assertEquals(ImportProblem.NotCube, summary.skipped.single().problem)
    }

    @Test
    fun `the editor renders the graded preview once and the slider only sets the strength`() = runBlocking<Unit> {
        openPhoto()
        decoder.rendered.clear()
        vm.chooseLut(vm.state.value.luts.first { it.name == "Emerald 400" })
        await { it.step == DevelopStep.EDITOR }
        withTimeout(5_000) { while (decoder.rendered.isEmpty()) kotlinx.coroutines.delay(10) }
        // One render at editor size (the decoder's 300×200 stand-in for 1280 px).
        assertEquals(listOf(300 to 200), decoder.rendered.map { it.width to it.height })
        assertEquals(1f, vm.state.value.strength)
        vm.setStrength(0.7f)
        vm.setStrength(1.4f)
        vm.setStrength(-1f)
        vm.setStrength(0.35f)
        assertEquals(0.35f, await { it.strength == 0.35f }.strength)
        assertEquals(1, decoder.rendered.size)
    }

    @Test
    fun `the look and strength come back after process death`() = runBlocking<Unit> {
        val jpeg = photos().first { it.kind == ObjectKind.JPEG }
        val saved = SavedStateHandle(mapOf("develop.photo" to jpeg.key, "develop.lut" to FilmLook.SILVER_400.id, "develop.strength" to 0.4f))
        val restored = DevelopViewModel(library, decoder, luts, exporter, scope, settings, saved)
        try {
            val s = withTimeout(5_000) { restored.state.first { it.step == DevelopStep.EDITOR } }
            assertEquals("Silver 400", s.lut?.name)
            assertEquals(0.4f, s.strength)
        } finally {
            restored.viewModelScope.cancel()
        }
    }

    @Test
    fun `export sends the original with the look and strength, and reports the result`() = runBlocking<Unit> {
        openPhoto()
        vm.chooseLut(vm.state.value.luts.first { it.name == "Cine 800T" })
        await { it.step == DevelopStep.EDITOR }
        vm.setStrength(0.6f)
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.export()
        assertIs<DevelopMessage.Exported>(message.await())
        assertEquals(listOf(Triple("DSC_0001.JPG", "Cine 800T", 0.6f)), exporter.calls)
        assertNull(await { it.exporting == null }.exporting)
    }

    @Test
    fun `Original opens the editor on the photo as it is and exports it without a LUT`() = runBlocking<Unit> {
        openPhoto()
        vm.chooseLut(LutEntry.ORIGINAL)
        val s = await { it.step == DevelopStep.EDITOR }
        assertTrue(s.lut?.isOriginal == true)
        assertNull(s.graded) // nothing to render: the editor shows the preview as is
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.export()
        assertIs<DevelopMessage.Exported>(message.await())
        assertEquals(listOf(Triple("DSC_0001.JPG", "Original", 1f)), exporter.calls)
        assertEquals(listOf(false), exporter.hadLut)
    }

    @Test
    fun `Original survives process death`() = runBlocking<Unit> {
        val jpeg = photos().first { it.kind == ObjectKind.JPEG }
        val saved = SavedStateHandle(mapOf("develop.photo" to jpeg.key, "develop.lut" to LutEntry.ORIGINAL_ID))
        val restored = DevelopViewModel(library, decoder, luts, exporter, scope, settings, saved)
        try {
            val s = withTimeout(5_000) { restored.state.first { it.step == DevelopStep.EDITOR } }
            assertTrue(s.lut?.isOriginal == true)
        } finally {
            restored.viewModelScope.cancel()
        }
    }

    @Test
    fun `with the date stamp on, the editor shows it and the export prints it`() = runBlocking<Unit> {
        openPhoto()
        vm.chooseLut(LutEntry.ORIGINAL)
        assertNull(await { it.step == DevelopStep.EDITOR }.stamp)
        val on = DateStamp(enabled = true, position = StampPosition.TOP_LEFT, format = StampFormat.DMY_TIME)
        settings.setDateStamp(on)
        val stamp = assertNotNull(await { it.stamp != null }.stamp)
        assertEquals(StampPosition.TOP_LEFT, stamp.position)
        assertTrue(Regex("\\d\\d \\p{Lu}+ \\d{4} \\d\\d:\\d\\d").matches(stamp.text), stamp.text)
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.export()
        assertIs<DevelopMessage.Exported>(message.await())
        assertEquals(listOf<Stamp?>(stamp), exporter.stamps)
    }

    @Test
    fun `the stamp reads the EXIF date first, then the card's`() {
        val setting = DateStamp(enabled = true, format = StampFormat.YMD_TIME)
        fun photo(date: String) = CardPhoto(1, "DSC_0001.JPG", date, 3008, 2000, 1000, ObjectKind.JPEG)
        val exif = dev.shashinki.develop.ExifData(dateTimeOriginal = "2026:12:12 18:30:05")
        assertEquals("2026 DEC 12 18:30", DevelopViewModel.stamp(setting, photo("20261215T143005"), exif)?.text)
        assertEquals("2026 DEC 15 14:30", DevelopViewModel.stamp(setting, photo("20261215T143005"), null)?.text)
        assertNull(DevelopViewModel.stamp(setting.copy(enabled = false), photo("20261215T143005"), exif))
        assertNull(DevelopViewModel.stamp(setting, photo(""), null))
    }

    @Test
    fun `formats name the month in the phone's language and keep ASCII digits`() {
        val t = java.time.LocalDateTime.of(2026, 12, 15, 14, 30)
        val us = java.util.Locale.US
        assertEquals("15 DEC 2026 14:30", StampFormat.DMY_TIME.format(t, us))
        assertEquals("DEC 15 2026 14:30", StampFormat.MDY_TIME.format(t, us))
        assertEquals("2026 DEC 15 14:30", StampFormat.YMD_TIME.format(t, us))
        // German "Dez.": upper case, period dropped; Spanish "dic".
        assertEquals("15 DEZ 2026 14:30", StampFormat.DMY_TIME.format(t, java.util.Locale.GERMANY))
        assertEquals("15 DIC 2026 14:30", StampFormat.DMY_TIME.format(t, java.util.Locale.forLanguageTag("es-ES")))
        assertTrue(StampFormat.YMD_TIME.format(t, java.util.Locale.forLanguageTag("ar-EG")).matches(Regex("2026 .+ 15 14:30")))
    }

    @Test
    fun `formats saved by earlier versions map to the new ones`() {
        assertEquals(StampFormat.DMY_TIME, StampFormat.named("DMY"))
        assertEquals(StampFormat.MDY_TIME, StampFormat.named("MON_D_Y"))
        assertEquals(StampFormat.YMD_TIME, StampFormat.named("YMD_TIME"))
        assertNull(StampFormat.named("DAY_TIME"))
    }

    @Test
    fun `a failed export is reported`() = runBlocking<Unit> {
        openPhoto()
        vm.chooseLut(vm.state.value.luts.first())
        await { it.step == DevelopStep.EDITOR }
        exporter.fail = ExportException.NoSpace()
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.export()
        assertIs<ExportException.NoSpace>(assertIs<DevelopMessage.Failed>(message.await()).error)
    }

    private suspend fun addRawNef(name: String = "DSC_5056.NEF"): CardPhoto {
        val pixels = IntArray(64 * 48) { 0xFF8899AA.toInt() }
        link.cameras.getValue("d70").card.add(
            FakeObject(name, dev.shashinki.ptp.Ptp.OFC_UNDEFINED, dev.shashinki.develop.TestNef.withRaw(pixels, 64, 48), captureDate = FakeObject.date(98)),
        )
        library.refresh()
        return withTimeout(5_000) {
            vm.state.first { s -> (s.library as? LibraryState.Ready)?.let { r -> r.pending == 0 && r.photos.any { it.filename == name } } == true }
        }.let { (it.library as LibraryState.Ready).photos.first { p -> p.filename == name } }
    }

    @Test
    fun `with the raw method a NEF is developed from its sensor data`() = runBlocking<Unit> {
        settings.setDevelopMethod(dev.shashinki.app.data.DevelopMethod.RAW)
        val nef = addRawNef()
        decoder.rendered.clear()
        vm.select(nef)
        val s = await { it.step == DevelopStep.PICKER }
        assertEquals(dev.shashinki.develop.RawSettings(), s.raw)
        // The half-size raw render (32 × 24 for a 64 × 48 crop) became the preview.
        assertEquals(32 to 24, decoder.rendered.first().width to decoder.rendered.first().height)

        vm.chooseLut(s.luts.first())
        await { it.step == DevelopStep.EDITOR }
        val before = decoder.rendered.size
        vm.setRaw(dev.shashinki.develop.RawSettings(exposure = 1f))
        withTimeout(5_000) { while (decoder.rendered.size < before + 2) kotlinx.coroutines.delay(10) } // preview + graded
        assertEquals(1f, vm.state.value.raw?.exposure)

        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.export()
        assertIs<DevelopMessage.Exported>(message.await())
        assertEquals(listOf(dev.shashinki.develop.RawSettings(exposure = 1f)), exporter.rawCalls)
        assertTrue(exporter.calls.isEmpty())
    }

    @Test
    fun `undecodable raw data falls back to the camera preview`() = runBlocking<Unit> {
        settings.setDevelopMethod(dev.shashinki.app.data.DevelopMethod.RAW)
        link.cameras.getValue("d70").card.add(
            FakeObject("DSC_5055.NEF", dev.shashinki.ptp.Ptp.OFC_UNDEFINED, dev.shashinki.develop.TestNef.build(), captureDate = FakeObject.date(97)),
        )
        library.refresh()
        val nef = withTimeout(5_000) {
            vm.state.first { s -> (s.library as? LibraryState.Ready)?.let { r -> r.pending == 0 && r.photos.any { it.filename == "DSC_5055.NEF" } } == true }
        }.let { (it.library as LibraryState.Ready).photos.first { p -> p.filename == "DSC_5055.NEF" } }
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { vm.messages.first() } }
        vm.select(nef)
        assertIs<DevelopMessage.RawFallback>(message.await())
        val s = await { it.step == DevelopStep.PICKER }
        assertNull(s.raw)
        assertEquals("NIKON D70", s.exif?.model)
    }

    @Test
    fun `the preview method ignores raw data`() = runBlocking<Unit> {
        val nef = addRawNef()
        vm.select(nef)
        assertNull(await { it.step == DevelopStep.PICKER }.raw)
    }
}
