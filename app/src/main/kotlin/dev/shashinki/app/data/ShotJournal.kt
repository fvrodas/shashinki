package dev.shashinki.app.data

import dev.shashinki.ptp.nikon.Exposure
import dev.shashinki.ptp.nikon.Kind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class ShotSource { SINGLE, INTERVAL }

/** One frame taken (or attempted) this app session, for the Log tab. */
data class JournalEntry(
    val id: Long,
    val source: ShotSource,
    /** Shot number within the interval run; 0 for single shots. */
    val index: Int,
    /** Wall-clock time, for display only (scheduling never uses it). */
    val atWallMs: Long,
    /** The exposure at the time, e.g. `f/8 · 1/250 · ISO 200`, or `null` if unknown. */
    val exposure: String?,
    val status: ShotStatus,
    val error: Throwable? = null,
)

/**
 * Every shot of this app session, newest first: single captures and interval shots alike.
 * Kept in memory only; nothing is downloaded from the camera, so there are no file names.
 */
@Singleton
class ShotJournal(private val wallClock: () -> Long) {
    @Inject
    constructor() : this(System::currentTimeMillis)

    private val _entries = MutableStateFlow<List<JournalEntry>>(emptyList())
    val entries: StateFlow<List<JournalEntry>> = _entries.asStateFlow()

    private val ids = AtomicLong(1)

    fun record(source: ShotSource, index: Int, status: ShotStatus, exposure: Exposure?, error: Throwable? = null) {
        val entry = JournalEntry(ids.getAndIncrement(), source, index, wallClock(), exposure?.let(::describe), status, error)
        _entries.update { (listOf(entry) + it).take(MAX_ENTRIES) }
    }

    private companion object {
        const val MAX_ENTRIES = 500

        fun describe(e: Exposure): String =
            Kind.entries.map { e[it] }.filter { it.supported }.joinToString(" · ") { it.text }
    }
}
