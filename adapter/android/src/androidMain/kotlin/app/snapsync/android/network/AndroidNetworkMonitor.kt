package app.snapsync.android.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.NetworkMonitor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The Android [NetworkMonitor]: the app's DEFAULT network, as `ConnectivityManager`'s default-network callback reports
 * it, and whether the platform blocks it for this app.
 *
 * Two platform facts shape it:
 *  - A default network arrives as `onAvailable` followed by `onBlockedStatusChanged`, on registration as on every
 *    change of network — so a reading is published at the BLOCKED STATUS, never at `onAvailable`, which would open a
 *    blocked network with a moment of [NetworkAccess.Online].
 *  - With no network at all, nothing calls back. Absence is therefore read once at registration, from the active
 *    network's info: `activeNetwork` alone cannot tell absence from a block (it answers `null` for both), while the
 *    info of a blocked network is present and reads `BLOCKED`. Deprecated, but the one synchronous read that tells
 *    them apart.
 *
 * Both measured on the API 36 emulator, 2026-10-03 (`NetworkMonitorContract`'s BLOCKED clause fails without either):
 * with this package denied by the `OEM_DENY_3` firewall chain, `activeNetwork` is `null`, the info reads `BLOCKED`,
 * and the callback still delivers the network — `onAvailable` first, then `onBlockedStatusChanged(true)`; in airplane
 * mode `activeNetwork` and the info are both `null` and nothing calls back.
 *
 * Restricted is a METERED default network — cellular, a hotspot, a Wi-Fi the person marked
 * metered — or any network while Data Saver is in force for this app:
 *  - Metered is "not `NOT_METERED`". A carrier network marked `TEMPORARILY_NOT_METERED` stays metered, because that is
 *    how Android schedules every held transfer: DownloadManager holds a download as a JobScheduler job of
 *    `NETWORK_TYPE_UNMETERED`, which JobScheduler matches by the `NOT_METERED` bit alone (AOSP `DownloadInfo`,
 *    `ConnectivityController.isStrictSatisfied`, `NetworkCapabilities.satisfiedByNetCapabilities`; read 2026-11-07), and
 *    the capability's own documentation tells apps to use `NOT_METERED`.
 *  - Data Saver is the platform's one switch for the whole phone. On an unmetered Wi-Fi it changes no capability and
 *    blocks nothing (measured on the API 36 emulator, 2026-10-03), so it is read on its own: `restrictBackgroundStatus`
 *    `ENABLED`. `WHITELISTED` — the member allowed SnapSync unrestricted data — holds nothing. It is read again at every
 *    capability change, and a change of it is heard as `ACTION_RESTRICT_BACKGROUND_CHANGED`, which reaches only a
 *    registered receiver. Measured on the API 36 emulator, 2026-11-07, switched from the shell: the status answers
 *    `ENABLED`, `WHITELISTED` and `DISABLED` as switched, and the broadcast reached a receiver in a process with no
 *    activity (an instrumented one). Whether it reaches a cached process is not measured; the re-read at every
 *    capability change and at every new collection bounds a missed one.
 *
 * Capabilities arrive between `onAvailable` and `onBlockedStatusChanged`, so the first reading already carries them; a
 * later change — a metered override lifted in place, Data Saver switched — publishes again.
 *
 * A block is anything the platform withholds the network for: Data Saver or a background restriction while the app is
 * in the background, a firewall chain an OEM's per-app switch sets. Each collection registers its own callback and
 * unregisters it on cancellation.
 */
class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivity: ConnectivityManager =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val dataSaver = DataSaverStatus(context)

    override fun watch(): Flow<NetworkAccess> = callbackFlow {
        val reading = DefaultNetworkReading(dataSaver = dataSaver.inForce())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = reading.available(network)

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                reading.dataSaver(dataSaver.inForce())
                reading.capabilities(network, capabilities.isMetered())?.let { trySend(it) }
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                reading.blocked(network, blocked)?.let { trySend(it) }
            }

            override fun onLost(network: Network) {
                reading.lost(network)?.let { trySend(it) }
            }
        }
        val dataSaverChanges =
            launch { dataSaver.watch().collect { inForce -> reading.dataSaver(inForce)?.let(::trySend) } }
        connectivity.registerDefaultNetworkCallback(callback)
        @Suppress("DEPRECATION")
        if (connectivity.activeNetworkInfo == null) reading.absent()?.let { trySend(it) }
        awaitClose {
            connectivity.unregisterNetworkCallback(callback)
            dataSaverChanges.cancel()
        }
    }.distinctUntilChanged()
}

/**
 * One collection's view of the default network, fed from the platform's callback thread and the collector's: each
 * input answers the access to publish, or `null` when there is nothing new to say.
 */
internal class DefaultNetworkReading(private var dataSaver: Boolean = false) {
    private var network: Network? = null
    private var published = false
    private var metered = false

    /** The current network's block status once the platform has told it; until then nothing is published for it. */
    private var blocked: Boolean? = null

    private val online get() = NetworkAccess.Online(restricted = metered || dataSaver)

    @Synchronized
    fun available(network: Network) {
        this.network = network
        metered = false
        blocked = null
    }

    @Synchronized
    fun capabilities(network: Network, metered: Boolean): NetworkAccess? {
        if (network != this.network) return null
        this.metered = metered
        // Before the block status the network is not yet published: the status reading carries this value.
        return if (blocked == false) online.also { published = true } else null
    }

    /** Data Saver read again: a published, unblocked network is published again with it; otherwise nothing is new. */
    @Synchronized
    fun dataSaver(inForce: Boolean): NetworkAccess? {
        dataSaver = inForce
        return if (network != null && blocked == false) online.also { published = true } else null
    }

    @Synchronized
    fun blocked(network: Network, blocked: Boolean): NetworkAccess? {
        if (network != this.network) return null
        this.blocked = blocked
        published = true
        return if (blocked) NetworkAccess.Blocked else online
    }

    @Synchronized
    fun lost(network: Network): NetworkAccess? {
        if (network != this.network) return null
        this.network = null
        blocked = null
        published = true
        return NetworkAccess.Offline
    }

    /** No network at registration — unless the callback has already told a newer truth. */
    @Synchronized
    fun absent(): NetworkAccess? = if (published || network != null) {
        null
    } else {
        NetworkAccess.Offline.also {
            published = true
        }
    }
}

/**
 * Metered as the platform's own transfer scheduling reads it: not `NOT_METERED`. A temporarily unmetered network is
 * metered ([AndroidNetworkMonitor]'s KDoc says why).
 */
private fun NetworkCapabilities.isMetered(): Boolean = meteredBy(::hasCapability)

/** [isMetered] over a capability lookup — the platform's capabilities cannot be built outside the platform. */
internal fun meteredBy(hasCapability: (Int) -> Boolean): Boolean =
    !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

/**
 * The unrestricted network, waited for: [await] returns once the phone's default network is unmetered, Data Saver does
 * not hold this app, and the network is not withheld from it — what an upload held to unrestricted networks waits for
 * before it sends a byte.
 */
internal class UnrestrictedNetwork(context: Context) {
    private val monitor = AndroidNetworkMonitor(context)

    suspend fun await() {
        monitor.watch().first { it == NetworkAccess.Online(restricted = false) }
    }
}
