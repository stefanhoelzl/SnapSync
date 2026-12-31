package app.snapsync.data.network

import app.snapsync.data.foreground.AppForeground
import app.snapsync.domain.foreground.InFront
import app.snapsync.domain.network.NetworkSighting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The network as the app sees it over its comings and goings: the platform's [readings] while the app is in front, and
 * [NetworkSighting.NotWatched] while it is away — the platform's monitor runs only for the first, because where the app
 * is decides it, and nothing else can start or stop it.
 */
class NetworkSightings(private val readings: NetworkReadings, private val foreground: AppForeground) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun watch(): Flow<NetworkSighting> = foreground.inFront.flatMapLatest { now ->
        when (now) {
            InFront.IN_FRONT -> readings.watch().map { NetworkSighting.Reading(it) }
            InFront.AWAY -> flowOf(NetworkSighting.NotWatched)
        }
    }
}
