package app.snapsync.domain.trust

import app.snapsync.domain.service.ServiceFault
import kotlin.jvm.JvmInline

/**
 * What the app has learnt of this phone's credential, as ONE value: whether it can prove itself, and what the latest
 * refresh came to. Bracketed per refresh: what an earlier one came to is gone the moment the next begins, so an outcome
 * from an earlier wake is never the first frame of a later foreground (`SNAPSYNC-20`; decision record
 * `2026-08-25-correct-attestation-health-surfacing`).
 *
 * Only the refresh that began LAST settles it: refreshes overlap (a wake's own, and a rejected call's recovery), and
 * one that judged a token fresh before a rejection dropped it would otherwise overwrite the refusal the recovery found.
 */
@ConsistentCopyVisibility
data class AttestationState private constructor(
    /** The refresh that began last — the only one that may settle this state. */
    val ticket: RefreshTicket,
    /** Whether this device holds a usable token — whatever [latest] says: a refused phone's old token may serve. */
    val health: AttestationHealthVerdict,
    val latest: LatestRefresh,
) {
    /** A refresh begins: what the one before it came to is gone, and [ticket] is this one's. */
    fun attempting(): AttestationState =
        AttestationState(ticket.next(), AttestationHealthVerdict.Attested, LatestRefresh.Unsettled)

    /** The refresh holding [by] ended — this state, unchanged, when another began after it. */
    fun settled(by: RefreshTicket, health: AttestationHealthVerdict, latest: LatestRefresh): AttestationState =
        when (by == ticket) {
            true -> copy(health = health, latest = latest)
            false -> this
        }

    companion object {
        /** Before the first refresh: nothing is held against the phone. */
        val INITIAL =
            AttestationState(RefreshTicket.FIRST, AttestationHealthVerdict.Attested, LatestRefresh.Unsettled)
    }
}

/** Which refresh is settling: the order refreshes began in. */
@JvmInline
value class RefreshTicket private constructor(private val number: Long) {
    internal fun next(): RefreshTicket = RefreshTicket(number + 1)

    internal companion object {
        val FIRST = RefreshTicket(0)
    }
}

/** What the latest refresh came to. */
sealed class LatestRefresh {
    /** Why the service refused this phone — `null` when it did not, or gave no answer. */
    val refusal: DeviceRefusal? get() = (missed as? NoToken.Refused)?.refusal

    /**
     * How the service failed to answer — `null` when it answered, or none was asked: a member whose proof could not be
     * renewed because SnapSync failed is told SnapSync's condition, never that this device cannot be verified (decision
     * record `changes/tell-service-faults`).
     */
    val fault: ServiceFault? get() = (missed as? NoToken.ServiceFailed)?.fault

    private val missed: NoToken? get() = (this as? Missed)?.why

    /** It has not ended yet, or none began. */
    data object Unsettled : LatestRefresh()

    /** The device holds a token that needs no renewal: the one it had, or a new one. */
    data object Held : LatestRefresh()

    /** No new token. */
    data class Missed(val why: NoToken) : LatestRefresh()
}

/** Why a refresh obtained no token. */
sealed interface NoToken {
    /** The service refused this phone. */
    data class Refused(val refusal: DeviceRefusal) : NoToken

    /** The service gave no usable answer. */
    data class ServiceFailed(val fault: ServiceFault) : NoToken

    /** Neither: the phone could not ask, could not prove itself, or could not keep what it was given. */
    data object NoVerdict : NoToken

    companion object {
        /** Why an [issuance] that was not kept obtained no token. */
        fun of(issuance: TokenIssuance): NoToken = when (issuance) {
            is TokenIssuance.Refused -> Refused(issuance.reason)
            is TokenIssuance.NoAnswer -> ServiceFailed(issuance.fault)
            is TokenIssuance.Minted, TokenIssuance.ChallengeStale, TokenIssuance.NotAttested, TokenIssuance.ProofFailed,
            -> NoVerdict
        }
    }
}
