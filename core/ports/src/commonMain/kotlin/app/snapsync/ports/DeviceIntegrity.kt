package app.snapsync.ports

/**
 * The platform's device-integrity service — App Attest on iOS, Keystore key attestation on Android. The port only
 * PROVES: what a proof is for, when to renew, and where the resulting token and key handle are kept are the data
 * layer's (`AttestingCredential`, over its credential store).
 *
 * Only the APP process holds one (`AppDevicePorts`). The upload extension has none — App Attest is unavailable there,
 * measured on device (SE2, iOS 26.5.2) — so it only reads the token the app stored.
 *
 * The challenge crosses as a **string**; the implementation hashes it itself, which keeps `commonMain` free of
 * crypto (iOS hashes with CommonCrypto).
 *
 * Its promises are the port contract `DeviceIntegrityContract`, recorded on a device (`docs/contracts.md`, "Record and
 * replay").
 */
interface DeviceIntegrity : Port {

    /**
     * Create a **fresh** key and attest it over [challenge] — the platform's throttled path, talking to the vendor over
     * the network. The proof names the new key's handle.
     *
     * Never throws, never hangs, never invents a proof: every way the platform fails to produce one is a
     * [ProofRefused] — a process without the service answers one locally.
     */
    suspend fun attest(challenge: String): AttestResult

    /**
     * Sign [challenge] with the key [handle] names: local work, no network, no throttle. Refuses as [attest] does, a
     * handle that names no key included.
     */
    suspend fun renew(challenge: String, handle: String): RenewResult
}

/** What [DeviceIntegrity.attest] answered: an attestation, or a [ProofRefused]. */
sealed interface AttestResult {
    /** The platform attested a new key. */
    data class Ok(val proof: Proof.Attestation) : AttestResult
}

/** What [DeviceIntegrity.renew] answered: a signature, or a [ProofRefused]. */
sealed interface RenewResult {
    /** The key signed. */
    data class Ok(val proof: Proof.Renewal) : RenewResult
}

/**
 * No proof, of either kind: [reason] is the platform's own error, in the adapter's words, for the log. It names a key
 * handle at most — never key material. Why it was refused is told apart nowhere: every refusal is "no fresh token".
 */
data class ProofRefused(val reason: String) : AttestResult, RenewResult

/**
 * What the device's integrity service produced over a challenge (the `DeviceIntegrity` port), by kind. [handle] names
 * the key that produced it: newly created for an [Attestation], the one passed in for a [Renewal].
 */
sealed interface Proof {
    val handle: String

    /** A fresh key's proof: what the backend mints a token for, by the verifier its kind names. */
    sealed interface Attestation : Proof

    /** App Attest's attestation object, as Apple encodes it. App Attest exposes no certificates to summarise. */
    class AppAttest(override val handle: String, val attestation: ByteArray) : Attestation

    /**
     * An Android Keystore key attestation: the key's [certificates], leaf first, each as DER. [summary] is what they
     * say for the operator, `null` when none stands above the leaf.
     */
    class AndroidKey(
        override val handle: String,
        val certificates: List<ByteArray>,
        val summary: AttestationChain?,
    ) : Attestation

    /**
     * An attested key's [signature] over a later challenge — an App Attest assertion, or an ECDSA signature. It names
     * no kind: the backend verifies it by what the device's attestation proved.
     */
    class Renewal(override val handle: String, val signature: ByteArray) : Proof
}

/**
 * The certificates a fresh proof presented, summarised for the operator (what a report the app offered for a refused
 * phone carries) — enough to see which root a chain ends at: names kept verbatim (a remotely provisioned certificate is
 * named after its serial, and that is not redacted), but no certificate itself, and not the leaf, which is the app's
 * own key.
 *
 * [certificates] are those ABOVE the leaf, in the chain's order (the root last); [rootKeySha256] is the lowercase hex
 * SHA-256 of the root's encoded public key — what the backend pins a root by.
 */
data class AttestationChain(val certificates: List<CertificateFacts>, val rootKeySha256: String)

/** One certificate as [AttestationChain] summarises it: names as RFC 2253, validity as ISO instants, a key `EC 256`. */
data class CertificateFacts(
    val subject: String,
    val issuer: String,
    val notBefore: String,
    val notAfter: String,
    val key: String,
)
