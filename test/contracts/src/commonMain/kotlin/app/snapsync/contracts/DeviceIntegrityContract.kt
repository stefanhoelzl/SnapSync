package app.snapsync.contracts

import app.snapsync.ports.AttestResult
import app.snapsync.ports.DeviceIntegrity
import app.snapsync.ports.Proof
import app.snapsync.ports.ProofRefused
import app.snapsync.ports.RenewResult
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The states a [DeviceIntegrity] can be found in, as far as a clause cares. */
enum class DeviceIntegrityState {
    /** No integrity service in this process: a simulator, or an Android process without the Keystore. */
    UNAVAILABLE,

    /** The app process on a device: the Secure Enclave (or Keystore) and the vendor's attestation service are there. */
    AVAILABLE,

    /**
     * An available service holding a key under [DeviceIntegrityContract.unusableHandle] that it refuses to sign with —
     * entered by the binding, through the platform, before the clause runs.
     */
    UNUSABLE_KEY,

    /**
     * An available service whose vendor cannot be reached — the device offline — on a platform whose fresh attestation
     * is the vendor's to issue (Apple's App Attest server).
     */
    VENDOR_UNREACHABLE,
}

/**
 * What the device's integrity service promises (`docs/contracts.md`, "Port contracts" — this list IS the port's
 * specification).
 *
 * The point of the refusal clauses is that a refusal is a **value**, never a hang, never a throw and never an invented
 * proof: `AttestationIssuer` reduces any [ProofRefused] to "no fresh token", and it cannot reduce a coroutine that
 * never resumes. The ceremony clause holds what the app needs from an available service — a fresh proof that names a
 * new key, which then signs cheaply. Whether the vendor's bytes VERIFY is the backend's business, proven against a
 * real Apple fixture in `api/test/attest.test.ts`; a device recording masks them (they are a credential).
 *
 * Every input is deterministic — the challenge and the handles derive from the clause id — so a device recording
 * replays against the same calls in CI.
 */
object DeviceIntegrityContract : Contract<DeviceIntegrityState, DeviceIntegrity>("DeviceIntegrity") {

    fun challenge(clauseId: String) = "challenge:$clauseId"

    private fun unknownHandle(clauseId: String) = "unknown-key:$clauseId"

    /** The handle a binding entering [DeviceIntegrityState.UNUSABLE_KEY] holds its unusable key under. */
    fun unusableHandle(clauseId: String) = "unusable-key:$clauseId"

    /** What an attestation is made of: Apple's one object, or the key's certificates — never none. */
    private fun attested(proof: Proof.Attestation): List<ByteArray> = when (proof) {
        is Proof.AppAttest -> listOf(proof.attestation)
        is Proof.AndroidKey -> proof.certificates.also {
            assertTrue(it.isNotEmpty(), "a chain holds its leaf at least")
        }
    }

    override val clauses = clauses {

        clause(
            "AN_UNAVAILABLE_SERVICE_REFUSES_A_FRESH_PROOF",
            DeviceIntegrityState.UNAVAILABLE,
            covers = cells {
                on<DeviceIntegrity>().answers(DeviceIntegrity::attest).with(ProofRefused::class)
            },
        ) { integrity ->
            val refused = assertIs<ProofRefused>(
                integrity.attest(challenge("AN_UNAVAILABLE_SERVICE_REFUSES_A_FRESH_PROOF")),
            )
            assertTrue(refused.reason.isNotBlank(), "a refusal carries a diagnosis")
        }

        clause(
            "AN_UNAVAILABLE_SERVICE_REFUSES_A_RENEWAL_PROOF",
            DeviceIntegrityState.UNAVAILABLE,
            covers = cells {
                on<DeviceIntegrity>().answers(DeviceIntegrity::renew).with(ProofRefused::class)
            },
        ) { integrity ->
            val id = "AN_UNAVAILABLE_SERVICE_REFUSES_A_RENEWAL_PROOF"
            assertIs<ProofRefused>(integrity.renew(challenge(id), unknownHandle(id)))
        }

        clause(
            "A_FRESH_PROOF_NAMES_A_KEY_THAT_THEN_SIGNS",
            DeviceIntegrityState.AVAILABLE,
            covers = cells {
                on<DeviceIntegrity> {
                    answers(DeviceIntegrity::attest).with(AttestResult.Ok::class)
                    answers(DeviceIntegrity::renew).with(RenewResult.Ok::class)
                }
            },
        ) { integrity ->
            val challenge = challenge("A_FRESH_PROOF_NAMES_A_KEY_THAT_THEN_SIGNS")
            val fresh = assertIs<AttestResult.Ok>(integrity.attest(challenge)).proof
            assertTrue(fresh.handle.isNotBlank(), "a fresh proof names the key it created")
            assertTrue(attested(fresh).all { it.isNotEmpty() }, "an attestation is bytes")
            val renewal = assertIs<RenewResult.Ok>(integrity.renew(challenge, fresh.handle)).proof
            assertEquals(fresh.handle, renewal.handle, "a renewal proof is by the key it was asked for")
            assertTrue(renewal.signature.isNotEmpty(), "an assertion by the attested key is bytes")
        }

        clause(
            "AN_UNKNOWN_KEY_CANNOT_SIGN",
            DeviceIntegrityState.AVAILABLE,
            covers = cells {
                on<DeviceIntegrity>().answers(DeviceIntegrity::renew).with(ProofRefused::class)
            },
        ) { integrity ->
            val id = "AN_UNKNOWN_KEY_CANNOT_SIGN"
            assertIs<ProofRefused>(integrity.renew(challenge(id), unknownHandle(id)))
        }

        clause(
            "A_KEY_THE_PLATFORM_WILL_NOT_USE_IS_REFUSED",
            DeviceIntegrityState.UNUSABLE_KEY,
            covers = cells {
                on<DeviceIntegrity>().answers(DeviceIntegrity::renew).with(ProofRefused::class)
            },
        ) { integrity ->
            val id = "A_KEY_THE_PLATFORM_WILL_NOT_USE_IS_REFUSED"
            val refused = assertIs<ProofRefused>(integrity.renew(challenge(id), unusableHandle(id)))
            assertTrue(refused.reason.isNotBlank(), "a refusal carries a diagnosis")
        }

        clause(
            "VENDOR_UNREACHABLE_A_FRESH_PROOF_IS_REFUSED",
            DeviceIntegrityState.VENDOR_UNREACHABLE,
            covers = cells {
                on<DeviceIntegrity>().answers(DeviceIntegrity::attest).with(ProofRefused::class)
            },
        ) { integrity ->
            // The service is there and the key is new; only the vendor that vouches for it cannot be asked.
            val refused = assertIs<ProofRefused>(integrity.attest(challenge("VENDOR_UNREACHABLE")))
            assertTrue(refused.reason.isNotBlank(), "a refusal carries a diagnosis")
        }
    }
}
