package app.snapsync.domain.membership

import app.snapsync.domain.event.Event
import app.snapsync.domain.event.EventLookupRead
import app.snapsync.domain.event.EventPhotos
import app.snapsync.domain.time.Timestamp

/**
 * Whether the server's answer about a joined event confirms its photos deleted. Marking a membership deleted destroys
 * nothing — it stays, shown as over — but it stops every transfer, so the confirmation needs a witness no backend fault
 * can manufacture: the server's positive word that the event completed, or its "not found" once this membership's OWN
 * deadline has passed, a date this device stored at its join. A "not found" before that is disbelieved.
 */
sealed interface DeletionVerdict {
    class Confirmed(val evidence: ConfirmedDeletion) : DeletionVerdict

    /** The event is on the server, its photos with it, as [served]. */
    data class NotDeleted(val served: Event) : DeletionVerdict

    /** Nothing can be told: no answer, or a "not found" before the deadline. */
    data object Inconclusive : DeletionVerdict

    companion object {
        /** What [lookup], answered at [now], says of [event]. */
        @OptIn(MintsConfirmedDeletion::class)
        fun of(event: Event, lookup: EventLookupRead, now: Timestamp): DeletionVerdict = when (lookup) {
            is EventLookupRead.Found -> when (lookup.photos) {
                EventPhotos.DELETED -> Confirmed(ConfirmedDeletion(event.id))
                EventPhotos.KEPT -> NotDeleted(lookup.event)
            }
            EventLookupRead.NotFound -> when (now > event.deletesAt.at) {
                true -> Confirmed(ConfirmedDeletion(event.id))
                false -> Inconclusive
            }
            // A name withheld is no answer to a membership: its own lookups always know the event's name, so none
            // meets it.
            is EventLookupRead.Withheld, is EventLookupRead.Unanswered -> Inconclusive
        }

        /**
         * The server answered a write for [event] — a rename, the shared set — that its photos were deleted: its
         * positive word, as a completed event read is.
         */
        @OptIn(MintsConfirmedDeletion::class)
        fun answeredOver(event: Event): Confirmed = Confirmed(ConfirmedDeletion(event.id))
    }
}
