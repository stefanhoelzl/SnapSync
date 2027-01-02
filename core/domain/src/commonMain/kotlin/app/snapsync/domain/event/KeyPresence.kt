package app.snapsync.domain.event

import app.snapsync.domain.membership.Membership

/** What the key slot holds, as read. */
sealed interface KeyRead {
    /** A key, and its id. */
    class Kept(val key: IdentifiedKey) : KeyRead

    /** Nothing: the slot is empty. */
    data object Absent : KeyRead

    /** Something that is no key — an earlier build's, or damaged. None of it is carried. */
    data object Invalid : KeyRead

    /** The store did not answer — a phone locked since it started: read again at the next entry. */
    data object Unreadable : KeyRead
}

/** Whether the key slot just turned to something that is no key: said once, when it does. */
enum class KeySlotTurn {
    /** It holds something that is no key, and did not at the last read. */
    TO_NO_KEY,

    /** Anything else: nothing to say. */
    UNREMARKABLE,
    ;

    companion object {
        /** The slot read [previous] before, and reads [next] now. */
        fun of(previous: KeyRead, next: KeyRead): KeySlotTurn =
            if (next == KeyRead.Invalid && previous != KeyRead.Invalid) TO_NO_KEY else UNREMARKABLE
    }
}

/** Whether this device holds the key of its membership's event. Only [Lost] stops anything. */
sealed interface KeyPresence {
    /** No membership, or a plain event's. */
    data object NotNeeded : KeyPresence

    /** An encrypted event's: whether its key is kept. */
    sealed interface Needed : KeyPresence

    /** The event's own [key]. */
    class Held(val key: IdentifiedKey) : Needed

    /** The slot could not be read: shown as nothing, and never mistaken for a lost key. */
    data object Unknown : Needed

    /**
     * An encrypted event's, and no key of its id is kept: nothing goes up or comes down until its invite gives it back.
     */
    data object Lost : Needed

    companion object {
        /** [membership]'s (any, active or deleted) key presence, given what the slot holds. */
        fun of(
            membership: Membership?,
            fact: KeyRead,
        ): KeyPresence = when (val encryption = membership?.let { it.event.encryption }) {
            null, is Encryption.Plain -> NotNeeded
            is Encryption.Encrypted -> of(encryption, fact)
        }

        /** An event encrypted as [encryption]: its key presence, given what the slot holds. */
        fun of(encryption: Encryption.Encrypted, fact: KeyRead): Needed = when (fact) {
            is KeyRead.Kept -> if (fact.key.id == encryption.keyId) Held(fact.key) else Lost
            KeyRead.Absent, KeyRead.Invalid -> Lost
            KeyRead.Unreadable -> Unknown
        }
    }
}

/** What a reopened invite of the joined event does to its key. */
sealed interface RestoreVerdict {
    /** [event]'s key was lost and [keep] is its own: it is kept again. */
    class Restore(val keep: KeyToKeep.Key, val event: EventId) : RestoreVerdict

    /** Nothing is lost — held, unknown, plain, or nothing joined: nothing changes. */
    data object NotLost : RestoreVerdict

    /** The key is lost, and the invite's is another: nothing changes. */
    data object NotTheEventsKey : RestoreVerdict

    companion object {
        fun of(
            membership: Membership?,
            presence: KeyPresence,
            offered: IdentifiedKey,
        ): RestoreVerdict = when (presence) {
            is KeyPresence.NotNeeded, is KeyPresence.Held, is KeyPresence.Unknown -> NotLost
            is KeyPresence.Lost -> if (membership == null) NotTheEventsKey else lost(membership, offered)
        }

        private fun lost(membership: Membership, offered: IdentifiedKey): RestoreVerdict =
            when (membership.event.encryption.openedBy(offered)) {
                is KeyVerdict.Opens -> Restore(KeyToKeep.Key(offered), membership.event.id)
                KeyVerdict.WrongKey -> NotTheEventsKey
            }
    }
}
