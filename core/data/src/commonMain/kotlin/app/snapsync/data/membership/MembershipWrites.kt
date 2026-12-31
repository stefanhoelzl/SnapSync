package app.snapsync.data.membership

import app.snapsync.data.membership.MembershipRows.membership
import app.snapsync.data.membership.MembershipRows.notJoined
import app.snapsync.data.membership.MembershipRows.save
import app.snapsync.data.membership.MembershipRows.stored
import app.snapsync.data.membership.MembershipWrites.markDeleted
import app.snapsync.data.store.LegacySource
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.data.store.db.SelectMembership
import app.snapsync.domain.event.EventId
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead

// What MembershipRepository runs inside the database, each a transaction's body. Every write after the entry is a
// compare-and-set — its UPDATE or DELETE names the event it was decided for — and `changes()` says whether it held.

private enum class Held { None, Same, Other }

// A row this build refuses — the only one `stored` answers with anything but `Joined` — holds nothing a join could lose
// (`MembershipRead.Unavailable.refused`): it is no membership to keep.

object MembershipWrites {
    /** The membership row, read only once the legacy file's membership has been copied in. */
    internal fun LedgerDatabase.membershipRead(): MembershipRead =
        when (LegacySource.MEMBERSHIP.key in legacyImportQueries.selectImported().executeAsList()) {
            true -> membershipQueries.selectMembership().executeAsList().map(::stored).firstOrNull() ?: notJoined()
            false -> MembershipRead.Unavailable("the membership is still in its legacy file")
        }

    /**
     * Enter [active]'s membership, while none is held — or only one this build refuses, which it replaces — and advance
     * the manifest version with it: the backend's join forgets the share's version and whether it was settled, so a
     * rejoin must publish again even when what it declares is what the device last published (change
     * `settling-needs-a-real-look`, D6).
     */
    internal fun LedgerDatabase.enter(active: Membership.Active): EnterResult = when (heldAgainst(active.event.id)) {
        Held.None -> EnterResult.Entered(active).also {
            membershipQueries.save(active)
            ledgerQueries.bumpManifestVersion()
        }
        Held.Same -> EnterResult.AlreadyJoined
        Held.Other -> EnterResult.JoinedElsewhere
    }

    private fun LedgerDatabase.heldAgainst(event: EventId): Held = membershipQueries.selectMembership().executeAsList()
        .map { row ->
            when (stored(row) is MembershipRead.Joined) {
                true -> heldAs(row, event)
                false -> Held.None
            }
        }
        .firstOrNull() ?: Held.None

    private fun heldAs(row: SelectMembership, event: EventId): Held = when (row.eventId == Stored.Valid(event)) {
        true -> Held.Same
        false -> Held.Other
    }

    /** Mark [event]'s membership, [active], deleted. */
    internal fun LedgerDatabase.markDeleted(event: EventId, active: Membership.Active): MarkResult {
        membershipQueries.markDeleted(Stored.Valid(event))
        return when (changed()) {
            true -> MarkResult.Marked(Membership.Deleted(active.event, active.share))
            false -> MarkResult.Superseded
        }
    }

    /** Write [next]'s server facts into its membership. */
    internal fun LedgerDatabase.update(next: Membership.Active): UpdateResult {
        with(next.event) {
            membershipQueries.updateEvent(
                name = name.text,
                membersActive = members?.active?.toLong(),
                membersSettled = members?.settled?.toLong(),
                membersWaiting = members?.waiting?.toLong(),
                openUntil = openUntil?.let { StoredDate.Read(it) },
                eventId = Stored.Valid(id),
            )
        }
        return updated(next)
    }

    /** Write [next]'s share into its membership, and advance the manifest version with it. */
    internal fun LedgerDatabase.reconfigure(next: Membership.Active): UpdateResult {
        membershipQueries.updateShare(
            minPhotoDate = StoredDate.Read(next.share.range.from),
            maxPhotoDate = StoredDate.Read(next.share.range.until),
            direction = next.share.direction,
            saveToAlbum = next.share.album,
            eventId = Stored.Valid(next.event.id),
        )
        return when (changed()) {
            true -> UpdateResult.Updated(next).also { ledgerQueries.bumpManifestVersion() }
            false -> UpdateResult.Superseded
        }
    }

    private fun LedgerDatabase.updated(next: Membership.Active): UpdateResult = when (changed()) {
        true -> UpdateResult.Updated(next)
        false -> UpdateResult.Superseded
    }

    private fun LedgerDatabase.changed(): Boolean = membershipQueries.changedRows().executeAsOne() > 0
}
