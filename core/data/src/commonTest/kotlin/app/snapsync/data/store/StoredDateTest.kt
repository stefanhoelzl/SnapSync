package app.snapsync.data.store

import app.snapsync.domain.event.OpenUntil
import app.snapsync.format.TimestampText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A date column reads as the date it spells or the text that spells none, and either is written back as it was. */
class StoredDateTest {
    private val date = OpenUntil(TimestampText.parse("2026-07-21T18:00:00Z")!!)

    @Test
    fun `a column is read and written back as it was`() {
        val read = mapOf(
            "2026-07-21T18:00:00Z" to StoredDate.Read(date),
            "not a date" to StoredDate.Unreadable("not a date"),
        )
        assertEquals(read, read.mapValues { (text, _) -> OpenUntilColumnAdapter.decode(text) })
        assertEquals(read.keys.toList(), read.values.map(OpenUntilColumnAdapter::encode))
    }

    @Test
    fun `a date that is none is no column`() {
        assertEquals(StoredDate.Read(date), StoredDate.ofIfAny(date))
        assertNull(StoredDate.ofIfAny<OpenUntil>(null))
    }
}
