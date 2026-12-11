package dev.shashinki.app.data

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShotJournalTest {
    private var now = 100L
    private val journal = ShotJournal { now }

    @Test
    fun entriesAreNewestFirstWithIncreasingIds() {
        journal.record(ShotSource.SINGLE, 0, ShotStatus.OK, exposure = null)
        now = 200L
        journal.record(ShotSource.INTERVAL, 1, ShotStatus.FAILED, exposure = null, error = IllegalStateException())
        val (latest, first) = journal.entries.value
        assertEquals(ShotSource.INTERVAL, latest.source)
        assertEquals(200L, latest.atWallMs)
        assertEquals(100L, first.atWallMs)
        assertEquals(first.id + 1, latest.id)
        assertNull(first.exposure)
    }

    @Test
    fun theJournalIsBounded() {
        repeat(600) { journal.record(ShotSource.SINGLE, 0, ShotStatus.OK, exposure = null) }
        assertEquals(500, journal.entries.value.size)
        assertEquals(600L, journal.entries.value.first().id)
    }
}
