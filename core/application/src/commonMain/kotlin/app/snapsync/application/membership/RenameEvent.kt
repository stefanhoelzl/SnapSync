package app.snapsync.application.membership

import app.snapsync.application.EntryPointCall
import app.snapsync.data.crypto.EventKeyStore
import app.snapsync.data.event.EventRename
import app.snapsync.data.event.RenameReply
import app.snapsync.data.membership.MembershipRepository
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventName
import app.snapsync.domain.event.KeyPresence
import app.snapsync.domain.membership.DeletionVerdict
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.RenameAnswer
import app.snapsync.domain.service.FailureCause

/**
 * Rename the joined event for every member. The name kept is the one the server stored. Only the server's positive word
 * that the event's photos were deleted marks the membership so — it stays, shown as over; a "not found" is one witness,
 * and a rename is no road to a deletion.
 */
class RenameEvent(
    private val membership: MembershipRepository,
    private val rename: EventRename,
    private val keys: EventKeyStore,
) {
    @EntryPointCall
    suspend operator fun invoke(active: Membership.Active, event: EventId, name: EventName): RenameOutcome =
        when (event == active.event.id) {
            true -> keyed(active, name)
            // The rename was asked of a membership a switch replaced meanwhile.
            false -> RenameOutcome.NotCurrent
        }

    /**
     * An encrypted event's name is renamed only sealed under its own kept key (decision record
     * `changes/seal-event-name`, D6): without it nothing is sent. The joined screen offers no rename then, so this is
     * the guard behind it.
     */
    private suspend fun keyed(active: Membership.Active, name: EventName): RenameOutcome =
        when (val presence = KeyPresence.of(active, keys.state.value)) {
            KeyPresence.NotNeeded -> renamed(active, rename.rename(active.event.id, name))
            is KeyPresence.Held -> renamed(active, rename.renameSealed(active.event.id, name, presence.key))
            KeyPresence.Lost, KeyPresence.Unknown -> RenameOutcome.Failed(FailureCause.OnDevice)
        }

    private fun renamed(active: Membership.Active, fact: RenameReply): RenameOutcome = when (fact) {
        // The server holds the name now: a membership that could not take it converges at the next refresh.
        is RenameReply.Renamed -> RenameOutcome.Renamed(fact.name).also {
            membership.update(active, active.event.copy(name = fact.name))
        }
        RenameReply.EventOver -> over(active)
        is RenameReply.NotRenamed -> unrenamed(fact)
    }

    /**
     * The event is over: marked so. One that cannot be written is the next refresh's to mark — the member is told
     * either way.
     */
    private fun over(active: Membership.Active): RenameOutcome {
        membership.markDeleted(active, DeletionVerdict.answeredOver(active.event).evidence)
        return RenameOutcome.EventOver
    }

    private fun unrenamed(fact: RenameReply.NotRenamed): RenameOutcome = when (fact) {
        RenameReply.Refused -> RenameOutcome.InvalidName
        is RenameReply.Unanswered -> RenameOutcome.Failed(fact.cause)
    }
}

/** What a rename came to. */
sealed interface RenameOutcome {
    /** What the member is told. */
    val answer: RenameAnswer

    data class Renamed(val name: EventName) : RenameOutcome {
        override val answer = RenameAnswer.Renamed
    }

    /** No name the server takes: nothing changed. */
    data object InvalidName : RenameOutcome {
        override val answer = RenameAnswer.InvalidName
    }

    /** Nothing changed, for [cause]. */
    data class Failed(val cause: FailureCause) : RenameOutcome {
        override val answer = RenameAnswer.Failed(cause)
    }

    /** The event's photos are deleted: the membership is marked so, and nothing was renamed. */
    data object EventOver : RenameOutcome {
        override val answer = RenameAnswer.EventOver
    }

    /** The membership asked about is no longer the active one: nothing was sent. */
    data object NotCurrent : RenameOutcome {
        override val answer = RenameAnswer.Failed(FailureCause.OnDevice)
    }
}
