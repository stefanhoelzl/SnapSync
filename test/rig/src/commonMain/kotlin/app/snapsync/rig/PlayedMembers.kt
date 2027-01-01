package app.snapsync.rig

import app.snapsync.data.crypto.EventKeyIds
import app.snapsync.data.crypto.FileNameCipher
import app.snapsync.data.crypto.FileNameOpening
import app.snapsync.data.crypto.MetaCipher
import app.snapsync.data.crypto.MetaOpening
import app.snapsync.domain.asset.FileBinding
import app.snapsync.domain.event.IdentifiedKey
import app.snapsync.format.SealedMetaFormat
import app.snapsync.mock.EventKeyLedger
import app.snapsync.mock.MockDevice
import app.snapsync.mock.opensSealedNamesWith
import app.snapsync.ports.Crypto

/**
 * **What the played members of an encrypted event seal and open** — with the app's own ciphers, as any member's build
 * does, under the keys the mocked device recorded ([EventKeyLedger]). Every answer is `null` for an event this world
 * holds no key of: one created unencrypted, or by another device.
 */
class PlayedMembers private constructor(private val keys: EventKeyLedger) {
    /**
     * The name the sealed record [sealedMeta] of the event whose key id is [keyId] holds (decision record
     * `changes/seal-event-name`) — what lets the world, never the backend it plays, tell which event was created or
     * renamed to what.
     */
    private fun openedName(keyId: String, sealedMeta: String): String? {
        val crypto = keys.crypto ?: return null
        val key = keys.drawnKey(keyId)?.let(EventKeyIds(crypto)::identify) ?: return null
        return (MetaCipher(crypto).open(key, sealedMeta) as? MetaOpening.Opened)?.record?.name
    }

    /** A sealed metadata record naming [eventId] [name] — what any member's build sends to rename it (D6). */
    fun sealedName(eventId: String, name: String): String? =
        withKeyOf(eventId) { crypto, key -> MetaCipher(crypto).seal(key, SealedMetaFormat.recordNamed(name)) }

    /**
     * [name] sealed for the photo [binding] names — what any member's build uploads (decision record
     * `changes/seal-file-names`, D1).
     */
    fun sealedFileName(binding: FileBinding, name: String): String? =
        withKeyOf(binding.event.value) { crypto, key -> FileNameCipher(crypto).sealFileName(key, binding, name) }

    /** The name [envelope] holds for the photo [binding] names, or `null` for a record that does not open there. */
    fun openedFileName(
        binding: FileBinding,
        envelope: String,
    ): String? = withKeyOf(binding.event.value) { crypto, key ->
        (FileNameCipher(crypto).openFileName(key, binding, envelope) as? FileNameOpening.Opened)?.name?.value
    }

    private fun withKeyOf(eventId: String, act: (Crypto, IdentifiedKey) -> String?): String? {
        val crypto = keys.crypto ?: return null
        val key = keys.eventKeyOf(eventId)?.let(EventKeyIds(crypto)::identify) ?: return null
        return act(crypto, key)
    }

    companion object {
        /** The members of [device]'s events, whose names its backend mock's events are then told by. */
        fun of(device: MockDevice): PlayedMembers =
            PlayedMembers(device.eventKeys).also { device.backend.opensSealedNamesWith(it::openedName) }
    }
}
