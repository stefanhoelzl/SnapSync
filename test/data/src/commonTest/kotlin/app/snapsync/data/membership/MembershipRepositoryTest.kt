@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.data.membership

import app.snapsync.data.store.LEDGER_DB_NAME
import app.snapsync.data.store.NoLegacyCopy
import app.snapsync.data.store.SharedDatabase
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.data.store.use
import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.Encryption
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventKeyId
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.MemberCounts
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.membership.ConfirmedDeletion
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.membership.MintsConfirmedDeletion
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.Direction
import app.snapsync.format.TimestampText
import app.snapsync.levers.WriteKind
import app.snapsync.mock.DatabasesMock
import app.snapsync.ports.DbOpen
import app.snapsync.ports.DbResult
import app.snapsync.testids.testEventId
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * This device's membership in the shared database: "not joined" only from a store that answered, every write after the
 * entry a compare-and-set, and a leave and a share change each one transaction.
 */
private const val START = "2026-07-14T18:00:00Z"
private const val END = "2026-07-21T18:00:00Z"

@OptIn(MintsConfirmedDeletion::class)
class MembershipRepositoryTest {

    private val device = DatabasesMock()
    private val shared = sharedOver(device)
    private val repository = MembershipRepository(shared)

    private fun deletion(id: String = EVENT) = ConfirmedDeletion(testEventId(id))

    private fun manifestVersion(): Long = shared.use { it.ledgerQueries.selectManifestVersion().executeAsOne() }

    private fun owed(): PendingLeavesRead = PendingLeaves(shared).outstanding()

    // ---- reading ----

    @Test
    fun `a store that answered with no membership is not joined, and building the store reads nothing`() {
        assertEquals(emptyList(), device.opened, "building it opened nothing")
        assertIs<MembershipRead.NotJoined>(repository.read())
        assertIs<MembershipRead.NotJoined>(repository.state.value)
    }

    @Test
    fun `following its changes reads nothing until the state is first used, then follows it`() = runTest {
        val seen = mutableListOf<MembershipRead>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.changes.collect { seen += it } }
        assertEquals(emptyList(), device.opened, "following the changes opened nothing")
        assertEquals(emptyList(), seen)

