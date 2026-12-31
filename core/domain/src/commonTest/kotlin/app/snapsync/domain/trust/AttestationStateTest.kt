package app.snapsync.domain.trust

import app.snapsync.domain.service.ServiceFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** What the app has learnt of its credential, moved by whole refreshes: begun, then settled by the latest alone. */
class AttestationStateTest {
    private val refused = LatestRefresh.Missed(NoToken.Refused(DeviceRefusal.DEVICE_MODIFIED))

    @Test
    fun `a refresh that begins forgets what the one before it came to`() {
        val first = AttestationState.INITIAL.attempting()
        val settled = first.settled(first.ticket, AttestationHealthVerdict.Unattested, refused)
        assertEquals(AttestationHealthVerdict.Unattested, settled.health)
        assertEquals(refused, settled.latest)

        val second = settled.attempting()
        assertNotEquals(settled.ticket, second.ticket)
        assertEquals(AttestationHealthVerdict.Attested, second.health)
        assertEquals(LatestRefresh.Unsettled, second.latest)
    }

    @Test
    fun `an older refresh that settles late changes nothing`() {
        val older = AttestationState.INITIAL.attempting()
        val newer = older.attempting()
        assertEquals(newer, newer.settled(older.ticket, AttestationHealthVerdict.Unattested, refused))

        val settled = newer.settled(newer.ticket, AttestationHealthVerdict.Attested, LatestRefresh.Held)
        assertEquals(settled, settled.settled(older.ticket, AttestationHealthVerdict.Unattested, refused))
    }

    @Test
    fun `only a refusal names a refusal and only a failed service names a fault`() {
        val failed = LatestRefresh.Missed(NoToken.ServiceFailed(ServiceFault.UPDATING))
        assertEquals(DeviceRefusal.DEVICE_MODIFIED, refused.refusal)
        assertNull(refused.fault)
        assertEquals(ServiceFault.UPDATING, failed.fault)
        assertNull(failed.refusal)
        for (other in listOf(LatestRefresh.Unsettled, LatestRefresh.Held, LatestRefresh.Missed(NoToken.NoVerdict))) {
            assertNull(other.refusal, "$other")
            assertNull(other.fault, "$other")
        }
    }

    @Test
    fun `every answer of the issuer says why it left no token`() {
        val expected = mapOf(
            TokenIssuance.Refused(DeviceRefusal.DEVICE_MODIFIED, "certificate") to
                NoToken.Refused(DeviceRefusal.DEVICE_MODIFIED),
            TokenIssuance.NoAnswer(ServiceFault.TROUBLE) to NoToken.ServiceFailed(ServiceFault.TROUBLE),
            TokenIssuance.Minted(BearerToken("t", expiry = null)) to NoToken.NoVerdict,
            TokenIssuance.ChallengeStale to NoToken.NoVerdict,
            TokenIssuance.NotAttested to NoToken.NoVerdict,
            TokenIssuance.ProofFailed to NoToken.NoVerdict,
        )
        assertEquals(expected, expected.mapValues { (issuance, _) -> NoToken.of(issuance) })
    }
}
