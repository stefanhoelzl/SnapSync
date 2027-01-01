package app.snapsync.mock

import app.snapsync.ports.AppPlatform
import app.snapsync.ports.AttestResult
import app.snapsync.ports.DeviceIntegrity
import app.snapsync.ports.Proof
import app.snapsync.ports.ProofRefused
import app.snapsync.ports.RenewResult
import kotlin.concurrent.Volatile

/**
 * The honest in-memory [DeviceIntegrity] — the device half of App Attest on an iPhone, or of Keystore key attestation
 * on an Android phone ([platform]), without the hardware.
 *
 * [available] is initial state rather than a constant because it is the one fact that differs between the hosts this
 * double stands in for: `true` in a device's app, **`false` on any simulator**, where App Attest does not exist at
 * all. A composition given `available = false` is refused every proof ([ProofRefused]) — which
 * is exactly what a simulator's App Attest answers.
 *
 * Its proofs have a recognisable shape, which is what the in-memory backends verify in place of the vendor's
 * certificate chain, so they mint only for a proof this double really produced. A fresh key's proof carries
 * `attestation:<handle>:<challenge>` ([MockKeyAttestation.payload]) as its platform carries an attestation: on an
 * iPhone it IS the bytes ([Proof.AppAttest]); on Android it is the leaf of a certificate chain
 * ([MockKeyAttestation.chain], [Proof.AndroidKey]), whose certificates above the leaf the proof summarises. A renewal is
 * `assertion:<handle>:<challenge>` on both.
 *
 * No call counters: a fake's public surface is its port contract plus a constructor taking initial state
 * (gate: `FakeHonestyTest`). A test that needs to observe calls wraps this, or asserts the outcome.
 */
internal class InMemoryDeviceIntegrity(
    private val available: Boolean = true,
    /** The keys the device's Secure Enclave holds — shared by every process face of one device. */
    private val keys: EnclaveKeys = EnclaveKeys(),
    /** The phone whose integrity service this is — what its proofs are. */
    private val platform: AppPlatform = AppPlatform.IOS,
    /** Handles of keys the enclave holds but will not sign with. */
    private val unusable: Set<String> = emptySet(),
    /** The vendor that vouches for a fresh key — not reachable from a device that is offline. */
    private val vendor: AttestationServer = AttestationServer(),
) : DeviceIntegrity {

    /** The platform's service, its call that attests a fresh key, and its call that signs. */
    private val service = when (platform) {
        AppPlatform.IOS -> "App Attest"
        AppPlatform.ANDROID -> "Keystore"
    }
    private val attest = if (platform == AppPlatform.IOS) "$service attestKey" else "$service generateKey"
    private val sign = if (platform == AppPlatform.IOS) "$service generateAssertion" else "$service sign"

    // Refusals are values, as the real service's are (`DeviceIntegrityContract`): an unavailable process has no
    // service to prove WITH, and no key but one this service created can sign.
    override suspend fun attest(challenge: String): AttestResult = when {
        !available -> unavailable()
        !vendor.reachable -> ProofRefused("$attest: the server is unavailable")
        else -> keys.create().let { key -> AttestResult.Ok(fresh(key, MockKeyAttestation.payload(key, challenge))) }
    }

    override suspend fun renew(challenge: String, handle: String): RenewResult = when {
        !available -> unavailable()
        handle in unusable -> ProofRefused("$sign: the secure hardware will not use $handle")
        !keys.holds(handle) -> ProofRefused("$sign: no such key $handle")
        else -> RenewResult.Ok(Proof.Renewal(handle, "assertion:$handle:$challenge".encodeToByteArray()))
    }

    private fun unavailable() = ProofRefused("$service: unsupported in this process")

    private fun fresh(key: String, payload: String): Proof.Attestation = when (platform) {
        AppPlatform.IOS -> Proof.AppAttest(key, payload.encodeToByteArray())
        AppPlatform.ANDROID -> Proof.AndroidKey(key, MockKeyAttestation.chain(payload), MockKeyAttestation.summary)
    }
}

/**
 * The keys a device's Secure Enclave holds: distinct per creation, and there for every process of the device — each
 * on its own thread, so every read and write is [locked].
 */
/** The vendor's attestation server — Apple's App Attest service, Google's — as every process of one device reaches it. */
internal class AttestationServer(@Volatile var reachable: Boolean = true)

internal class EnclaveKeys {
    private val lock = mockLock()
    private var generated = 0
    private val held = mutableSetOf<String>()

    fun <T> locked(block: () -> T): T = lock.locked(block)

    fun create(): String = locked { "in-memory-key-${++generated}".also { held += it } }

    fun holds(handle: String): Boolean = locked { handle in held }

    /** The hardware is another phone's: it holds none of the keys this one made. */
    fun replaced() = locked { held.clear() }

    /** How many keys were ever generated, and the ones held — what the device keeps. */
    fun snapshot(): Pair<Int, List<String>> = locked { generated to held.toList() }

    fun restore(generated: Int, held: List<String>) = locked {
        this.generated = generated
        this.held.addAll(held)
    }
}
