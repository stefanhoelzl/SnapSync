package app.snapsync.levers

import kotlinx.rpc.annotations.Rpc
import kotlinx.rpc.descriptor.serviceDescriptorOf
import kotlinx.rpc.internal.utils.ExperimentalRpcApi
import kotlinx.serialization.Serializable

/**
 * **The build itself**, where the channel may play another: the marketing version it declares on every request, and the
 * store page it names, the platform it is for, and how it creates events.
 */
@Rpc
interface BuildLevers {
    /** The build declares [version] on every request from now on — an old build, or an update. */
    suspend fun declare(version: String)

    /** The version the build declares now. */
    suspend fun declared(): String?

    /**
     * The build names the store called [name] at [url] — a build listed in another store — or, both omitted, carries
     * no store page at all, as an Android build does until its listing is public. A build's constant, so the app reads
     * it at its next launch (`host.relaunch`). Honoured only where the build is a mock: a device's build is its
     * bundle's.
     */
    suspend fun store(name: String? = null, url: String? = null)

    /**
     * The build is for [platform] — an iPhone unless played otherwise — and so is everything that follows from it: the
     * device's integrity service proves as that platform's does (App Attest's proof, or Keystore's certificate chain).
     * A build's constant, so the app reads it at its next launch (`host.relaunch`). Honoured only where the build is a
     * mock: a device's build is its bundle's.
     */
    suspend fun platform(platform: PlayedPlatform)

    /**
     * The build creates its events as [stored] says: `ENCRYPTED` unless played otherwise, `PLAIN` as every shipped build
     * does until encrypted creation is re-enabled (`PENDING_CLEANUPS.md`). A build's constant, so the app reads it at
     * its next launch (`host.relaunch`). An app host refuses it: there the launch's adapter choice says it
     * (`adapters.choose`, `new-events=plain`).
     */
    suspend fun newEvents(stored: PlayedNewEvents)

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<BuildLevers>(
        BuildLevers::class,
        "build",
        setOf(LeverNeed.VERSION_SETTABLE),
        { serviceDescriptorOf() },
    )
}

/** The phone a build is for, as [BuildLevers.platform] plays it. */
@Serializable
enum class PlayedPlatform { IOS, ANDROID }

/** How a build creates events, as [BuildLevers.newEvents] plays it. */
@Serializable
enum class PlayedNewEvents { PLAIN, ENCRYPTED }
