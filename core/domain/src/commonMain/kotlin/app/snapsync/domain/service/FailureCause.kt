package app.snapsync.domain.service

import app.snapsync.domain.trust.BackendAnswer

/** Why something the member asked for did not happen — always said, so a failure never leaves its cause to a guess. */
sealed interface FailureCause {
    /** SnapSync's service failed, as [fault]. */
    data class Service(val fault: ServiceFault) : FailureCause

    /** A working service answered, and its answer was no — a "not found" among them. */
    data object Answered : FailureCause

    /** This phone could not, and nothing the service said is to blame: its store, its identity, its key. */
    data object OnDevice : FailureCause

    companion object {
        /** What an [answer] that did not do what was asked says of the cause. */
        fun of(answer: BackendAnswer): FailureCause = ServiceFault.of(answer)?.let(::Service) ?: Answered
    }
}
