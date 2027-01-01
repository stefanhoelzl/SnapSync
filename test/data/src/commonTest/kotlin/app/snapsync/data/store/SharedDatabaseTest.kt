package app.snapsync.data.store

import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.Direction
import app.snapsync.format.TimestampText
import app.snapsync.mock.DatabasesMock
import app.snapsync.ports.DbResult
import app.snapsync.testids.testEventId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * `ledger.db` for a process (`docs/architecture.md`, "Data and cross-process"): opened on first use and never at
 * construction, a failed open retried by the next use, the app's legacy copy run once right after its open, and the
 * records' readiness — every record in the database, one still in its legacy home, or a database that cannot be read.
 */
class SharedDatabaseTest {

    private val device = DatabasesMock()

    @Test
    fun `building it opens nothing - the first use opens it`() {
        val shared = SharedDatabase(device.port(), NoLegacyCopy)
        assertEquals(emptyList(), device.opened)

        shared.use { it.legacyImportQueries.selectImported().executeAsList() }
        assertEquals(listOf(LEDGER_DB_NAME), device.opened)
    }

    @Test
    fun `a failed open is retried by the next use, and only a success is kept`() {
        val shared = SharedDatabase(device.port(), NoLegacyCopy)
        device.lock()
        assertIs<DbResult.Failed>(shared.execute { })

        device.lock(on = false)
        shared.use { }
        shared.use { }
        assertEquals(listOf(LEDGER_DB_NAME, LEDGER_DB_NAME), device.opened, "one failed open, one kept")
    }

    @Test
    fun `the legacy copy runs once, right after the open`() {
        val copies = mutableListOf<LedgerDatabase>()
        val shared = SharedDatabase(device.port(), RecordingCopy(copies))

        shared.use { }
        shared.use { }
        assertEquals(1, copies.size)
    }

    @Test
    fun `the records are ready once every legacy source is in the database`() {
        val shared = SharedDatabase(device.port(), NoLegacyCopy)
        assertEquals(SharedRecordsReadiness.LegacyPending, shared.readiness())

        shared.use { db -> LegacySource.entries.forEach { db.legacyImportQueries.markImported(it.key) } }
        assertEquals(SharedRecordsReadiness.Ready, shared.readiness())
    }

    @Test
    fun `a database that cannot be opened is unavailable, never pending or ready`() {
        val shared = SharedDatabase(device.port(), NoLegacyCopy)
        device.lock()
        assertIs<SharedRecordsReadiness.Unavailable>(shared.readiness())
    }

    @Test
    fun `every typed column reads back what it stored`() {
        val shared = SharedDatabase(device.port(), NoLegacyCopy)
        val event = testEventId("11111111-1111-4111-8111-111111111111")
        shared.use { db ->
            db.membershipQueries.saveMembership(
                eventId = Stored.Valid(event),
                name = "Picnic",
                minPhotoDate = StoredDate.Read(CaptureCutoff(TimestampText.parse(FROM)!!)),
                startsAt = StoredDate.Read(EventStart(TimestampText.parse(FROM)!!)),
                endsAt = StoredDate.Read(EventEnd(TimestampText.parse(UNTIL)!!)),
                maxPhotoDate = StoredDate.Read(CaptureCeiling(TimestampText.parse(UNTIL)!!)),
                deletesAt = StoredDate.Read(DeletesAt(TimestampText.parse(UNTIL)!!)),
                direction = Direction.UploadOnly,
                saveToAlbum = AlbumChoice.SaveToAlbum,
                membersActive = 2,
                membersSettled = 1,
                membersWaiting = 1,
                keyId = "k1",
                openUntil = StoredDate.Read(OpenUntil(TimestampText.parse(UNTIL)!!)),
                deleted = false,
            )
        }
        val row = shared.use { it.membershipQueries.selectMembership().executeAsOne() }
        assertEquals(Stored.Valid(event), row.eventId)
        assertEquals(StoredDate.Read(CaptureCutoff(TimestampText.parse(FROM)!!)), row.minPhotoDate)
        assertEquals(StoredDate.Read(EventStart(TimestampText.parse(FROM)!!)), row.startsAt)
        assertEquals(StoredDate.Read(EventEnd(TimestampText.parse(UNTIL)!!)), row.endsAt)
        assertEquals(StoredDate.Read(CaptureCeiling(TimestampText.parse(UNTIL)!!)), row.maxPhotoDate)
        assertEquals(StoredDate.Read(DeletesAt(TimestampText.parse(UNTIL)!!)), row.deletesAt)
        assertEquals(StoredDate.Read(OpenUntil(TimestampText.parse(UNTIL)!!)), row.openUntil)
        assertEquals(Direction.UploadOnly, row.direction)
    }

    private class RecordingCopy(private val copies: MutableList<LedgerDatabase>) : LegacyCopy {
        override fun copyInto(db: OwnedDatabase.Opened<LedgerDatabase>) = db.execute { copies += it }
    }

    private companion object {
        const val FROM = "2026-07-06T00:00:00Z"
        const val UNTIL = "2026-07-07T00:00:00Z"
    }
}
