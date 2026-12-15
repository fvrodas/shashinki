package dev.shashinki.app.data.develop

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.shashinki.app.data.ApplicationScope
import dev.shashinki.develop.CubeException
import dev.shashinki.develop.CubeParser
import dev.shashinki.develop.FilmLook
import dev.shashinki.develop.Lut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** A LUT in the picker: one of the film looks, or a `.cube` the user imported. */
data class LutEntry(
    /** `film:…` for the built-ins, a UUID for imports. */
    val id: String,
    val name: String,
    val builtIn: Boolean,
    /** Grid points per axis (3D) or entries (1D). */
    val size: Int,
    /** SHA-256 of the imported file, to skip duplicates. Empty for built-ins. */
    val hash: String = "",
) {
    /** The picker's "Original" choice: no look. */
    val isOriginal: Boolean get() = id == ORIGINAL_ID

    companion object {
        const val ORIGINAL_ID = "original"

        /** No look: the photo as it is. Not in the library; [name] is for metadata, the UI shows its own label. */
        val ORIGINAL = LutEntry(ORIGINAL_ID, "Original", builtIn = true, size = 0)
    }
}

/** Why an imported file was skipped. */
sealed interface ImportProblem {
    /** Not a `.cube` file (by its extension). */
    data object NotCube : ImportProblem

    /** The file couldn't be read. */
    data object Unreadable : ImportProblem

    /** The same file was imported before. */
    data object Duplicate : ImportProblem

    /** The file isn't a valid LUT. */
    data class Invalid(val error: CubeException) : ImportProblem
}

data class ImportSkip(val name: String, val problem: ImportProblem)

/** What an import did. */
data class ImportSummary(val imported: List<LutEntry>, val skipped: List<ImportSkip>)

/** A file to import: its display name and a way to open it. */
class ImportSource(val name: String, val open: () -> InputStream?)

/**
 * The LUT library: the four film looks first, then imported `.cube` files, newest first. Imports
 * are the user's library, so unlike photo data (D44) they persist, in `filesDir/luts`.
 */
interface LutStore {
    val luts: StateFlow<List<LutEntry>>

    /** Validates and copies [sources] into the library. */
    suspend fun import(sources: List<ImportSource>): ImportSummary

    /** Deletes an imported LUT. Built-ins can't be deleted; returns `false` for them. */
    suspend fun delete(id: String): Boolean

    /** The parsed table, or `null` if it is gone. Parsed tables are kept in memory. */
    suspend fun load(id: String): Lut?
}

private val Context.lutDataStore: DataStore<Preferences> by preferencesDataStore(name = "luts")

