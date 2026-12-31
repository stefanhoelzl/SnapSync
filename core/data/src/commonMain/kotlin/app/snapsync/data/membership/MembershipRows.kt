package app.snapsync.data.membership

import app.snapsync.data.Parsed
import app.snapsync.data.Parsed.Companion.dated
import app.snapsync.data.Parsed.Companion.datedIfAny
import app.snapsync.data.Parsed.Companion.eventName
import app.snapsync.data.Parsed.Companion.parsed
import app.snapsync.data.Parsed.Companion.then
import app.snapsync.data.membership.MembershipRows.membership
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.data.store.db.MembershipQueries
import app.snapsync.data.store.db.SelectMembership
import app.snapsync.domain.event.Event
import app.snapsync.domain.event.EventRange
import app.snapsync.domain.event.EventRangeVerdict
import app.snapsync.domain.event.MemberCounts
import app.snapsync.domain.membership.ConfirmedNotJoined
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.membership.MintsConfirmedNotJoined
import app.snapsync.domain.membership.Share
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.CaptureRange
import app.snapsync.domain.sharing.CaptureRangeVerdict
import app.snapsync.format.EncryptionText

// The membership row as the domain reads it, and back. A row is the store's: a value the domain refuses in it — a
// blank name, an inverted range, a share outside its event — makes the membership unreadable, never guessed around.

object MembershipRows {
    /** No membership: the store answered with none. */
    @OptIn(MintsConfirmedNotJoined::class)
    internal fun notJoined(): MembershipRead = MembershipRead.NotJoined(ConfirmedNotJoined())

    /** The membership [row] stores, or why it cannot be read. */
    internal fun stored(row: SelectMembership): MembershipRead = when (val membership = row.membership()) {
        is Parsed.Ok -> MembershipRead.Joined(membership.value)
        is Parsed.Refused ->
            MembershipRead.Unavailable("the stored membership is unreadable: ${membership.detail}", refused = true)
    }

    /** The membership [this] row stores. */
    internal fun SelectMembership.membership(): Parsed<Membership> =
        event().then { event -> share(event.range).then { share -> Parsed.Ok(typed(event, share)) } }

    private fun SelectMembership.typed(event: Event, share: Share): Membership = when (deleted) {
        true -> Membership.Deleted(event, share)
        false -> Membership.Active(event, share)
    }

    private fun SelectMembership.event(): Parsed<Event> = parsed(eventId, "event id").then { id ->
        eventName(name).then { name ->
            range().then { range ->
                dated(deletesAt, "deletion date").then { deletesAt ->
                    datedIfAny(openUntil, "last joining date").then { openUntil ->
                        Parsed.Ok(Event(id, name, range, openUntil, deletesAt, EncryptionText.parse(keyId), counts()))
                    }
                }
            }
        }
    }

    private fun SelectMembership.range(): Parsed<EventRange> = dated(startsAt, "start").then { start ->
        dated(endsAt, "end").then { end ->
            when (val range = EventRange.of(start, end)) {
                is EventRangeVerdict.Ok -> Parsed.Ok(range.range)
                EventRangeVerdict.Inverted -> Parsed.Refused("its event ends before it starts")
            }
        }
    }

    private fun SelectMembership.share(event: EventRange): Parsed<Share> =
        dated(minPhotoDate, "cutoff").then { from ->
            dated(maxPhotoDate, "ceiling").then { until ->
                captured(from, until, event).then { range -> Parsed.Ok(Share(range, direction, saveToAlbum)) }
            }
        }

    private fun captured(from: CaptureCutoff, until: CaptureCeiling, event: EventRange): Parsed<CaptureRange> =
        when (val range = CaptureRange.of(from, until, event.start, event.end)) {
            is CaptureRangeVerdict.Ok -> Parsed.Ok(range.range)
            is CaptureRangeVerdict.Refused -> Parsed.Refused("its shared range is $range")
        }

    private fun SelectMembership.counts(): MemberCounts? = membersActive?.let { active ->
        val settled = membersSettled ?: throw InvalidProgramState("the schema stores both member counts or neither")
        MemberCounts(active.toInt(), settled.toInt(), membersWaiting?.toInt())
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
            openUntil = event.openUntil?.let { StoredDate.Read(it) },
            deleted = false,
        )
    }
}
