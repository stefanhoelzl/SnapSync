package app.snapsync.data.membership

import app.snapsync.data.Parsed
import app.snapsync.data.Parsed.Companion.both
import app.snapsync.data.Parsed.Companion.dated
import app.snapsync.data.Parsed.Companion.datedIfAny
import app.snapsync.data.Parsed.Companion.eventName
import app.snapsync.data.Parsed.Companion.parsed
import app.snapsync.data.store.db.SelectMembership
import app.snapsync.domain.event.Event
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventName
import app.snapsync.domain.event.EventRange
import app.snapsync.domain.event.EventRangeVerdict
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.MemberCounts
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.format.EncryptionText

/** The event a membership row stores, as the domain reads it: the first value the domain refuses refuses it whole. */
internal object StoredEvent {
    /** The event [this] row stores. */
    fun SelectMembership.event(): Parsed<Event> = when (
        val named = both(parsed(eventId, "event id"), eventName(name))
    ) {
        is Parsed.Ok -> dated(named.value.first, named.value.second)
        is Parsed.Refused -> named
    }

    private fun SelectMembership.dated(id: EventId, name: EventName): Parsed<Event> = when (
        val read = both(range(), both(dated(deletesAt, "deletion date"), datedIfAny(openUntil, "last joining date")))
    ) {
        is Parsed.Ok -> {
            val (range, dates) = read.value
            val (deletesAt, openUntil) = dates
            Parsed.Ok(Event(id, name, range, openUntil, deletesAt, EncryptionText.parse(keyId), counts()))
        }
        is Parsed.Refused -> read
    }

    private fun SelectMembership.range(): Parsed<EventRange> = when (
        val dates = both(dated(startsAt, "start"), dated(endsAt, "end"))
    ) {
        is Parsed.Ok -> range(dates.value.first, dates.value.second)
        is Parsed.Refused -> dates
    }

    private fun range(start: EventStart, end: EventEnd): Parsed<EventRange> =
        when (val range = EventRange.of(start, end)) {
            is EventRangeVerdict.Ok -> Parsed.Ok(range.range)
            EventRangeVerdict.Inverted -> Parsed.Refused("its event ends before it starts")
        }

    private fun SelectMembership.counts(): MemberCounts? = membersActive?.let { active ->
        val settled = membersSettled ?: throw InvalidProgramState("the schema stores both member counts or neither")
        MemberCounts(active.toInt(), settled.toInt(), membersWaiting?.toInt())
    }
}
