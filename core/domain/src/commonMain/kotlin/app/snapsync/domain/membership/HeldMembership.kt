package app.snapsync.domain.membership

import app.snapsync.domain.event.EventId

/** What the membership this device holds is to an event it is about to join. */
enum class HeldMembership {
    /** None is held — or only a row this build refuses, which the join replaces. */
    NONE,

    /** The event's own. */
    SAME,

    /** Another event's: a switch leaves it first. */
    OTHER,

    /** It could not be read now: no join is decided over it. */
    UNREADABLE,
    ;

    companion object {
        fun of(read: MembershipRead, wanted: EventId): HeldMembership = when (read) {
            is MembershipRead.Joined -> if (read.membership.event.id == wanted) SAME else OTHER
            is MembershipRead.NotJoined, is MembershipRead.Refused -> NONE
            is MembershipRead.Unavailable -> UNREADABLE
        }
    }
}
