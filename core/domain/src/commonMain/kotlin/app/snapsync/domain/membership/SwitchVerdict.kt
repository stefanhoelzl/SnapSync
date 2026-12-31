package app.snapsync.domain.membership

import app.snapsync.domain.event.EventLookupRead
import app.snapsync.domain.event.EventPhotos
import app.snapsync.domain.receiving.HeldPosition

/**
 * What opening another event's invite does to the joined membership: [Ask] whether to leave it, leave it [Quiet]ly when
 * leaving loses nothing for anyone, or [Stay] when the invite cannot be joined — an invite that is not joinable never
 * causes a leave.
 */
sealed interface SwitchVerdict {
    data object Ask : SwitchVerdict

    data object Quiet : SwitchVerdict

    data object Stay : SwitchVerdict

    companion object {
        /**
         * The verdict for [invite] while [current] is joined. Leaving loses nothing when its photos are deleted, or
         * when it has ended, every member still in it has shared everything and this device holds every photo of the
         * others ([held], `null` where [SwitchFacts.receivedCheck] did not need it); any doubt asks.
         */
        fun of(current: SwitchFacts, held: HeldPosition?, invite: InviteFact): SwitchVerdict = when (invite) {
            InviteFact.NotJoinable -> Stay
            InviteFact.Unknown -> Ask
            InviteFact.Joinable -> if (current.losesNothing(held)) Quiet else Ask
        }
    }
}

/** What the server says of the joined membership, as far as a switch cares. */
sealed interface SwitchFacts {

    /** Whether leaving it loses nothing, given how far this device holds the others' photos. */
    fun losesNothing(held: HeldPosition?): Boolean

    /** Whether that must be asked: only of an ended event every member has shared. */
    val receivedCheck: ReceivedCheck

    /** Its photos are deleted — stored so, or confirmed on this very read. */
    data object Deleted : SwitchFacts {
        override fun losesNothing(held: HeldPosition?) = true
        override val receivedCheck = ReceivedCheck.NotNeeded
    }

    /** It is on, or the server could not tell: nothing says that leaving loses nothing. */
    data object Undecided : SwitchFacts {
        override fun losesNothing(held: HeldPosition?) = false
        override val receivedCheck = ReceivedCheck.NotNeeded
    }

    /**
     * [joined] has ended and every member still in it has shared everything: only what this device holds is left to
     * ask.
     */
    data class EveryoneShared(val joined: Membership.Active) : SwitchFacts {
        override fun losesNothing(held: HeldPosition?) = held?.complete == true
        override val receivedCheck = ReceivedCheck.Of(joined)
    }

    companion object {
        /**
         * What the server's [read] of the ended [joined] event says: its photos deleted on this very read — nothing is
         * left on the server to lose — else everyone shared only when it counts no member it still waits for. A read
         * that counts no members decides nothing, nor does one that found no event it can name.
         */
        fun of(joined: Membership.Active, read: EventLookupRead): SwitchFacts = when (read) {
            is EventLookupRead.Found -> served(joined, read)
            is EventLookupRead.Withheld, EventLookupRead.NotFound, is EventLookupRead.Unanswered -> Undecided
        }

        private fun served(joined: Membership.Active, found: EventLookupRead.Found): SwitchFacts = when {
            found.photos == EventPhotos.DELETED -> Deleted
            found.event.members?.waiting == 0 -> EveryoneShared(joined)
            else -> Undecided
        }
    }
}

/** Whether a switch must ask how far this device holds the others' photos. */
sealed interface ReceivedCheck {
    /** Of the [joined] event. */
    class Of(val joined: Membership.Active) : ReceivedCheck

    data object NotNeeded : ReceivedCheck
}

/** Whether the invite opened can be joined, as its event's read answered. */
enum class InviteFact {
    /** Found, and the invite's key opens it. */
    Joinable,

    /** Missing, deleted, or the invite's key does not open it. */
    NotJoinable,

    /** The read could not tell. */
    Unknown,
}
