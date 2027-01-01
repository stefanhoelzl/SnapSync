package app.snapsync.data.legacy

import app.snapsync.data.album.AlbumMap
import app.snapsync.data.membership.EventCheck
import app.snapsync.data.membership.EventCheckRecord
import app.snapsync.data.membership.MembershipRepository
import app.snapsync.data.membership.PendingLeaves
import app.snapsync.data.membership.PendingLeavesRead
import app.snapsync.data.sharing.ManifestRecord
import app.snapsync.data.sharing.RecordRead
import app.snapsync.data.store.LegacySource
import app.snapsync.data.store.NoLegacyCopy
import app.snapsync.data.store.SharedDatabase
import app.snapsync.data.store.SharedRecordsReadiness
import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.album.AlbumEntry
import app.snapsync.domain.album.AlbumFill
import app.snapsync.domain.album.EventAlbumId
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.membership.CheckedAt
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.ManifestVersion
import app.snapsync.domain.sharing.PublishedDeclaration
import app.snapsync.domain.time.Timestamp
import app.snapsync.format.EncryptionText
import app.snapsync.format.LegacyMemberCounts
import app.snapsync.format.LegacyMembership
import app.snapsync.format.TimestampText
import app.snapsync.mock.DatabasesMock
import app.snapsync.mock.inMemoryFiles
import app.snapsync.mock.inMemoryPreferences
import app.snapsync.ports.DbResult
import app.snapsync.ports.FileArea
import app.snapsync.ports.FileResult
import app.snapsync.ports.Files
import app.snapsync.testids.testEventId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The app's one-time copy of the shared records' legacy homes into the shared database (capability `photo-sharing`; a
 * shim, `PENDING_CLEANUPS.md`). An updated device holds its records in files and Preferences keys; the app's first open
 * moves each into its rows, and the extension pauses until it has. Each source is held to the same three answers: its
 * contents are copied and the old home deleted, an absent home is nothing to copy, and an unreadable one is retried —
 * its reader meanwhile answers "could not look", never "absent".
 */
class LegacyRecordsTest {

    private val databases = DatabasesMock()
    private val shared = mutableMapOf<String, ByteArray>()
    private val denied = mutableSetOf<Pair<FileArea, String>>()
    private val values = mutableMapOf<String, String>()

    /** The shared database as the APP opens it — a new process each call, so each runs the copy afresh. */
    private fun app(): SharedDatabase =
        SharedDatabase(
            databases.port(),
            LegacyRecords(inMemoryFiles(shared = shared, denied = denied), inMemoryPreferences(values)),
        )

    /** The shared database as the EXTENSION opens it: it never copies. */
    private fun extension(): SharedDatabase = SharedDatabase(databases.port(), NoLegacyCopy)

    private fun membershipOf(db: SharedDatabase) = MembershipRepository(db)

    /** The membership [db] holds, in the legacy record's shape — `null` unless it reads as joined. */
    private fun joinedIn(db: SharedDatabase): LegacyMembership? =
        (membershipOf(db).read() as? MembershipRead.Joined)?.membership?.let(::recordOf)

    /** [joined] as the legacy record that would hold it: what the copy is compared against. */
    private fun recordOf(joined: Membership): LegacyMembership = LegacyMembership(
        eventId = joined.event.id,
        name = joined.event.name.text,
        minPhotoDate = joined.share.range.from,
        startsAt = joined.event.range.start,
        endsAt = joined.event.range.end,
        maxPhotoDate = joined.share.range.until,
        deletesAt = joined.event.deletesAt,
        direction = joined.share.direction,
        saveToAlbum = joined.share.album == AlbumChoice.SaveToAlbum,
        members = joined.event.members?.let { LegacyMemberCounts(it.active, it.settled, it.waiting) },
        openUntil = joined.event.openUntil,
        deleted = joined is Membership.Deleted,
        keyId = EncryptionText.of(joined.event.encryption),
    )

    // ---- the whole copy -----------------------------------------------------------------------------------------

    @Test
    fun `a device with no legacy home is ready at the app's first open`() {
        assertEquals(SharedRecordsReadiness.Ready, app().readiness())
        assertIs<MembershipRead.NotJoined>(membershipOf(app()).read(), "nothing copied is definitively not joined")
    }

