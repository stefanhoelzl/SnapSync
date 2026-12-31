package app.snapsync.data.trust

import app.snapsync.ports.Proof
import app.snapsync.ports.ProofFormat
import app.snapsync.wire.models.AndroidKeyProof
import app.snapsync.wire.models.AppleAppAttestProof
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ProofsTest {
    private val first = byteArrayOf(0x30, 0x03, 0x02, 0x01, 0x07)
    private val second = byteArrayOf(0x30, 0x01, 0x05)

    @Test
    fun `a proof crosses to the mint in its format - an Android chain one certificate at a time`() {
        val android = assertIs<AndroidKeyProof>(Proofs.wire(Proof("k", ProofFormat.ANDROID_KEY, first + second)))
        assertEquals(listOf(Base64.encode(first), Base64.encode(second)), android.chain)
        assertEquals(
            AppleAppAttestProof("k", Base64.encode(first)),
            Proofs.wire(Proof("k", ProofFormat.APP_ATTEST, first)),
        )
        assertNull(
            Proofs.wire(Proof("k", ProofFormat.ANDROID_KEY, byteArrayOf(0x30))),
            "never sent as fewer certificates",
        )
    }
}
