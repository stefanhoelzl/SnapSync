package app.snapsync.domain.membership

/**
 * The one read of this device's membership. "Not joined" is only ever a store that answered with no membership; one
 * that could not be read — a locked device, a membership still in its legacy file, a row the domain refuses — is
 * [Unreadable], and whoever acts on absence defers.
 */
sealed interface MembershipRead {
    data class Joined(val membership: Membership) : MembershipRead

    class NotJoined(val evidence: ConfirmedNotJoined) : MembershipRead

    /** Whether this device is joined is not known. [detail] is diagnostics only. */
    sealed interface Unreadable : MembershipRead {
        val detail: String
    }

    /**
     * The store answered with a row this build refuses — a share range its rules forbid, an inverted event, a blank
     * name. No path in this build writes one; an older build's row read against tightened rules is how one would
     * arrive. Nothing is shared or received for it, but read again it answers the same — so a join replaces it, the
     * member's one way back into an event, where an [Unavailable] one fails the join.
     */
    data class Refused(override val detail: String) : Unreadable

    /** The membership could not be read now; it may read again. */
    data class Unavailable(override val detail: String) : Unreadable
}