    @Test
    fun `the extension pauses until the app has copied - and reads nothing meanwhile`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)

        assertEquals(SharedRecordsReadiness.LegacyPending, extension().readiness())
        assertIs<MembershipRead.Unavailable>(membershipOf(extension()).read(), "never read as not joined")

        app().readiness()
        assertEquals(SharedRecordsReadiness.Ready, extension().readiness())
        assertEquals(JOINED, joinedIn(extension()))
    }

    @Test
    fun `a locked database is unavailable - not pending`() {
        databases.lock()
        assertIs<SharedRecordsReadiness.Unavailable>(app().readiness())
    }

    // ---- the membership -----------------------------------------------------------------------------------------

    @Test
    fun `the membership file becomes the membership row and is deleted`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)

        assertEquals(JOINED, joinedIn(app()))
        assertFalse(LegacyRecords.CONFIG_FILE_NAME in shared, "the legacy file is gone")
    }

    @Test
    fun `a membership's member counts are copied, the waiting one only when it was recorded`() {
        for (counts in listOf(LegacyMemberCounts(3, 1, waiting = 2), LegacyMemberCounts(3, 1))) {
            val legacy = JOINED.copy(members = counts)
            shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(legacy)
            val db =
                SharedDatabase(
                    DatabasesMock().port(),
                    LegacyRecords(inMemoryFiles(shared = shared), inMemoryPreferences()),
                )
            assertEquals(counts, joinedIn(db)?.members, "$counts")
        }
    }

    @Test
    fun `a membership's open-until moment is copied, or that it has none`() {
        for (openUntil in listOf(OpenUntil(TimestampText.parse("2026-08-01T18:00:00Z")!!), null)) {
            shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED.copy(openUntil = openUntil))
            val db =
                SharedDatabase(
                    DatabasesMock().port(),
                    LegacyRecords(inMemoryFiles(shared = shared), inMemoryPreferences()),
                )
            assertEquals(JOINED.copy(openUntil = openUntil), joinedIn(db), "$openUntil")
        }
    }

    @Test
    fun `a membership's album choice is copied, on or off`() {
        for (saveToAlbum in listOf(true, false)) {
            shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED.copy(saveToAlbum = saveToAlbum))
            val db =
                SharedDatabase(
                    DatabasesMock().port(),
                    LegacyRecords(inMemoryFiles(shared = shared), inMemoryPreferences()),
                )
            assertEquals(saveToAlbum, joinedIn(db)?.saveToAlbum, "saveToAlbum=$saveToAlbum")
        }
    }

    @Test
    fun `an unreadable membership file stays pending and reads as unreadable until it can be copied`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)
        denied += FileArea.SHARED to LegacyRecords.CONFIG_FILE_NAME

        val read = membershipOf(app()).read()
        assertIs<MembershipRead.Unavailable>(read, "a membership that could not be copied is never a leave")
        assertEquals(SharedRecordsReadiness.LegacyPending, app().readiness())

        denied.clear()
        assertEquals(JOINED, joinedIn(app()), "the next open copies it")
    }

    @Test
    fun `a membership file that does not decode is left in place and never read as a leave`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = """{"v":2,"payload":{"eventId":"from-a-later-build"}}""".encodeToByteArray()

        assertIs<MembershipRead.Unavailable>(membershipOf(app()).read())
        assertTrue(LegacyRecords.CONFIG_FILE_NAME in shared)
    }

    @Test
    fun `a copied source is never copied again - its leftover is deleted at the next open`() = runTest {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)
        membershipOf(app()).leave() // copied, then left
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED) // a delete the crash never made
        values[ALBUM_MAP] = "{}" // and a key the same crash left

        assertIs<MembershipRead.NotJoined>(membershipOf(app()).read(), "the mark outranks the leftover")
        assertFalse(LegacyRecords.CONFIG_FILE_NAME in shared, "the leftover file is gone")
        assertTrue(values.isEmpty(), "the leftover key is gone")
    }

    @Test
    fun `a membership file that is not text stays pending`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = byteArrayOf(0xC3.toByte(), 0x28)

        assertIs<MembershipRead.Unavailable>(membershipOf(app()).read())
        assertTrue(LegacyRecords.CONFIG_FILE_NAME in shared)
    }

    @Test
    fun `a copied file that cannot be deleted is still copied - its mark outranks it`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)
        val keeping = object : Files by inMemoryFiles(shared = shared) {
            override fun delete(area: FileArea, path: String): FileResult<Unit> = FileResult.Failed("busy")
        }
        val db = SharedDatabase(databases.port(), LegacyRecords(keeping, inMemoryPreferences(values)))

        assertEquals(JOINED, joinedIn(db))
        assertTrue(LegacyRecords.CONFIG_FILE_NAME in shared, "left behind, for a later open to delete")
    }

    // ---- the manifest record ------------------------------------------------------------------------------------

    @Test
    fun `the manifest record keeps its event - version - json`() {
        val json = """{"deviceId":"D","assets":[],"version":7}"""
        shared[MANIFEST_FILE] = "${testEventId("E").value} $json".encodeToByteArray()

        val held = assertIs<RecordRead.Held>(ManifestRecord(app()).read(testEventId("E")))
        assertEquals(ManifestVersion(7), held.version)
        assertEquals(json, held.body)
        assertEquals(PublishedDeclaration.SHARING, held.declaration, "the builds that kept the file never settled")
        assertEquals(0, held.assets)
        assertFalse(MANIFEST_FILE in shared)
    }

    @Test
    fun `legacy records that name no event are dropped and the rest are copied`() = runTest {
        shared[MANIFEST_FILE] = "E1 {\"deviceId\":\"D\",\"assets\":[],\"version\":7}".encodeToByteArray()
        shared[LEAVES_FILE] = "E1\n${testEventId("F").value} received\n".encodeToByteArray()
        values[ALBUM_MAP] = """{"E1":"album-1","${testEventId("E2").value}":"album-2"}"""

        assertEquals(
            RecordRead.None,
            ManifestRecord(app()).read(testEventId("E")),
            "the manifest record named no event",
        )
        assertEquals(
            PendingLeavesRead.Ok(setOf(testEventId("F"))),
            PendingLeaves(app()).outstanding(),
            "only the line naming an event is a leave",
        )
        assertEquals(
            AlbumEntry.Mapped(EventAlbumId("album-2"), AlbumFill.NotYetFilled),
            AlbumMap(app()).entry(testEventId("E2")),
            "only the key naming an event is an album",
        )
        assertEquals(SharedRecordsReadiness.Ready, app().readiness())
    }

    @Test
    fun `a manifest record that does not parse is dropped - one republish`() {
        shared[MANIFEST_FILE] = "${testEventId("E").value} not-json".encodeToByteArray()

        assertEquals(RecordRead.None, ManifestRecord(app()).read(testEventId("E")))
        assertEquals(SharedRecordsReadiness.Ready, app().readiness())
    }

    @Test
    fun `a manifest record with no version is dropped`() {
        shared[MANIFEST_FILE] = "${testEventId("E").value} {\"deviceId\":\"D\"}".encodeToByteArray()

        assertEquals(RecordRead.None, ManifestRecord(app()).read(testEventId("E")))
    }

    @Test
    fun `an unreadable manifest record stays pending`() {
        shared[MANIFEST_FILE] = "${testEventId("E").value} {}".encodeToByteArray()
        denied += FileArea.SHARED to MANIFEST_FILE

        assertEquals(SharedRecordsReadiness.LegacyPending, app().readiness())
    }

    // ---- the pending leaves -------------------------------------------------------------------------------------

    @Test
    fun `every pending leave is copied, a received marker read and dropped`() {
        shared[LEAVES_FILE] = "${testEventId("E").value}\n${testEventId("F").value} received\n".encodeToByteArray()

        assertEquals(
            PendingLeavesRead.Ok(setOf(testEventId("E"), testEventId("F"))),
            PendingLeaves(app()).outstanding(),
            "every leave owed",
        )
        assertFalse(LEAVES_FILE in shared)
    }

    // ---- the event albums ---------------------------------------------------------------------------------------

    @Test
    fun `the album map and its filled marks become one row per event and the keys go`() {
        values[ALBUM_MAP] = """{"${testEventId("E1").value}":"album-1","${testEventId("E2").value}":"album-2"}"""
        values[ALBUM_FILLED] = """["${testEventId("E2").value}"]"""

        val albums = AlbumMap(app())

        val first = AlbumEntry.Mapped(EventAlbumId("album-1"), AlbumFill.NotYetFilled)
        assertEquals(first, albums.entry(testEventId("E1")))
        assertEquals(AlbumEntry.Mapped(EventAlbumId("album-2"), AlbumFill.Filled), albums.entry(testEventId("E2")))
        assertTrue(values.isEmpty(), "both keys are gone")
    }

    @Test
    fun `album keys that do not decode copy no album`() {
        values[ALBUM_MAP] = "not json"
        values[ALBUM_FILLED] = "not json"

        assertEquals(AlbumEntry.None, AlbumMap(app()).entry(testEventId("E1")))
        assertTrue(values.isEmpty())
    }

    @Test
    fun `unreadable keys stay pending - the albums and the joined event's check times alike`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)
        values[ALBUM_MAP] = """{"${testEventId("E1").value}":"album-1"}"""
        val locked = object : app.snapsync.ports.Preferences by inMemoryPreferences(values) {
            override fun get(key: String) = app.snapsync.ports.PrefRead.Unavailable("locked")
        }
        val db = SharedDatabase(databases.port(), LegacyRecords(inMemoryFiles(shared = shared), locked))

        assertEquals(SharedRecordsReadiness.LegacyPending, db.readiness())
        assertEquals(mapOf(ALBUM_MAP to """{"${testEventId("E1").value}":"album-1"}"""), values, "left in place")
        val imported = assertIs<DbResult.Ok<List<String>>>(
            db.execute { it.legacyImportQueries.selectImported().executeAsList() },
        ).value
        assertFalse(LegacySource.CHECKS.key in imported, "the check times wait too")
    }

    // ---- the check times ----------------------------------------------------------------------------------------

    @Test
    fun `a check time never recorded stays never asked`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)
        val asked = NOW - 10.minutes
        values["app.snapsync.check.photos.${JOINED.eventId}"] = asked.toEpochMilliseconds().toString()

        val checks = EventCheckRecord(app())

        assertEquals(CheckedAt.At(Timestamp.of(asked)), checks.last(EventCheck.PHOTOS, JOINED.eventId))
        assertEquals(CheckedAt.Never, checks.last(EventCheck.STATE, JOINED.eventId))
    }

    @Test
    fun `the joined event's check times are copied and its keys go`() {
        shared[LegacyRecords.CONFIG_FILE_NAME] = LegacyFiles.config(JOINED)
        val asked = NOW - 10.minutes
        values["app.snapsync.check.photos.${JOINED.eventId}"] = asked.toEpochMilliseconds().toString()
        values["app.snapsync.check.close.${JOINED.eventId}"] = "yesterday" // garbled: not copied, so due

        val checks = EventCheckRecord(app())

        assertEquals(
            CheckedAt.At(Timestamp.of(asked)),
            checks.last(EventCheck.PHOTOS, JOINED.eventId),
            "asked ten minutes ago",
        )
        assertEquals(CheckedAt.Never, checks.last(EventCheck.STATE, JOINED.eventId), "garbled: never asked")
        assertTrue(values.isEmpty())
    }

    private companion object {
        const val MANIFEST_FILE = "device-manifest/last-uploaded.json"
        const val LEAVES_FILE = "membership/pending-leaves.txt"
        const val ALBUM_MAP = "app.snapsync.album.map"
        const val ALBUM_FILLED = "app.snapsync.album.filled"

        val NOW: Instant = Instant.parse("2026-06-15T12:00:00Z")

        val JOINED = LegacyMembership(
            eventId = testEventId("E-joined"),
            name = "Anna's Birthday",
            minPhotoDate = CaptureCutoff(TimestampText.parse("2026-06-10T00:00:00Z")!!),
            maxPhotoDate = CaptureCeiling(TimestampText.parse("2026-06-20T00:00:00Z")!!),
            endsAt = EventEnd(TimestampText.parse("2026-06-20T00:00:00Z")!!),
            deletesAt = DeletesAt(TimestampText.parse("2026-07-20T00:00:00Z")!!),
        )
    }
}
