package app.snapsync.contracts.attest

import app.snapsync.ports.AttestResult
import app.snapsync.ports.DeviceIntegrity
import app.snapsync.ports.Proof
import app.snapsync.ports.ProofRefused
import app.snapsync.ports.RenewResult

/**
 * The [DeviceIntegrity] a test host's app attests with where the platform has no integrity service it can use against
 * the local `api/` — the JVM, the simulator: a fresh [SoftwareKeyAttestation] per attested key, proving as an Android
 * device's Keystore does: the certificate chain when fresh, an ECDSA signature when renewing.
 * The keys live in memory: a handle from an earlier process names no key, as a reinstall's does.
 */
class SoftwareKeyIntegrity : DeviceIntegrity {
    private val keys = mutableMapOf<String, SoftwareKeyAttestation>()

    override suspend fun attest(challenge: String): AttestResult {
        val created = "software-key-${keys.size + 1}"
        val key = SoftwareKeyAttestation().also { keys[created] = it }
        return AttestResult.Ok(Proof.AndroidKey(created, key.chain(challenge), summary = null))
    }

    override suspend fun renew(challenge: String, handle: String): RenewResult {
        val key = keys[handle] ?: return ProofRefused("no software key '$handle'")
        return RenewResult.Ok(Proof.Renewal(handle, key.sign(challenge)))
    }
}
