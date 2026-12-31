package app.snapsync.data.membership

import app.snapsync.data.Parsed
import app.snapsync.data.Parsed.Companion.both
import app.snapsync.data.Parsed.Companion.dated
import app.snapsync.data.membership.StoredEvent.event
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.data.store.db.MembershipQueries
import app.snapsync.data.store.db.SelectMembership
import app.snapsync.domain.event.Event
import app.snapsync.domain.event.EventRange
import app.snapsync.domain.membership.ConfirmedNotJoined
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.membership.MintsConfirmedNotJoined
import app.snapsync.domain.membership.Share
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.CaptureRange
import app.snapsync.domain.sharing.CaptureRangeVerdict
import app.snapsync.format.EncryptionText

// The membership row as the domain reads it, and back. A row is the store's: a value the domain refuses in it — a
// blank name, an inverted range, a share outside its event — makes the membership unreadable, never guessed around.

object MembershipRows {
    /** The membership [row] stores, or why it cannot be read — none when the store answered with no row. */
    @OptIn(MintsConfirmedNotJoined::class)
    internal fun stored(row: SelectMembership?): MembershipRead = when (val membership = row?.membership()) {
        null -> MembershipRead.NotJoined(ConfirmedNotJoined())
        is Parsed.Ok -> MembershipRead.Joined(membership.value)
        is Parsed.Refused ->
            MembershipRead.Refused("the stored membership is unreadable: ${membership.detail}")
    }

    /** The membership [this] row stores. */
    internal fun SelectMembership.membership(): Parsed<Membership> = when (val event = event()) {
        is Parsed.Ok -> shared(event.value)
        is Parsed.Refused -> event
    }

    private fun SelectMembership.shared(event: Event): Parsed<Membership> = when (val share = share(event.range)) {
        is Parsed.Ok -> Parsed.Ok(Membership.of(event, share.value, deleted))
        is Parsed.Refused -> share
    }

    private fun SelectMembership.share(event: EventRange): Parsed<Share> = when (
        val dates = both(dated(minPhotoDate, "cutoff"), dated(maxPhotoDate, "ceiling"))
    ) {
        is Parsed.Ok -> share(dates.value.first, dates.value.second, event)
        is Parsed.Refused -> dates
    }

    private fun SelectMembership.share(from: CaptureCutoff, until: CaptureCeiling, event: EventRange): Parsed<Share> =
        when (val range = CaptureRange.of(from, until, event.start, event.end)) {
            is CaptureRangeVerdict.Ok -> Parsed.Ok(Share(range.range, direction, saveToAlbum))
            is CaptureRangeVerdict.Refused -> Parsed.Refused("its shared range is $range")
        }

    /** [membership] as the one membership row. */
    internal fun MembershipQueries.save(membership: Membership.Active) = with(membership) {
        saveMembership(
            eventId = Stored.Valid(event.id),
            name = event.name.text,
            minPhotoDate = StoredDate.Read(share.range.from),
            startsAt = StoredDate.Read(event.range.start),
            endsAt = StoredDate.Read(event.range.end),
            maxPhotoDate = StoredDate.Read(share.range.until),
            deletesAt = StoredDate.Read(event.deletesAt),
            direction = share.direction,
            saveToAlbum = share.album,
            membersActive = event.members?.active?.toLong(),
            membersSettled = event.members?.settled?.toLong(),
            membersWaiting = event.members?.waiting?.toLong(),
            keyId = EncryptionText.of(event.encryption),
            openUntil = StoredDate.ofIfAny(event.openUntil),
            deleted = false,
        )
    }
}
