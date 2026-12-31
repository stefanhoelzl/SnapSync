package app.snapsync.data.membership

import app.snapsync.data.membership.MembershipRows.membership
import app.snapsync.data.membership.MembershipRows.save
import app.snapsync.data.membership.MembershipRows.stored
import app.snapsync.data.membership.MembershipWrites.markDeleted
import app.snapsync.data.store.LegacySource
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.domain.event.EventId
import app.snapsync.domain.membership.HeldMembership
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.store.GuardedWrite
import app.snapsync.domain.store.LegacyProgress

// What MembershipRepository runs inside the database, each a transaction's body. Every write after the entry is a
// compare-and-set — its UPDATE or DELETE names the event it was decided for — and `changes()` says whether it held.

object MembershipWrites {
    /** The membership row, read only once the legacy file's membership has been copied in. */
    internal fun LedgerDatabase.membershipRead(): MembershipRead =
        when (LegacyProgress.of(listOf(LegacySource.MEMBERSHIP.key), imported())) {
            LegacyProgress.COMPLETE -> stored(membershipQueries.selectMembership().executeAsList().firstOrNull())
            LegacyProgress.PENDING -> MembershipRead.Unavailable("the membership is still in its legacy file")
        }

    private fun LedgerDatabase.imported(): Set<String> =
        legacyImportQueries.selectImported().executeAsList().toSet()

    /**
     * Enter [active]'s membership, while none is held — or only one this build refuses, which it replaces — and advance
     * the manifest version with it: the backend's join forgets the share's version and whether it was settled, so a
     * rejoin must publish again even when what it declares is what the device last published (change
     * `settling-needs-a-real-look`, D6).
     */
    internal fun LedgerDatabase.enter(active: Membership.Active): EnterWrite =
        when (HeldMembership.of(membershipRead(), active.event.id)) {
            HeldMembership.NONE -> EnterWrite.Entered(active).also {
                membershipQueries.save(active)
                ledgerQueries.bumpManifestVersion()
            }
            HeldMembership.SAME -> EnterWrite.AlreadyJoined
            HeldMembership.OTHER -> EnterWrite.JoinedElsewhere
            HeldMembership.UNREADABLE -> EnterWrite.Failed("the membership held cannot be read")
        }

    /** Mark [event]'s membership, [active], deleted. */
    internal fun LedgerDatabase.markDeleted(event: EventId, active: Membership.Active): MarkWrite {
        membershipQueries.markDeleted(Stored.Valid(event))
        return when (changed()) {
            GuardedWrite.LANDED -> MarkWrite.Marked(Membership.Deleted(active.event, active.share))
            GuardedWrite.MISSED -> MarkWrite.Superseded
        }
    }

    /** Write [next]'s server facts into its membership. */
    internal fun LedgerDatabase.update(next: Membership.Active): UpdateWrite {
        with(next.event) {
            membershipQueries.updateEvent(
                name = name.text,
                membersActive = members?.active?.toLong(),
                membersSettled = members?.settled?.toLong(),
                membersWaiting = members?.waiting?.toLong(),
                openUntil = StoredDate.ofIfAny(openUntil),
                eventId = Stored.Valid(id),
            )
        }
        return updated(next)
    }

    /** Write [next]'s share into its membership, and advance the manifest version with it. */
    internal fun LedgerDatabase.reconfigure(next: Membership.Active): UpdateWrite {
        membershipQueries.updateShare(
            minPhotoDate = StoredDate.Read(next.share.range.from),
            maxPhotoDate = StoredDate.Read(next.share.range.until),
            direction = next.share.direction,
            saveToAlbum = next.share.album,
            eventId = Stored.Valid(next.event.id),
        )
        return when (changed()) {
            GuardedWrite.LANDED -> UpdateWrite.Updated(next).also { ledgerQueries.bumpManifestVersion() }
            GuardedWrite.MISSED -> UpdateWrite.Superseded
        }
    }

    private fun LedgerDatabase.updated(next: Membership.Active): UpdateWrite = when (changed()) {
        GuardedWrite.LANDED -> UpdateWrite.Updated(next)
        GuardedWrite.MISSED -> UpdateWrite.Superseded
    }

    private fun LedgerDatabase.changed(): GuardedWrite =
        GuardedWrite.of(membershipQueries.changedRows().executeAsOne())
}
