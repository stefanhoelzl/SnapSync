package app.snapsync.levers

import kotlinx.rpc.annotations.Rpc
import kotlinx.rpc.descriptor.serviceDescriptorOf
import kotlinx.rpc.internal.utils.ExperimentalRpcApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The operating system as the app meets it (`docs/control-channel.md`, "Typed services"): what it delivers to the app's
// entry points, what only an operating system that is PLAYED can do (its expiry), the upload extension's invocations,
// and what each of its systems recorded of the app. A delivery that hands the app a live completion handler crosses no
// wire, so the services name the delivery and the host hands the handler over.

/**
 * **The operating system's deliveries to the app's entry points** — each the delivery the iOS shell's entry point of the
 * same name receives, and Android's counterpart. Every host serves it: each delivery goes through the system that makes
 * it — its mock where the host's app runs over one, the platform's own adapter where the system is real.
 *
 * A delivery the operating system hands a completion handler ([silentPush], [pushCarrying], [backgroundTask],
 * [backgroundTransfers]) answers once it is delivered; the app's release of the handler is the world's [WorldEvent.CompletionReleased]. A
 * caller on a host with no event stream — a device — passes `awaitRelease` `true`, and the call answers once the app
 * released it, with how long it held it.
 */
@Rpc
interface OsLevers {
    /** The app became active. */
    suspend fun foreground()

    /** The app is leaving the active state. */
    suspend fun background()

    /** The push service issued this device [token] (hex). */
    suspend fun pushToken(token: String)

    /** The push service could not issue a token, for [description]. */
    suspend fun pushTokenFailure(description: String)

    /** A running app was handed [url] as a Universal Link. */
    suspend fun continueLink(url: String)

    /**
     * A silent push arrived naming [event] — omitted, a push naming none — and announcing the union position [announced]:
     * omitted, the position the host's mocked backend last announced for it, or none where the backend is real.
     */
    suspend fun silentPush(event: String? = null, announced: Long? = null, awaitRelease: Boolean? = null): Released?

    /**
     * A silent push arrived carrying [payload], a JSON object, in place of what the backend sends: each value as the
     * platform hands it over — a text, a number — so one naming no event, or a position that is none, can be played.
     */
    suspend fun pushCarrying(payload: String, awaitRelease: Boolean? = null): Released?

    /** The operating system launched the scheduled background task [identifier] (the platform's own task identifier). */
    suspend fun backgroundTask(identifier: String, awaitRelease: Boolean? = null): Released?

    /** The operating system relaunched the app for the background transfer session [identifier]'s events. */
    suspend fun backgroundTransfers(identifier: String, awaitRelease: Boolean? = null): Released?

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<OsLevers>(OsLevers::class, "os", emptySet(), { serviceDescriptorOf() })
}

/**
 * The app released a completion handler the operating system handed it, [heldMs] after it was handed over, with what
 * the device held [atRelease] — read on the releasing thread, so "released after the wake's own work" is a statement
 * about that instant.
 */
@Serializable
data class Released(val heldMs: Long, val atRelease: AtRelease)

/**
 * What the device held the instant the app released a completion handler — each `null` where the system that holds it
 * is the platform's on this launch, and keeps its own counsel.
 */
@Serializable
data class AtRelease(
    /** The files in the download staging directory ([FilesLevers.stagedFiles]). */
    val stagedFiles: Int?,
    /** How many times the operating system handed the upload session its events ([UploadSessionView.handbacks]). */
    val uploadSessionHandbacks: Int?,
)

/**
 * **What only an operating system that is PLAYED can do** — its expiry — and its own record of the completion handlers
 * it handed the app. A real operating system's expiry is its own, so a host honours this only where the background-time
 * holds are mocked.
 */
@Rpc
interface PlayedOsLevers {
    /** Time is up: every completion handler the operating system holds, and every background-time hold, is told so. */
    suspend fun expire()

    /** The next completion handler the operating system hands over arrives with its time already up. */
    suspend fun expireNext()

    /** The completion handlers the operating system handed the app, as it counts them. */
    suspend fun completions(): Completions

    /**
     * The member force-quits the app, as iOS takes it (Apple's documented behaviour; decision records
     * `2026-07-04-add-url-session-upload`, `2026-07-05-push-notification-infra`): the process dies, the app's background
     * transfers are cancelled, and the operating system launches the app for nothing — no wake, no silent push, no
     * session event, each refused here with the reason — until the member opens it ([OsLevers.foreground]). The
     * cancelled transfers' ends are reported then, late, as the opened app brings its session up (measured on the SE2:
     * `2026-09-16-scope-stranded-repair`).
     * iOS's own uploader keeps being invoked ([ExtensionHostLevers]), and the wakes the app asked for are kept.
     * Honoured only by a host that owns the app's process.
     */
    suspend fun forceQuit()

