package app.snapsync.domain.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration

/** Slow to warn, instant to clear (decision record `changes/tell-when-offline`, D2, D4). */
class NetworkNoticeTest {

    private val online = NetworkNotice(NetworkAccess.Online(restricted = false))
    private val offline = NetworkNotice(NetworkAccess.Offline)

    @Test
    fun `a network going missing is told only after the grace, everything else at once`() {
        assertEquals(NetworkNotice.GRACE, online.waitBefore(told(NetworkAccess.Offline)))
        assertEquals(NetworkNotice.GRACE, online.waitBefore(told(NetworkAccess.Blocked)))
        assertEquals(Duration.ZERO, online.waitBefore(told(NetworkAccess.Online(restricted = true))))
        // A changed cause while a notice already shows, and the return.
        assertEquals(Duration.ZERO, offline.waitBefore(told(NetworkAccess.Blocked)))
        assertEquals(Duration.ZERO, offline.waitBefore(told(NetworkAccess.Online(restricted = false))))
        assertEquals(Duration.ZERO, NetworkNotice(NetworkAccess.Blocked).waitBefore(told(NetworkAccess.Offline)))
    }

    @Test
    fun `only a shown missing network coming back is the return`() {
        val blocked = NetworkNotice(NetworkAccess.Blocked)
        assertEquals(NetworkReturn.RETURNED, offline.returns(told(NetworkAccess.Online(restricted = true))))
        assertEquals(NetworkReturn.RETURNED, blocked.returns(told(NetworkAccess.Online(false))))
        assertEquals(NetworkReturn.UNCHANGED, offline.returns(told(NetworkAccess.Blocked)))
        assertEquals(NetworkReturn.UNCHANGED, blocked.returns(told(NetworkAccess.Offline)))
        assertEquals(NetworkReturn.UNCHANGED, online.returns(told(NetworkAccess.Online(restricted = true))))
        assertEquals(NetworkReturn.UNCHANGED, online.returns(told(NetworkAccess.Offline)))
    }

    @Test
    fun `a reading is told as it is, and an app that is away hides the notice at once - which is no return`() {
        assertEquals(NetworkNotice(NetworkAccess.Blocked), NetworkNotice.of(told(NetworkAccess.Blocked)))

        assertEquals(Duration.ZERO, offline.waitBefore(NetworkSighting.NotWatched))
        assertEquals(NetworkReturn.UNCHANGED, offline.returns(NetworkSighting.NotWatched))
        assertEquals(NetworkNotice.HIDDEN, NetworkNotice.of(NetworkSighting.NotWatched))
        assertEquals(NetworkAccess.Online(restricted = false), NetworkNotice.HIDDEN.shown)
    }

    private fun told(access: NetworkAccess) = NetworkSighting.Reading(access)
}
