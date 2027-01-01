package app.snapsync.attest

import app.snapsync.ports.ProofRefused
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSData
import platform.Foundation.NSError
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * App Attest where it is **not** available (capability `privacy-security`).
 *
 * The successful ceremony is out of reach here and always will be: `DCAppAttestService.isSupported`
 * is false on a simulator, and the real attestation is anchored to a Secure Enclave key a simulator
 * does not have. That half of the capability is evidenced on device.
 *
 * That an unavailable service refuses — not a hang, not an invented proof — is `DeviceIntegrityContract`'s,
 * run live on this host by `AttestContractTest`. What stays here is this adapter's own diagnostic: WHICH step refused,
 * with the platform's domain and code, which no other implementation of the port need spell alike. A silent hang
 * would park the caller until a watchdog killed it; a refusal without the platform's code would be undiagnosable.
 */
class IosDeviceIntegrityTest {

    private val integrity = IosDeviceIntegrity()

    @Test
    fun `a fresh proof on an unavailable service names the key generation and the platform's own error`() {
        val refused = assertIs<ProofRefused>(runBlocking { integrity.attest("challenge") })

        assertTrue(
            refused.reason.startsWith("App Attest generateKey:"),
            "the step must be named — three calls share this error shape: ${refused.reason}",
        )
        assertTrue(
            "domain=" in refused.reason && "code=" in refused.reason,
            "the platform's domain and code are the only diagnosis available: ${refused.reason}",
        )
    }

    // The `attestKey` step's own label is reachable only after a key was generated, which no simulator does; the
    // device recording (`DeviceIntegrity@IOS_DEVICE_APP.rec`) holds that call.

    @Test
    fun `a proof by an unusable handle names the assertion step`() {
        val refused = assertIs<ProofRefused>(runBlocking { integrity.renew("challenge", "no-such-key") })

        assertTrue(
            refused.reason.startsWith("App Attest generateAssertion:"),
            "the assertion is the cheap renewal path and must be distinguishable in a log: ${refused.reason}",
        )
    }

    /**
     * What a refusal carries: answered here by a fake service at the adapter's own seam, for the codes (`DCError.h`) no
     * host produces on request. An unsupported service is also observed live (this host, above), and `invalidKey` in the
     * device recording.
     */
    @Test
    fun `a refusal carries the platform's own code - an answer of neither a value nor an error is one too`() =
        runBlocking {
            (0L..4L).forEach { code ->
                val integrity = IosDeviceIntegrity(RefusingAppAttest(code))
                val attested = assertIs<ProofRefused>(integrity.attest("challenge"), "code $code")
                val renewed = assertIs<ProofRefused>(integrity.renew("challenge", "key"), "code $code")
                assertTrue("code=$code" in attested.reason, attested.reason)
                assertTrue("code=$code" in renewed.reason, renewed.reason)
            }
            assertIs<ProofRefused>(IosDeviceIntegrity(RefusingAppAttest(null)).attest("challenge"))
            Unit
        }
}

/** App Attest refusing every call with `DCError` `code` — or, for `null`, with neither a value nor an error. */
private class RefusingAppAttest(code: Long?) : AppAttestApi {
    private val error = code?.let { NSError.errorWithDomain("com.apple.devicecheck.error", it, null) }

    override fun generateKey(completion: (String?, NSError?) -> Unit) = completion(null, error)

    override fun attestKey(keyId: String, clientDataHash: NSData, completion: (NSData?, NSError?) -> Unit) =
        completion(null, error)

    override fun generateAssertion(keyId: String, clientDataHash: NSData, completion: (NSData?, NSError?) -> Unit) =
        completion(null, error)
}