/** [LutStore] with files in `filesDir/luts` and the index as JSON in a Preferences DataStore (as D35). */
@Singleton
class DataStoreLuts @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope scope: CoroutineScope,
) : LutStore {
    private val store = context.lutDataStore
    private val dir = File(context.filesDir, "luts")
    private val cache = LinkedHashMap<String, Lut>(8, 0.75f, true)
    private var cachedFloats = 0L

    private val builtIns = FilmLook.entries.map { LutEntry(it.id, it.title, builtIn = true, size = FilmLook.SIZE) }

    override val luts: StateFlow<List<LutEntry>> = store.data
        .map { builtIns + LutIndexCodec.decode(it[INDEX]) }
        .stateIn(scope, SharingStarted.Eagerly, builtIns)

    override suspend fun import(sources: List<ImportSource>): ImportSummary = withContext(Dispatchers.IO) {
        val imported = mutableListOf<LutEntry>()
        val skipped = mutableListOf<ImportSkip>()
        val known = luts.value.mapTo(HashSet()) { it.hash }
        for (src in sources) {
            val ext = src.name.substringAfterLast('.', "").lowercase()
            if (ext.isNotEmpty() && ext != "cube") {
                skipped += ImportSkip(src.name, ImportProblem.NotCube)
                continue
            }
            val bytes = try {
                src.open()?.use { readCapped(it) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            if (bytes == null) {
                skipped += ImportSkip(src.name, ImportProblem.Unreadable)
                continue
            }
            val lut = try {
                CubeParser.parse(bytes)
            } catch (e: CubeException) {
                skipped += ImportSkip(src.name, ImportProblem.Invalid(e))
                continue
            }
            val hash = sha256(bytes)
            if (hash in known) {
                skipped += ImportSkip(src.name, ImportProblem.Duplicate)
                continue
            }
            val id = UUID.randomUUID().toString()
            dir.mkdirs()
            val tmp = File(dir, "$id.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(fileFor(id))) {
                tmp.delete()
                skipped += ImportSkip(src.name, ImportProblem.Unreadable)
                continue
            }
            val name = lut.title?.takeIf { it.isNotBlank() } ?: src.name.substringBeforeLast('.').ifBlank { src.name }
            known += hash
            imported += LutEntry(id, name, builtIn = false, size = lut.size, hash = hash)
            remember(id, lut)
        }
        if (imported.isNotEmpty()) {
            store.edit { it[INDEX] = LutIndexCodec.encode(imported.reversed() + LutIndexCodec.decode(it[INDEX])) }
        }
        ImportSummary(imported, skipped)
    }

    override suspend fun delete(id: String): Boolean {
        if (FilmLook.byId(id) != null) return false
        store.edit { p -> p[INDEX] = LutIndexCodec.encode(LutIndexCodec.decode(p[INDEX]).filterNot { it.id == id }) }
        withContext(Dispatchers.IO) { fileFor(id).delete() }
        synchronized(cache) { cache.remove(id)?.let { cachedFloats -= floats(it) } }
        return true
    }

    override suspend fun load(id: String): Lut? {
        FilmLook.byId(id)?.let { return withContext(Dispatchers.Default) { it.lut } }
        synchronized(cache) { cache[id] }?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = fileFor(id)
            if (!file.isFile) return@withContext null
            try {
                CubeParser.parse(file.readBytes()).also { remember(id, it) }
            } catch (_: CubeException) {
                null
            } catch (_: IOException) {
                null
            }
        }
    }

    private fun remember(id: String, lut: Lut) = synchronized(cache) {
        cache.put(id, lut)?.let { cachedFloats -= floats(it) }
        cachedFloats += floats(lut)
        val it = cache.entries.iterator()
        while (cachedFloats > MAX_CACHED_FLOATS && it.hasNext()) {
            val e = it.next()
            if (e.key == id) continue
            cachedFloats -= floats(e.value)
            it.remove()
        }
    }

    private fun floats(lut: Lut) = when (lut) {
        is Lut.Lut3D -> lut.data.size.toLong()
        is Lut.Lut1D -> lut.data.size.toLong()
    }

    private fun fileFor(id: String) = File(dir, "$id.cube")

    /** Reads the whole stream, or `null` past [CubeParser.MAX_BYTES]. (`readNBytes` needs API 33.) */
    private fun readCapped(input: InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > CubeParser.MAX_BYTES) return null
        }
        return out.toByteArray()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val INDEX = stringPreferencesKey("luts_v1")

        /** About 32 MB of parsed tables (8 M floats). */
        const val MAX_CACHED_FLOATS = 8L * 1024 * 1024
    }
}

/** JSON for the imported-LUT index. Unreadable data decodes to an empty list rather than crashing. */
object LutIndexCodec {
    fun encode(entries: List<LutEntry>): String = JSONArray().apply {
        entries.forEach { e -> put(JSONObject().put("id", e.id).put("name", e.name).put("size", e.size).put("hash", e.hash)) }
    }.toString()

    fun decode(json: String?): List<LutEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val name = o.optString("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                LutEntry(id, name, builtIn = false, size = o.optInt("size"), hash = o.optString("hash"))
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }
}

/** Import sources for document [uris], named from their display names. */
fun Context.importSources(uris: List<Uri>): List<ImportSource> = uris.map { uri ->
    val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment ?: "LUT"
    ImportSource(name) { contentResolver.openInputStream(uri) }
}
