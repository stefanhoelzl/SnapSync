@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.data.network

import app.snapsync.data.foreground.AppForeground
import app.snapsync.domain.network.NetworkAccess
import app.snapsync.domain.network.NetworkCost
import app.snapsync.domain.network.NetworkNotice
import app.snapsync.domain.network.NetworkReturn
import app.snapsync.domain.network.NetworkSighting
import app.snapsync.mock.ClockMock
import app.snapsync.mock.NetworkMock
import app.snapsync.ports.NetworkMonitor
import app.snapsync.query.network.ShownNetworkStatusQuery
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import app.snapsync.ports.NetworkAccess as PortAccess

/** What the member is told about the network, and the operating system's reading in the domain's words. */
class NetworkStatusTest {

    @Test
    fun `what is told is shown, a shown missing network's return is announced once, and unwatched announces none`() =
        runTest {
            val status = NetworkStatus()
            val query = ShownNetworkStatusQuery(status)
            val returns = mutableListOf<Unit>()
            backgroundScope.launch { status.returned.collect { returns += it } }
            runCurrent()

            assertEquals(NetworkNotice.GRACE, status.waitBefore(told(NetworkAccess.Offline)))
            assertEquals(NetworkReturn.UNCHANGED, status.tell(told(NetworkAccess.Offline)))
            assertEquals(NetworkAccess.Offline, query.access.value)

            assertEquals(NetworkReturn.RETURNED, status.tell(told(NetworkAccess.Online(NetworkCost.UNRESTRICTED))))
            runCurrent()
            assertEquals(1, returns.size)

            status.tell(told(NetworkAccess.Blocked))
            assertEquals(Duration.ZERO, status.waitBefore(NetworkSighting.NotWatched), "leaving hides it at once")
            status.tell(NetworkSighting.NotWatched)
            runCurrent()
            assertEquals(NetworkAccess.Online(NetworkCost.UNRESTRICTED), query.access.value)
            assertEquals(1, returns.size, "leaving is no return")
        }

    @Test
    fun `the readings are the port's, in the domain's words`() = runTest {
        val network = NetworkMock()
        val readings = NetworkReadings(network.port())
        val seen = mutableListOf<NetworkAccess>()
        for (access in listOf(PortAccess.Online(true), PortAccess.Offline, PortAccess.Blocked)) {
            network.access = access
            seen += readings.watch().first()
        }
        assertEquals(
            listOf(NetworkAccess.Online(NetworkCost.RESTRICTED), NetworkAccess.Offline, NetworkAccess.Blocked),
            seen,
        )
    }

    @Test
    fun `the monitor runs only while the app is in front, and leaving is one more sighting`() = runTest {
        val port = CountedMonitor()
        val foreground = AppForeground(ClockMock().port())
        val seen = mutableListOf<NetworkSighting>()
        backgroundScope.launch { NetworkSightings(NetworkReadings(port), foreground).watch().collect { seen += it } }
        runCurrent()
        assertEquals(0, port.running, "nothing is watched before the app is first in front")

        foreground.entered()
        runCurrent()
        assertEquals(1, port.running)

        foreground.left()
        runCurrent()
        assertEquals(0, port.running, "the monitor outlived the front")
        assertEquals(
            listOf(NetworkSighting.NotWatched, told(NetworkAccess.Offline), NetworkSighting.NotWatched),
            seen,
        )
    }

    private fun told(access: NetworkAccess) = NetworkSighting.Reading(access)

    /** A monitor reading no network, which knows how many collections run it. */
    private class CountedMonitor : NetworkMonitor {
        var running = 0

        override fun watch() = flow {
            running++
            try {
                emit(PortAccess.Offline)
                awaitCancellation()
            } finally {
                running--
            }
        }
    }
}
