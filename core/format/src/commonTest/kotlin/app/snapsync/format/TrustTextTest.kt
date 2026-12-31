package app.snapsync.format

import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.domain.trust.TokenIssuance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The token's text, and the body of a refused attestation. */
class TrustTextTest {
    @Test
    fun `a token carries its expiry, and one of another shape none`() {
        val token = TokenText.parse("D.1800000000.sig")
        assertEquals("D.1800000000.sig", token.secret)
        assertEquals(1_800_000_000L, token.expiry?.at?.epochSeconds)
        for (other in listOf("a.b.c", "T", "")) assertNull(TokenText.parse(other).expiry, "'$other'")
    }

    @Test
    fun `a refusal names its reason and its diagnostic code`() {
        assertEquals(
            TokenIssuance.Refused(DeviceRefusal.DEVICE_MODIFIED, detail = null),
            RefusalText.parse("attestation rejected: device-modified"),
        )
        assertEquals(
            TokenIssuance.Refused(DeviceRefusal.APP_NOT_GENUINE, detail = null),
            RefusalText.parse("attestation rejected: app-not-genuine\n"),
        )
        assertEquals(
            TokenIssuance.Refused(DeviceRefusal.DEVICE_UNVERIFIABLE, detail = "certificate"),
            RefusalText.parse("attestation rejected: device-unverifiable (certificate)"),
        )
    }

    @Test
    fun `an unknown or absent reason is the default that accuses no one`() {
        val unverifiable = TokenIssuance.Refused(DeviceRefusal.DEVICE_UNVERIFIABLE, detail = null)
        assertEquals(unverifiable, RefusalText.parse("attestation rejected: tpm-missing"))
        assertEquals(unverifiable, RefusalText.parse("unattested"))
        assertEquals(unverifiable, RefusalText.parse("attestation rejected: device-unverifiable ()"))
    }
}