        assertIs<MembershipRead.NotJoined>(repository.state.value)
        assertIs<MembershipRead.NotJoined>(seen.single(), "the state, once used, is followed")
        repository.enter(enrolled())
        repository.reload()
        assertIs<MembershipRead.Joined>(seen.last(), "and every change after it")
    }

    @Test
    fun `a membership still in its legacy file is unavailable, never not joined`() {
        val legacy = MembershipRepository(SharedDatabase(device.port(), NoLegacyCopy))
        assertIs<MembershipRead.Unavailable>(legacy.read())
    }

    @Test
    fun `no membership is entered over one still in its legacy file`() = runTest {
        val legacy = MembershipRepository(SharedDatabase(device.port(), NoLegacyCopy))
        assertIs<EnterWrite.Failed>(legacy.enter(enrolled()))
    }

    /** Runs [statement] on the shared database, as a corrupt file would hold it. */
    private fun sql(statement: String) {
        val open = assertIs<DbOpen.Opened>(device.port().open(LEDGER_DB_NAME, LedgerDatabase.Schema, readOnly = false))
        assertIs<DbResult.Ok<*>>(open.database.execute { it.execute(null, statement, 0) })
    }

    /** The membership row as written raw, each date as [dates] give it — a row a build of the past may have left. */
    private fun stored(
        id: Stored<EventId> = Stored.Valid(testEventId(EVENT)),
        name: String = "Lake weekend",
        from: String = START,
        start: String = START,
        end: String = END,
        until: String = END,
    ) =
        shared.use {
            it.membershipQueries.saveMembership(
                eventId = id,
                name = name,
                minPhotoDate = StoredDate.Read(CaptureCutoff(TimestampText.parse(from)!!)),
                startsAt = StoredDate.Read(EventStart(TimestampText.parse(start)!!)),
                endsAt = StoredDate.Read(EventEnd(TimestampText.parse(end)!!)),
                maxPhotoDate = StoredDate.Read(CaptureCeiling(TimestampText.parse(until)!!)),
                deletesAt = StoredDate.Read(DeletesAt(TimestampText.parse("2026-08-21T18:00:00Z")!!)),
                direction = Direction.Both,
                saveToAlbum = AlbumChoice.LibraryOnly,
                membersActive = 3,
                membersSettled = 1,
                membersWaiting = null,
                keyId = "k1",
                openUntil = null,
                deleted = false,
            )
        }

    @Test
    fun `an entry and an update write every fact, a key and each count included`() {
        val counted = active().event.copy(
            encryption = Encryption.Encrypted(EventKeyId("k1")),
            members = MemberCounts(3, 1, 2),
        )
        repository.enter(enrolled(Membership.Active(counted, active().share)))
        assertEquals(counted, (repository.read() as MembershipRead.Joined).membership.event)

        for (counts in listOf(MemberCounts(4, 2), MemberCounts(5, 2, 1), null)) {
            repository.update(Membership.Active(counted, active().share), counted.copy(members = counts))
            assertEquals(counts, (repository.read() as MembershipRead.Joined).membership.event.members)
        }

        repository.leave()
        val unwaited = active().event.copy(members = MemberCounts(3, 1))
        repository.enter(enrolled(Membership.Active(unwaited, active().share)))
        assertEquals(unwaited, (repository.read() as MembershipRead.Joined).membership.event)
    }

    @Test
    fun `an entry writes how long the event stays open, or that nothing says so`() {
        for (openUntil in listOf(OpenUntil(TimestampText.parse("2026-08-01T18:00:00Z")!!), null)) {
            val entered = active().event.copy(openUntil = openUntil)
            repository.enter(enrolled(Membership.Active(entered, active().share)))
            assertEquals(entered, (repository.read() as MembershipRead.Joined).membership.event)
            repository.leave()
        }
    }

    @Test
    fun `a stored row reads whole, its key and its members included`() {
        stored()
        val event = (repository.read() as MembershipRead.Joined).membership.event
        assertEquals(Encryption.Encrypted(EventKeyId("k1")), event.encryption)
        assertEquals(MemberCounts(3, 1), event.members)
    }

    @Test
    fun `a row the domain refuses is unavailable, never guessed around`() {
        for (row in listOf<() -> Unit>(
            { stored(name = "  ") },
            { stored(name = "x".repeat(101)) },
            { stored(start = END, end = START) },
            { stored(from = END, until = START) },
            { stored(from = "2026-06-01T00:00:00Z") },
            { stored(from = "2026-07-22T00:00:00Z", until = "2026-07-23T00:00:00Z") },
        )) {
            row()
            assertIs<MembershipRead.Refused>(repository.read(), "refused, as read again it will be")
        }
    }

    @Test
    fun `a stored date that is no instant makes the row unreadable, and a join replaces it`() {
        for (column in listOf("minPhotoDate", "startsAt", "endsAt", "maxPhotoDate", "deletesAt", "openUntil")) {
            stored()
            sql("UPDATE membership SET $column = 'not a date'")
            assertIs<MembershipRead.Refused>(repository.read(), column)
        }
        assertEquals(EnterWrite.Entered(active()), repository.enter(enrolled()))
        assertEquals(MembershipRead.Joined(active()), repository.read())
    }

    // capability `join-event`, "An unknown range shares nothing": a row this build refuses holds nothing a join could lose,
    // and keeping it would leave the member unable to join any event.
    @Test
    fun `a join replaces a row the domain refuses`() {
        stored(from = "2026-07-22T00:00:00Z", until = "2026-07-23T00:00:00Z")

        assertEquals(EnterWrite.Entered(active()), repository.enter(enrolled()))
        assertEquals(MembershipRead.Joined(active()), repository.state.value)
    }

    @Test
    fun `a stored event id that spells none is unreadable, and its leave fails and owes nothing`() {
        stored(id = Stored.Empty)
        assertIs<MembershipRead.Refused>(repository.read(), "never a throw, never not joined")
        assertIs<LeaveWrite.Failed>(repository.leave())
        assertIs<MembershipRead.Refused>(repository.read(), "the row stays as it was")
        assertEquals(PendingLeavesRead.Ok(emptySet()), owed())
    }

    @Test
    fun `a locked store is unavailable, and a reload keeps the last conclusive read`() {
        repository.enter(enrolled())
        device.lock()
        assertIs<MembershipRead.Unavailable>(repository.read(), "it may read again")
        repository.reload()
        assertEquals(MembershipRead.Joined(active()), repository.state.value, "a passing failure keeps the membership")

        val fresh = MembershipRepository(sharedOver(device))
        fresh.reload()
        assertIs<MembershipRead.Unavailable>(fresh.state.value, "with nothing conclusive yet, unavailable it is")
    }

    @Test
    fun `of two reloads at once the newer read stands`() {
        val overtaking = OvertakenDatabases(device.port())
        val raced = MembershipRepository(SharedDatabase(overtaking, Copied))
        assertIs<MembershipRead.NotJoined>(raced.state.value)

        // Between the first reload's read and what it publishes: a join is written, and another reload shows it.
        overtaking.afterNextStatement = {
            raced.enter(enrolled())
            raced.reload()
        }
        raced.reload()
        assertEquals(MembershipRead.Joined(active()), raced.state.value, "never back to not joined")
    }

    @Test
    fun `a reload keeps not joined through a locked read`() {
        assertIs<MembershipRead.NotJoined>(repository.state.value)
        device.lock()
        repository.reload()
        assertIs<MembershipRead.NotJoined>(repository.state.value)
    }

    // ---- entering ----

    @Test
    fun `an entry is held, and what is held refuses another`() {
        assertEquals(EnterWrite.Entered(active()), repository.enter(enrolled()))
        assertEquals(MembershipRead.Joined(active()), repository.state.value)
        assertEquals(EnterWrite.AlreadyJoined, repository.enter(enrolled()))
        assertEquals(EnterWrite.JoinedElsewhere, repository.enter(enrolled(OTHER)))
        assertEquals(MembershipRead.Joined(active()), repository.read(), "neither wrote anything")
    }

    @Test
    fun `an entry the store cannot write fails`() {
        device.lock()
        assertIs<EnterWrite.Failed>(repository.enter(enrolled()))
    }

    // ---- the compare-and-set writes ----

    @Test
    fun `a deletion marks the active membership once`() {
        repository.enter(enrolled())
        val marked = assertIs<MarkWrite.Marked>(repository.markDeleted(active(), deletion()))
        assertEquals(Membership.Deleted(active().event, active().share), marked.deleted)
        assertEquals(MembershipRead.Joined(marked.deleted), repository.state.value, "the membership stays, deleted")
        assertEquals(MarkWrite.Superseded, repository.markDeleted(active(), deletion()))
    }

    @Test
    fun `an update folds the server's facts into the active membership only`() {
        repository.enter(enrolled())
        val renamed = active().event.copy(name = name("Lake week"))
        assertEquals(
            UpdateWrite.Updated(Membership.Active(renamed, active().share)),
            repository.update(active(), renamed),
        )
        assertEquals(renamed, (repository.read() as MembershipRead.Joined).membership.event)

        repository.markDeleted(active(), deletion())
        assertEquals(
            UpdateWrite.Superseded,
            repository.update(active(), active().event),
            "a deleted one is never updated",
        )
    }

    @Test
    fun `an entry advances the manifest version — a first join and a rejoin of the same event alike`() {
        val first = manifestVersion()
        repository.enter(enrolled())
        assertEquals(first + 1, manifestVersion(), "a first join")

        repository.leave()
        repository.enter(enrolled())
        assertEquals(first + 2, manifestVersion(), "a rejoin: the backend forgot the share's version")

        repository.enter(enrolled())
        assertEquals(first + 2, manifestVersion(), "an entry while joined enters nothing, and advances nothing")
    }

    @Test
    fun `a reconfigure replaces the share and advances the manifest version together`() {
        repository.enter(enrolled())
        val before = manifestVersion()
        val narrowed = share(direction = Direction.UploadOnly, from = "2026-07-15T00:00:00Z")
        assertEquals(
            UpdateWrite.Updated(Membership.Active(active().event, narrowed)),
            repository.reconfigure(active(), narrowed),
        )
        assertEquals(narrowed, (repository.read() as MembershipRead.Joined).membership.share)
        assertEquals(before + 1, manifestVersion())

        assertEquals(
            UpdateWrite.Superseded,
            repository.reconfigure(active(OTHER), narrowed),
            "another event's changes nothing",
        )
        assertEquals(before + 1, manifestVersion(), "and advances nothing")
    }

    @Test
    fun `a reconfigure the store refuses changes nothing at all`() {
        repository.enter(enrolled())
        val before = manifestVersion()
        device.fail(LEDGER, "manifestVersion", WriteKind.UPDATE)
        assertIs<UpdateWrite.Failed>(repository.reconfigure(active(), share(direction = Direction.UploadOnly)))
        assertEquals(
            active().share,
            (repository.read() as MembershipRead.Joined).membership.share,
            "the share rolled back",
        )
        assertEquals(before, manifestVersion())
    }

    // ---- leaving ----

    @Test
    fun `a leave ends the membership, owes the leave and forgets the checks, together`() {
        repository.enter(enrolled())
        val checks = EventCheckRecord(shared)
        checks.stamp(
            EventCheck.STATE,
            testEventId(EVENT),
            TimestampText.parse("2026-07-22T12:00:00Z")!!,
        )

        val left = assertIs<LeaveWrite.Left>(repository.leave())
        assertEquals(testEventId(EVENT), left.evidence.event)
        assertIs<MembershipRead.NotJoined>(repository.state.value)
        assertEquals(PendingLeavesRead.Ok(setOf(testEventId(EVENT))), owed())
        assertEquals(app.snapsync.domain.membership.CheckedAt.Never, checks.last(EventCheck.STATE, testEventId(EVENT)))
    }

    @Test
    fun `a leave the store refuses leaves the member fully joined and owes nothing`() {
        repository.enter(enrolled())
        device.fail(LEDGER, "pendingLeave", WriteKind.INSERT)
        assertIs<LeaveWrite.Failed>(repository.leave())
        assertEquals(MembershipRead.Joined(active()), repository.read(), "the membership rolled back")
        assertEquals(PendingLeavesRead.Ok(emptySet()), owed())
    }

    @Test
    fun `a leave with no membership held changes nothing`() {
        assertEquals(LeaveWrite.NotJoined, repository.leave())
        assertEquals(PendingLeavesRead.Ok(emptySet()), owed())
    }

    @Test
    fun `a write to a store that cannot be opened fails`() {
        repository.enter(enrolled())
        device.lock()
        assertIs<MarkWrite.Failed>(repository.markDeleted(active(), deletion()))
        assertIs<UpdateWrite.Failed>(repository.update(active(), active().event))
        assertIs<UpdateWrite.Failed>(repository.reconfigure(active(), active().share))
        assertIs<LeaveWrite.Failed>(repository.leave())
    }
}
