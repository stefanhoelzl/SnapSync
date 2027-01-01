package app.snapsync.data.crypto

import app.snapsync.data.crypto.UploadSealing.Companion.held
import app.snapsync.data.membership.MembershipRepository
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.FileBinding
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.event.IdentifiedKey
import app.snapsync.domain.event.SealVerdict
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.upload.Contributor
import app.snapsync.ports.FileArea

/**
 * **How one upload is sealed** (the encrypted file format, `docs/architecture.md`): not at all for a plain event;
 * for an encrypted one, under the event's key and bound to the resource it is — the event, this device, the asset and
 * its role, exactly as the edge names the stored object. Never plaintext into an encrypted event, and never for another
 * event than the one the bytes go to ([SealVerdict]).
 */
class UploadSealing(
    private val membership: MembershipRepository,
    private val keys: EventKeyStore,
    private val cipher: FileCipher,
) {
    /** How [asset]'s [role] goes up as [contributor] — whom the cycle's requests are sent as. */
    fun sealFor(contributor: Contributor, asset: AssetId, role: ResourceRole): UploadSeal {
        val verdict = SealVerdict.of(held(membership.state.value), contributor.event, keys.state.value)
        return sealed(verdict, FileBinding(contributor.event, contributor.device, asset, role))
    }

    /** Seal [from] into [to] in the shared area — a platform that uploads files sends the sealed one. */
    fun seal(order: SealOrder, from: String, to: String): SealWrite =
        cipher.seal(order.key, order.binding, FileArea.SHARED, from, to)

    /**
     * What the edge seals the library's own bytes with — for a platform that cannot hand over a file (PhotoKit): THIS
     * file's key and opening bytes, never the event key.
     */
    fun edgeSeal(order: SealOrder): EdgeSeal = cipher.edgeSeal(order.key, order.binding)

    companion object {
        private fun sealed(verdict: SealVerdict, binding: FileBinding): UploadSeal = when (verdict) {
            is SealVerdict.Plain -> UploadSeal.Plain
            is SealVerdict.Sealed -> UploadSeal.Sealed(SealOrder(verdict.key, binding))
            is SealVerdict.Withheld -> UploadSeal.Withheld(verdict.because)
        }

        internal fun held(read: MembershipRead): Membership? = when (read) {
            is MembershipRead.Joined -> read.membership
            is MembershipRead.NotJoined, is MembershipRead.Unreadable -> null
        }
    }
}

/** How one upload goes up. */
sealed interface UploadSeal {
    /** The upload goes up now — its bytes, and its name, as its event takes them. */
    sealed interface Goes : UploadSeal

    /** A plain event: the bytes as the library holds them, the name as it is. */
    data object Plain : Goes

    /** An encrypted event: sealed as [order] says, the photo's name with them. */
    class Sealed(val order: SealOrder) : Goes

    /** Nothing goes up now, [because]. */
    class Withheld(val because: SealVerdict.Withheld.Because) : UploadSeal
}

/** One resource's seal: the key and what the file is bound to. Never rendered but by its asset. */
class SealOrder internal constructor(val key: IdentifiedKey, val binding: FileBinding) {
    override fun toString(): String = "SealOrder(${binding.asset})"
}