    /**
     * Whether revoking the app's photo access ends its process, as Android does (an access change made in Settings stops
     * the app). A durable fact of the platform. Where it is so, the library's grant becoming denied
     * ([LibraryLevers.permission]) ends the process — a consequence of the revoke, never a lever of its own — and the
     * app starts again over what its process left. Honoured only by a host that owns the app's process.
     */
    suspend fun revokingAccessEndsTheProcess(on: Boolean)

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<PlayedOsLevers>(
        PlayedOsLevers::class,
        "played-os",
        setOf(LeverNeed.BACKGROUND_TIME_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** Completion handlers: [handed] over, [released] by the app, [releasedAgain] for one already released, still [held]. */
@Serializable
data class Completions(val handed: Int, val released: Int, val releasedAgain: Int, val held: Int)

/**
 * **The operating system's invocations of the upload extension** — a separate process's entry port. A host serves it
 * where it has an extension to invoke: the JVM host's, and an iOS app host's (the real extension root, run in the app's
 * process); Android has none.
 */
@Rpc
interface ExtensionHostLevers {
    /** The operating system invokes the extension's `process()`, and acts on what it answers. */
    suspend fun process(): ExtensionAnswer

    /** The operating system ends the invocation. */
    suspend fun terminate()

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<ExtensionHostLevers>(
        ExtensionHostLevers::class,
        "extension-host",
        emptySet(),
        { serviceDescriptorOf() },
    )
}

/** What the extension's `process()` answered the operating system. */
@Serializable
enum class ExtensionAnswer {
    /** Nothing more to do now; the system may rest. */
    @SerialName("completed")
    COMPLETED,

    /** Work remains; the system should invoke again. */
    @SerialName("processing")
    PROCESSING,

    /** The invocation failed. */
    @SerialName("failed")
    FAILED,
}

/** **The app's foreground life, as the operating system recorded it.** */
@Rpc
interface LifecycleLevers {
    /** Whether the app has ever become active. */
    suspend fun everActive(): Boolean

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<LifecycleLevers>(
        LifecycleLevers::class,
        "lifecycle",
        setOf(LeverNeed.LIFECYCLE_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** **The links the platform opens the app with**, where it is the mock: what only an installation's store delivers. */
@Rpc
interface LinksLevers {
    /** A start of the installation, whose store answers [referrer]: delivered on the installation's first start only. */
    suspend fun startInstalled(referrer: String)

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<LinksLevers>(
        LinksLevers::class,
        "links",
        setOf(LeverNeed.LINKS_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** **The push service's operator face**: what it is, whether it issues tokens, and what the app asked of it. */
@Rpc
interface PushLevers {
    /** The push service this device speaks (`apns`, `fcm`) — read as the app composes, so it takes effect at a relaunch. */
    suspend fun kind(kind: String)

    /**
     * The push service issues this device no token, for [reason] — what a build naming no push project meets: every ask
     * is answered with this failure. Omitted, it issues tokens again.
     */
    suspend fun refuseTokens(reason: String? = null)

    /** The push service as it stands now. */
    suspend fun push(): PushView

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<PushLevers>(
        PushLevers::class,
        "push",
        setOf(LeverNeed.PUSH_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** The push service: how many times the app asked it for its token, what it is, and why it refuses one, if it does. */
@Serializable
data class PushView(val registrations: Int, val kind: String, val refusal: String?)

/** **The operating system's scheduled wakes**: what the app asked it for. */
@Rpc
interface WakeLevers {
    /** The wake requests as the operating system holds them now, and how many heartbeats it accepted. */
    suspend fun wakes(): WakeView

    /**
     * Whether this operating system carries the library-change wake — Android's content-URI trigger, which runs the app
     * once a photo is added to the library. A durable fact of the device, read as the app composes: the app sees it from
     * its next launch on (`host.relaunch`). Where it is carried and the app asked for it, each photo added to the library
     * wakes the app — a consequence of the add, so there is no lever to fire it.
     */
    suspend fun carriesLibraryWake(on: Boolean)

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<WakeLevers>(
        WakeLevers::class,
        "wake",
        setOf(LeverNeed.WAKE_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** The wake queue: how many heartbeat requests the operating system accepted, and the requests [pending] now. */
@Serializable
data class WakeView(val heartbeatsScheduled: Int, val pending: List<PendingWake>)

/**
 * One wake request: [wake] (`heartbeat`, `library-changed`), and for a timed one its [cadence] (`busy`, `idle`) and the
 * delay it may not fire before, [earliestSeconds], and the network it waits for, [network] (`none`, `any`,
 * `unrestricted`).
 */
@Serializable
data class PendingWake(
    val wake: String,
    val cadence: String? = null,
    val earliestSeconds: Long? = null,
    val network: String? = null,
)

/** **The operating system's background-time holds**: the table of what the app holds, and their expiry. */
@Rpc
interface BackgroundTimeLevers {
    /**
     * The holds outstanding, each by the name the app began it under — as `beginBackgroundTask(withName:)` names it to
     * the system — verbatim.
     */
    suspend fun holds(): List<String>

    /** Every outstanding hold's time is up: each one's expiry runs. The completion handlers are not told (`played-os`). */
    suspend fun expireAll()

    /**
     * The next hold the app asks for is refused: no background time is left, so the operating system grants none, and the
     * app hears its time is up as it asks.
     */
    suspend fun refuseNext()

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<BackgroundTimeLevers>(
        BackgroundTimeLevers::class,
        "background-time",
        setOf(LeverNeed.BACKGROUND_TIME_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** **The upload extension's registration**, as the operating system records it. */
@Rpc
interface ExtensionRegistryLevers {
    /** Whether a registration exists; `null` on a platform without the extension. */
    suspend fun registered(): Boolean?

    /**
     * Whether this operating system carries the upload extension at all — iOS 26.1 and later. A durable fact of the
     * device, read at launch: the app sees it from its next launch on (`host.relaunch`), and a registration it made
     * before is kept through the change.
     */
    suspend fun carried(on: Boolean)

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<ExtensionRegistryLevers>(
        ExtensionRegistryLevers::class,
        "extension-registry",
        setOf(LeverNeed.EXTENSION_REGISTRY_MOCKED),
        { serviceDescriptorOf() },
    )
}
