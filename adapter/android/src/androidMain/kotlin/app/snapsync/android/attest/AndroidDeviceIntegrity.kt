package app.snapsync.android.attest

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.snapsync.ports.AttestResult
import app.snapsync.ports.DeviceIntegrity
import app.snapsync.ports.Proof
import app.snapsync.ports.ProofRefused
import app.snapsync.ports.RenewResult
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/**
 * The Android [DeviceIntegrity]: Android Keystore **key attestation**, the counterpart of App Attest
 * (`api/src/android-attest.ts` is its verifier).
 *
 * - **A fresh proof** creates an EC P-256 signing key in the Keystore whose attestation challenge is the SHA-256 of the
 *   server's challenge — the port's challenge crosses as a string and this adapter hashes it, as the iOS one does — and
 *   answers the key's certificate chain, leaf first ([Proof.AndroidKey]). The handle is
 *   the key's Keystore alias, new per attestation: the backend reads nothing from it.
 * - **A fresh proof also carries a summary of that chain** ([summarise]) for the operator — never sent to the backend.
 * - **A renewal** signs the challenge's UTF-8 bytes with that key (SHA256withECDSA, DER) — local work, no network.
 *
 * The key never leaves the Keystore and needs no user authentication, so any wake may renew. Which hardware holds it
 * (TEE, or none on an emulator — the chain then ends at the AOSP software root) is the attestation's to report and the
 * backend's to judge; this adapter asks for no particular one. A key of an attestation the backend refused, or of one
 * superseded by a re-attestation, stays in the Keystore: nothing names it again, and the count is bounded by how often
 * the device attests.
 *
 * Every refusal is a value (the port's contract), a [ProofRefused] naming what the Keystore said: a handle under which it
 * holds no private key, and a Keystore that is not there or cannot generate, attest or sign — the platform's
 * `GeneralSecurityException`, or its `ProviderException` from a generation the hardware refused.
 */
class AndroidDeviceIntegrity : DeviceIntegrity {

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    override suspend fun attest(challenge: String): AttestResult = orRefused({ it }) { attested(challenge) }

    override suspend fun renew(challenge: String, handle: String): RenewResult =
        orRefused({ it }) { signed(handle, challenge) }

    /** [prove]'s answer, or the refusal a Keystore failure amounts to. */
    private inline fun <R> orRefused(refused: (ProofRefused) -> R, prove: () -> R): R = try {
        prove()
    } catch (e: GeneralSecurityException) {
        refused(failed(e))
    } catch (e: ProviderException) {
        refused(failed(e))
    } catch (e: IOException) {
        // `KeyStore.load` declares it; the Keystore daemon unreachable.
        refused(failed(e))
    }

    private fun failed(e: Exception) = ProofRefused("Keystore: ${e::class.simpleName}: ${e.message}")

    private fun attested(challenge: String): AttestResult {
        val alias = "$ALIAS_PREFIX${UUID.randomUUID()}"
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(sha256(challenge))
                    .build(),
            )
        }.generateKeyPair()
        val chain = keyStore().getCertificateChain(alias)
        if (chain.isNullOrEmpty()) {
            return ProofRefused(
                "Keystore attested no certificate chain for $alias",
            )
        }
        // The summary rides beside the certificates, for a report the user may send if the backend refuses them; the backend
        // never sees it.
        return AttestResult.Ok(Proof.AndroidKey(alias, chain.map { it.encoded }, summary = summarise(chain)))
    }

    private fun signed(alias: String, challenge: String): RenewResult {
        val key = keyStore().getKey(alias, null) as? PrivateKey
            ?: return ProofRefused("the Keystore holds no private key '$alias'")
        val signature = Signature.getInstance(SIGNATURE).apply {
            initSign(key)
            update(challenge.encodeToByteArray())
        }.sign()
        return RenewResult.Ok(Proof.Renewal(alias, signature))
    }

    private fun sha256(challenge: String): ByteArray = MessageDigest.getInstance(
        "SHA-256",
    ).digest(challenge.encodeToByteArray())

    companion object {
        /** Every attested key's alias starts so — runtime identity, beside the secure store's own key. */
        const val ALIAS_PREFIX = "app.snapsync.attest."

        private const val KEYSTORE = "AndroidKeyStore"
        private const val CURVE = "secp256r1"
        private const val SIGNATURE = "SHA256withECDSA"
    }
}
