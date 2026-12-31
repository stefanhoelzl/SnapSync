package app.snapsync.data.trust

import app.snapsync.domain.trust.AttestationHealthVerdict
import app.snapsync.domain.trust.AttestationState
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.domain.trust.LatestRefresh
import app.snapsync.domain.trust.RefreshTicket
import app.snapsync.ports.AttestationChain
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlin.concurrent.Volatile

/**
 * What the app's credential has learnt, as the screen and the reports read it — read-model cells the attesting
 * credential writes, derived and never authority (the token in the store is): a relaunch rebuilds them from its first
 * refresh.
 *
 * Its [state] is one cell, moved by the domain's transitions ([AttestationState]): a reader never sees one refresh's
 * health beside another's refusal, and an outdated refresh settles nothing. The refusal's facts are apart: a report
 * opened while a refresh runs must still find them.
 */
class AttestationStatus : RefusalRead {
    private val cell = MutableStateFlow(AttestationState.INITIAL)
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Volatile
    private var facts: RefusalFacts? = null

    /** Whether this phone can prove itself, and what the latest refresh came to — what the status screen surfaces. */
    val state: StateFlow<AttestationState> = cell.asStateFlow()

    /**
     * Emits whenever a NEW token is obtained — a first mint, a re-attestation and every renewal alike. What must be
     * re-sent with a new credential listens: the push registration.
     */
    val tokenChanged: Flow<Unit> = changes

    /** The latest refused attestation's facts, for a report sent from "Report this", or `null` once one succeeded. */
    override fun refusalFacts(): RefusalFacts? = facts

    /** A refresh begins: what the previous one came to is gone, and this refresh's [RefreshTicket] may settle. */
    internal fun attempting(): RefreshTicket = cell.updateAndGet { it.attempting() }.ticket

    /** The refresh holding [ticket] ended — published only when no refresh began after it. */
    internal fun settled(ticket: RefreshTicket, health: AttestationHealthVerdict, latest: LatestRefresh) =
        cell.update { it.settled(ticket, health, latest) }

    internal fun refused(reason: DeviceRefusal, detail: String?, chain: PresentedChain?) {
        facts = RefusalFacts(reason, detail, chain)
    }

    internal fun accepted() {
        facts = null
        changes.tryEmit(Unit)
    }
}

/** The latest refused attestation's facts, as a bug report reads them — `null` while none is recorded. */
interface RefusalRead {
    fun refusalFacts(): RefusalFacts?
}

/**
 * What the app knows about the latest refused attestation, for a report the user sends from "Report this": the
 * service's [reason] and diagnostic [detail] as it named them, and the [chain] the phone presented, where the platform
 * exposes it. Held in memory only.
 */
data class RefusalFacts(val reason: DeviceRefusal, val detail: String?, val chain: PresentedChain?)

/**
 * The certificates a refused proof presented — the integrity port's [AttestationChain], translated once where the
 * refusal is recorded, so a reader of the refusal never names the port's vocabulary.
 */
data class PresentedChain(val certificates: List<PresentedCertificate>, val rootKeySha256: String) {
    companion object {
        fun of(chain: AttestationChain): PresentedChain = PresentedChain(
            chain.certificates.map { PresentedCertificate(it.subject, it.issuer, it.notBefore, it.notAfter, it.key) },
            chain.rootKeySha256,
        )
    }
}

/** One certificate of a [PresentedChain]: names as RFC 2253, validity as ISO instants, key e.g. `EC 256`. */
data class PresentedCertificate(
    val subject: String,
    val issuer: String,
    val notBefore: String,
    val notAfter: String,
    val key: String,
)
