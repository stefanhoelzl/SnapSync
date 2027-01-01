package app.snapsync.data.trust

import app.snapsync.ports.Proof
import app.snapsync.wire.models.AndroidKeyProof
import app.snapsync.wire.models.AppleAppAttestProof
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

class ProofsTest {
    private val first = byteArrayOf(0x30, 0x03, 0x02, 0x01, 0x07)
    private val second = byteArrayOf(0x30, 0x01, 0x05)

    @Test
    fun `an attestation crosses to the mint in its kind - an Android chain one certificate at a time`() {
        assertEquals(
            AndroidKeyProof(chain = listOf(Base64.encode(first), Base64.encode(second))),
            Proofs.wire(Proof.AndroidKey("k", listOf(first, second), summary = null)),
        )
        assertEquals(AppleAppAttestProof("k", Base64.encode(first)), Proofs.wire(Proof.AppAttest("k", first)))
    }
}
