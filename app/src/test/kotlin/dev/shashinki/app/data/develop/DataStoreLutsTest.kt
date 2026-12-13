package dev.shashinki.app.data.develop

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.shashinki.develop.CubeException
import dev.shashinki.develop.FilmLook
import dev.shashinki.develop.Lut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class DataStoreLutsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun tearDown() = scope.cancel()

    private fun cube(title: String?, size: Int = 2, warm: Float = 0f) = buildString {
        title?.let { append("TITLE \"$it\"\n") }
        append("LUT_3D_SIZE $size\n")
        val s = size - 1f
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) append("${(r / s + warm).coerceAtMost(1f)} ${g / s} ${b / s}\n")
    }

    private fun source(name: String, text: String) = ImportSource(name) { text.byteInputStream() }

    @Test
    fun `built-ins come first and can't be deleted`() = runBlocking<Unit> {
        val store = DataStoreLuts(context, scope)
        val luts = store.luts.value
        assertEquals(FilmLook.entries.map { it.title }, luts.map { it.name })
        assertTrue(luts.all { it.builtIn })
        assertFalse(store.delete(FilmLook.SILVER_400.id))
        assertIs<Lut.Lut3D>(store.load(FilmLook.SILVER_400.id))
    }

    @Test
    fun `imports are validated, named, de-duplicated and persisted`() = runBlocking<Unit> {
        val store = DataStoreLuts(context, scope)
        val summary = store.import(
            listOf(
                source("Teal Orange.cube", cube("Teal & Orange", warm = 0.1f)),
                source("untitled.CUBE", cube(null, size = 3)),
                source("broken.cube", "LUT_3D_SIZE 2\n0 0 0\n"),
                source("notes.txt", "hello"),
                source("again.cube", cube("Teal & Orange", warm = 0.1f)),
                ImportSource("gone.cube") { throw IOException("revoked") },
            ),
        )
        assertEquals(listOf("Teal & Orange", "untitled"), summary.imported.map { it.name })
        assertEquals(listOf(2, 3), summary.imported.map { it.size })
        val problems = summary.skipped.associate { it.name to it.problem }
        assertIs<CubeException.WrongEntryCount>(assertIs<ImportProblem.Invalid>(problems["broken.cube"]).error)
        assertEquals(ImportProblem.NotCube, problems["notes.txt"])
        assertEquals(ImportProblem.Duplicate, problems["again.cube"])
        assertEquals(ImportProblem.Unreadable, problems["gone.cube"])

        val listed = withTimeout(5_000) { store.luts.first { it.size == FilmLook.entries.size + 2 } }
        // Imports follow the built-ins, newest first.
        assertEquals(listOf("untitled", "Teal & Orange"), listed.drop(FilmLook.entries.size).map { it.name })

        // A new store (as after a restart) reads the index and the files back.
        val reopened = DataStoreLuts(context, scope)
        val again = withTimeout(5_000) { reopened.luts.first { it.size == FilmLook.entries.size + 2 } }
        val teal = again.first { it.name == "Teal & Orange" }
        val lut = assertIs<Lut.Lut3D>(assertNotNull(reopened.load(teal.id)))
        assertEquals("Teal & Orange", lut.title)
        assertContentEquals(floatArrayOf(0.1f, 0f, 0f), lut.data.copyOfRange(0, 3))
        // A second import of the same file is still a duplicate after the restart.
        assertEquals(ImportProblem.Duplicate, reopened.import(listOf(source("x.cube", cube("Teal & Orange", warm = 0.1f)))).skipped.single().problem)
    }

    @Test
    fun `delete removes the file and the entry`() = runBlocking<Unit> {
        val store = DataStoreLuts(context, scope)
        val entry = store.import(listOf(source("Mine.cube", cube("Mine")))).imported.single()
        val file = File(File(context.filesDir, "luts"), "${entry.id}.cube")
        assertTrue(file.isFile)
        assertTrue(store.delete(entry.id))
        withTimeout(5_000) { store.luts.first { list -> list.none { it.id == entry.id } } }
        assertFalse(file.exists())
        assertNull(store.load(entry.id))
    }

    @Test
    fun `codec skips bad data`() {
        val entries = listOf(LutEntry("a", "A", builtIn = false, size = 33, hash = "h"))
        assertEquals(entries, LutIndexCodec.decode(LutIndexCodec.encode(entries)))
        assertEquals(emptyList(), LutIndexCodec.decode("nope"))
        assertEquals(emptyList(), LutIndexCodec.decode("""[{"id":"x"}]"""))
    }
}
