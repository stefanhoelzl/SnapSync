package app.snapsync.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.snapsync.data.gallery.GalleryTranslation.assetId
import app.snapsync.data.gallery.GalleryTranslation.facts
import app.snapsync.data.gallery.GalleryTranslation.role
import app.snapsync.data.sharing.DenylistedAlbums
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.FileBinding
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.EventId
import app.snapsync.domain.sharing.AdmissionVerdict
import app.snapsync.domain.sharing.CandidateSet
import app.snapsync.domain.sharing.Received
import app.snapsync.domain.sharing.SelectionInputs
import app.snapsync.domain.sharing.SelectionPolicy
import app.snapsync.domain.sharing.WalkBounds
import app.snapsync.domain.time.Timestamp
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.inbound.Completion
import app.snapsync.jvm.JvmApp
import app.snapsync.jvm.JvmLanes
import app.snapsync.jvm.JvmMocks
import app.snapsync.levers.AttestationRefusal
import app.snapsync.levers.BackendCall
import app.snapsync.levers.PhotoGrant
import app.snapsync.logging.JvmThreadLabel
import app.snapsync.mock.BuildInfoMock
import app.snapsync.mock.DeclaredVersion
import app.snapsync.mock.DownloadSessionMock
import app.snapsync.mock.LibraryAssets
import app.snapsync.mock.MockManifest
import app.snapsync.mock.MockManifestAsset
import app.snapsync.mock.MockManifestResource
import app.snapsync.mock.StorePage
import app.snapsync.mock.id
import app.snapsync.ports.AssetFilter
import app.snapsync.ports.GalleryAssetResources
import app.snapsync.ports.GalleryRead
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.StoreListing
import app.snapsync.ports.TransferFailure
import app.snapsync.ports.TransferOutcome
import app.snapsync.ports.WakeId
import app.snapsync.rig.PlayedMembers
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDateTime
import java.awt.HeadlessException
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.time.Duration.Companion.seconds

/**
 * The single mutation path for the full-stack world harness (test equipment — no tests): every inspector control
 * goes through a named method here, never an inline mutation in a composable.
 *
 * The app is the one the JVM root composes (`:app:jvm`'s [JvmApp] — the same `composeApp` the iOS root calls) over
 * the device as mocks ([JvmMocks]). The phone pane shows what the app showed on its `Ui` port — [shown] — and hands
 * the screen's taps back to it as intents ([tap]): it builds no status host of its own. Every control plays a mock's
 * operator face — the person holding the phone, the operating system, the backend, another member — and every
 * mutation ends with the operating system's foreground entry, as the phone refreshes its status on foreground.
 *
 * The device is a **live stateful stack** that cannot be un-deposited, so presets build a **fresh** app over fresh
 * mocks and bump [generation]; the root keys the phone pane on it.
 */
class WorldInspectorController(
    private val scope: CoroutineScope,
    /** The composition lane [scope] runs on. */
    private val lane: CoroutineDispatcher,
) {

    // ---- the current app + its device (rebuilt on preset) ------------------------------------------

    var app: JvmApp<JvmMocks> = compose()
        private set

    private val mocks: JvmMocks get() = app.durable

    /** What the members the operator injects seal, as their builds do; the current device's. */
    private var members: PlayedMembers = PlayedMembers.of(mocks)

    /** Bumped only when [app] is replaced (presets); the phone pane is keyed on this. */
    var generation: Int by mutableIntStateOf(0)
        private set

    /** The inspector's render state, recomputed after every mutation. */
    var snapshot: InspectorSnapshot by mutableStateOf(InspectorSnapshot.EMPTY)
        private set

    /** What the app last showed on its screen — the phone pane renders this, and nothing else. */
    val shown: StateFlow<UiState?> get() = mocks.screen.shown

    /** A person's tap on the phone pane, handed to the app as the intent a tap produces. */
    fun tap(intent: UiIntent) {
        mocks.screen.tap(intent)
        scope.launch { afterMutation() }
    }

    /** What the next permission dialog resolves to. */
    var armedGrants: Boolean by mutableStateOf(true)
        private set

    // ---- engine console -------------------------------------------------------------------------

    private val _console = mutableStateOf<List<String>>(emptyList())
    val console: List<String> get() = _console.value

    /** Append a console line, capping the ring so an idle session never grows unbounded. */
    fun appendConsole(line: String) {
        _console.value = (_console.value + line).takeLast(CONSOLE_CAP)
    }

    fun clearConsole() {
        _console.value = emptyList()
    }

    // ---- counters (distinct ids per click; never collide across union/suppression) --------------

    private var ownAssetSeq = 0
    private var foreignDeviceSeq = 0
    private val injectedDeviceIds = mutableListOf<String>()

    /** The photos the operator put in the library — anything else in it arrived by import. */
    private val ownAssetIds = mutableSetOf<String>()

    /** The current app's own collectors (the share sheet's echo), cancelled when a preset replaces it. */
    private var appWatchers: Job? = null

    init {
        launchMutation { start() }
    }

    // ---- the OS invocations -----------------------------------------------------------------------

    /**
     * One extension invocation — the upload `process()` cycle — then the silent push a member's upload makes the
     * backend send, whose receiver is the download reconcile.
     */
    fun invokeExtension() = launchMutation {
        // On a thread of its own, as the operating system invokes it: the answer blocks that thread until the cycle ran.
        val result = mocks.extensionHost.process(Dispatchers.Default)
        appendConsole("invoke: upload cycle → $result")
        joinedEventId()?.let { event ->
            mocks.pushService.deliverMessage(mapOf("eventId" to event), Completion.None)
            appendConsole("silent push → $event")
        }
    }

    /** The operating system wakes the app for its heartbeat. */
    fun fireHeartbeat() = launchMutation { mocks.wakes.fire(WakeId.Heartbeat, Completion.None) }

    // ---- membership -------------------------------------------------------------------------------

    fun setPermission(status: LibraryGrant) = launchMutation {
        mocks.library.operator.permission(PhotoGrant.valueOf(status.name))
    }

    /**
     * The device's network as the operating system reports it to the app. The app tells the
     * member only after the network watch's grace, so a notice appears a few seconds after the lever, as on a phone.
     */
    fun setNetwork(access: NetworkAccess) = launchMutation { mocks.connectivity.access = access }

    fun armNextRequest(grants: Boolean) {
        armedGrants = grants
        scope.launch { mocks.library.operator.requestAnswer(if (grants) PhotoGrant.GRANTED else PhotoGrant.DENIED) }
    }

    /**
     * Create an event the way a person does — the create form's intent — with a chosen window. The create opens the
     * app's join gate on the phone pane, exactly like the iOS app. The operator picks past or future so BOTH sides of
     * the event-start floor are drivable through the real stack.
     */
    fun createEvent(name: String, startsAt: String, endsAt: String) = launchMutation {
        val intents = createIntents(name, LocalDateTime.parse(startsAt), LocalDateTime.parse(endsAt))
        intents.forEach(mocks.screen::tap)
    }

    /** The inspector's Leave button — the phone's Leave, confirmed. */
    fun leaveEvent() = launchMutation { mocks.screen.tap(UiIntent.LeaveEvent) }

    // ---- gallery ---------------------------------------------------------------------------------

    fun addAsset() = addOwn(LibraryAssets.photo("own-${ownAssetSeq++}"))

    fun removeAsset(assetId: String) = launchMutation { mocks.library.operator.remove(assetId) }

    // Selection policy: an asset the policy decides on — most it EXCLUDES, so the operator
    // can watch it land in the gallery and then *not* upload and *not* enter the union, and see that N does not inflate.
    fun addPolicyAsset(kind: PolicyAsset) = addOwn(kind.build("${kind.prefix}-${ownAssetSeq++}"))

    /** An ordinary photo that WhatsApp also saved into its album — excluded by the album denylist. */
    fun addWhatsAppAlbumPhoto() = launchMutation {
        val id = "wa-${ownAssetSeq++}"
        addToLibrary(LibraryAssets.photo(id))
        mocks.library.operator.placeIn("WhatsApp", id)
    }

    private fun addOwn(asset: GalleryAssetResources) = launchMutation { addToLibrary(asset) }

    private fun addToLibrary(asset: GalleryAssetResources) {
        ownAssetIds += asset.id.value
        mocks.library.add(asset)
    }

    // ---- backend ---------------------------------------------------------------------------------

    /** Another member joins the joined event with one complete photo. */
    fun injectForeignDevice() = launchMutation {
        val eventId = joinedEventId() ?: return@launchMutation
        val deviceId = "foreign-${foreignDeviceSeq++}"
        injectMember(eventId, deviceId)
        appendConsole("injected $deviceId with one complete asset into $eventId")
    }

    // ---- upload jobs -----------------------------------------------------------------------------

    fun completeJob(job: String) = launchMutation { mocks.uploadQueue.operator.completeJob(job) }

    fun failJob(job: String, error: TransferFailure) = launchMutation {
        mocks.uploadQueue.operator.failJob(job, error.detail)
    }

    /** The OS lands one of the app uploader's transfers — its end reported to the app as it happens. */
    fun completeAppUpload(key: String) = launchMutation { mocks.uploadSession.operator.complete(key) }

    fun setJobLimit(limit: Int) = launchMutation { mocks.uploadQueue.operator.jobLimit(limit.coerceAtLeast(0)) }

    // ---- downloads -------------------------------------------------------------------------------

    /**
     * The OS finishes every in-flight transfer as [outcome]. The failure outcomes are the operator playing a bad
     * network: a `502` with an error body — which `URLSession` reports as a *successful* transfer, the shape of the
     * shipped bug — or a body short of its `Content-Length`. Either is rejected, nothing
     * stages, and the downloads stay pending.
     */
    fun stageAllDownloads(outcome: TransferOutcome = DownloadSessionMock.HEALTHY) = launchMutation {
        mocks.downloads.operator.finish(
            status = outcome.statusCode,
            expected = outcome.expectedBytes,
            received = outcome.receivedBytes,
        )
    }

    // ---- failure levers --------------------------------------------------------------------------

    fun setBackendOffline(offline: Boolean) = launchMutation { mocks.backend.operator.offline(offline) }

    /**
     * The backend refuses this phone as not genuine for [reason], or stops (`null`) — a refused phone is told
     * why. The app learns of it at its next attestation: a wake, or a tap on Create or Join.
     */
    fun setRefusedAttestation(
        reason: DeviceRefusal?,
    ) = launchMutation { mocks.backend.operator.refuseAttestation(reason?.let { AttestationRefusal.valueOf(it.name) }) }

    /**
     * The membership made **unreadable** — the state a real device is in before its first unlock after a boot, when
     * every database is locked. A lever here because it is otherwise unreachable by a reviewer.
     */
    fun setMembershipUnreadable(unreadable: Boolean) = launchMutation { mocks.databases.lock(unreadable) }

    /**
     * Hold one of [HOLDS] unanswered, or answer it — the only way to review a screen the app shows only while it waits:
     * a backend call (the join gate loading or committing, the create in flight), or the library's enumeration (the
     * status screen before anything is counted).
     */
    fun setHeld(hold: String, held: Boolean) = launchMutation {
        val call = BackendCall.ofKey(hold)
        when {
            call != null && held -> mocks.backend.operator.hold(call)
            call != null -> mocks.backend.operator.release(call)
            else -> mocks.library.operator.holdEnumeration(held)
        }
    }

    /** A one-shot lever: [change] the device's mocks, then say what was done in the console as [said]. */
    fun lever(said: String, change: suspend JvmMocks.() -> Unit) = launchMutation {
        mocks.change()
        appendConsole(said)
    }

    // ---- presets (a fresh app over a fresh device) -----------------------------------------------

    fun presetClean() = installFresh("clean") { }

    fun presetEnrolled() = installFresh("enrolled") {
        joinNewEvent()
        addToLibrary(LibraryAssets.photo("own-a1"))
        addToLibrary(LibraryAssets.photo("own-a2"))
    }

    fun presetFreshJoin() = installFresh("fresh join") {
        joinNewEvent()
        addToLibrary(LibraryAssets.photo("own-a1"))
    }

    /**
     * An own photo whose bytes the backend already holds (as if uploaded by an earlier install), THEN a join: the
     * join-time load finds them, so the next invoke uploads nothing new.
     */
    fun presetReprovisionDedup() = installFresh("re-provision (dedup)") {
        val photo = LibraryAssets.photo("own-a1")
        addToLibrary(photo)
        photo.resources.forEach { resource ->
            mocks.backend.operator.deposit(
                mocks.ownDeviceId,
                photo.id.assetId(),
                resource.kind.role(),
                resource.originalFilename,
            )
        }
        joinNewEvent()
    }

    fun presetForeignDownload() = installFresh("foreign download") {
        val eventId = joinNewEvent() ?: return@installFresh
        injectMember(eventId, "foreign-${foreignDeviceSeq++}")
    }

    private fun installFresh(label: String, setup: suspend () -> Unit) {
        scope.launch {
            app = compose()
            members = PlayedMembers.of(mocks)
            ownAssetSeq = 0
            foreignDeviceSeq = 0
            injectedDeviceIds.clear()
            ownAssetIds.clear()
            generation++ // re-bind the phone pane to the new app's screen
            start()
            setup()
            appendConsole("preset: $label")
            afterMutation()
        }
    }

    // ---- shared plumbing -------------------------------------------------------------------------

    /** A fresh app over a fresh device, as the JVM root composes it. */
    private fun compose(): JvmApp<JvmMocks> {
        val build = BuildInfoMock(
            uploadHost = BACKEND_BASE,
            declaredVersion = DeclaredVersion(APP_VERSION),
            dsn = DSN,
            store = StorePage(StoreListing("App Store", APP_STORE_URL)),
            pushEnvironment = "sandbox",
        )
        val mocks = JvmMocks(network = null)
        // Real threads and real time, as on a phone: the operator plays the OS here, and nothing moves a clock for it.
        val lanes = JvmLanes(
            composition = lane,
            reduction = Dispatchers.Default,
            extension = Dispatchers.Default,
            extensionAnswers = null,
            threadLabel = ::JvmThreadLabel,
        )
        return JvmApp(scope, lanes, mocks) { device ->
            device.adapters(
                build,
                http = device.backend.port(),
                logSinks = emptyList(),
                integrity = device.enclave.port(),
            )
        }
    }

    /**
     * The app's first moments on a phone the person is holding: the screen is built (host assembly, and every state it
     * shows from then on), the app becomes active, and the share sheet's hand-offs are echoed to the clipboard.
     */
    private fun start() {
        app.composed.host
        mocks.screen.live()
        mocks.lifecycle.foreground()
        appWatchers?.cancel()
        appWatchers = scope.launch {
            mocks.library.operator.requestAnswer(if (armedGrants) PhotoGrant.GRANTED else PhotoGrant.DENIED)
            launch {
                mocks.systemUi.shared.collect { shared ->
                    shared.lastOrNull()?.let { url ->
                        copyToClipboard(url)
                        appendConsole("share invite → $url")
                    }
                }
            }
            // The snapshot follows what the app does on its own — an import landing, a screen change — as well as the
            // operator's actions, so the inspector never shows a library the app has since changed.
            launch { mocks.library.contents.collect { snapshot = snapshotNow() } }
            launch { shown.collect { snapshot = snapshotNow() } }
        }
    }

    /**
     * Create an event and confirm its join on the phone, as a person does — answers the joined event, or `null` when the
     * app never reached it.
     */
    private suspend fun joinNewEvent(): String? {
        // Should the device's clock stand past the preset's range, Create asks how long others may join: a week, as a
        // host would. Inert otherwise.
        (createIntents(PRESET_EVENT, LocalDateTime.parse(PAST_START), LocalDateTime.parse(PAST_END)) + PRESET_KEEP_OPEN)
            .forEach(mocks.screen::tap)
        withTimeoutOrNull(AWAIT) { shown.first { (it?.layer as? Layer.JoiningEvent)?.range != null } }
            ?: return null.also { appendConsole("preset: the join gate never opened") }
        mocks.screen.tap(UiIntent.ConfirmJoin)
        return withTimeoutOrNull(AWAIT) { shown.first { it?.layer is Layer.Joined } }
            .let { (it?.layer as? Layer.Joined)?.membership?.eventId }
    }

    /** Another member, through the backend's operator: its photo's bytes land, and it joins and publishes its manifest. */
    private fun injectMember(eventId: String, deviceId: String) {
        val backend = mocks.backend.operator
        val asset = AssetId.parse("$deviceId-a1")!!
        val device = requireNotNull(DeviceId.parse(deviceId)) { "not a device id: '$deviceId'" }
        // Named as any member's build uploads it: sealed for the photo in an event this device created encrypted.
        val binding = FileBinding(EventId.parse(eventId)!!, device, asset, ResourceRole.PRIMARY)
        val name = members.sealedFileName(binding, FOREIGN_FILENAME) ?: FOREIGN_FILENAME
        backend.deposit(deviceId, asset, ResourceRole.PRIMARY, name, eventId)
        backend.seedMember(
            eventId,
            MockManifest(
                device,
                listOf(
                    MockManifestAsset(
                        asset,
                        LibraryAssets.DEFAULT_DATE,
                        listOf(MockManifestResource(ResourceRole.PRIMARY, "image/heic")),
                    ),
                ),
            ),
        )
        injectedDeviceIds += deviceId
    }

    private fun joinedEventId(): String? = (shown.value?.layer as? Layer.Joined)?.membership?.eventId

    /** Run a mutation, then refresh and recompute the snapshot (no app rebuild). */
    private fun launchMutation(body: suspend () -> Unit) {
        scope.launch {
            body()
            afterMutation()
        }
    }

    /** The operating system's foreground entry — the phone's own status refresh — then the inspector's snapshot. */
    private suspend fun afterMutation() {
        mocks.lifecycle.foreground()
        snapshot = snapshotNow()
    }

    private suspend fun snapshotNow(): InspectorSnapshot {
        // The membership the cycle reads — not the screen's statement of it, which carries no policy.
        val joined = app.composed.core.membership.value.held
        // What the selection policy would exclude — the REAL policy over the REAL enumeration of the library, so the
        // row badge cannot drift from what the cycle does. Echo is reported separately (an imported photo), so the
        // echo set is empty here; the album lookup is real, read only when the library is walked, as the app does.
        val reads = mocks.library.port()
        val range = joined?.share?.range?.sharedAt(Timestamp.of(mocks.clock.port().now()), joined.event.range.start)
        val walked = mocks.library.grant.value == LibraryGrant.GRANTED
        val policy = range?.let {
            SelectionPolicy.of(
                SelectionInputs(
                    joined.share.direction,
                    it,
                    received = Received.NOTHING,
                    inDeniedAlbums = if (walked) DenylistedAlbums(reads).members(it.from) else emptySet(),
                ),
            )
        }
        val facts = (policy?.walkBounds as? WalkBounds.Within)?.range?.let { bounds ->
            (reads.assets(AssetFilter(bounds.from.at.at, bounds.until.at.at)) as? GalleryRead.Read)
                ?.value?.map { it.facts() }
        }.orEmpty()
        // The app reads a partial grant's selection and judges it as one; this read is a walk of the same mock
        // library, which under a partial grant answers that selection, so the badge judges it the way the app does.
        val now = Timestamp.of(mocks.clock.port().now())
        val candidates = if (walked) CandidateSet.Walked(facts, now) else CandidateSet.Selected(facts, now)
        val admitted = (policy?.admit(candidates) as? AdmissionVerdict.Discovered)?.discovery?.admitted.orEmpty()
            .mapTo(mutableSetOf()) { it.facts.assetId }
        val policyExcluded = facts.mapTo(mutableSetOf()) { it.assetId } - admitted
        val galleryRows = mocks.library.contents.value.map {
            GalleryRow(
                it.id.value,
                imported = it.id.value !in ownAssetIds,
                policyExcluded = it.id.assetId() in policyExcluded,
            )
        }
        val backend = (listOf(mocks.ownDeviceId) + injectedDeviceIds).map { id ->
            DeviceObjects(
                deviceId = id,
                own = id == mocks.ownDeviceId,
                objects = mocks.backend.operator.objectsOf(id).sorted(),
            )
        }
        val queue = mocks.uploadQueue.operator.queue()
        val jobs = queue.live.map { job -> JobRow(job, attempts = queue.created.count { it.job == job }) }
        val session = mocks.uploadSession.operator.session()
        val appUploads = session.live.map { key -> JobRow(key, attempts = session.created.count { it == key }) }
        val downloads = mocks.downloads.operator.downloads().inFlight.map {
            DownloadRow(
                url = it.url,
                description = it.description,
            )
        }
        return InspectorSnapshot(
            joinedEventId = joined?.event?.id?.value,
            galleryRows = galleryRows,
            backend = backend,
            jobs = jobs,
            appUploads = appUploads,
            downloads = downloads,
            jobLimit = queue.jobLimit ?: Int.MAX_VALUE,
            backendOffline = mocks.backend.operator.switches().offline,
            refusedAttestation = mocks.backend.operator.switches().refusingAttestation?.let {
                DeviceRefusal.valueOf(
                    it.name,
                )
            },
            membershipUnreadable = mocks.databases.locked,
            held = mocks.backend.operator.switches().held.mapTo(mutableSetOf()) { it.key } +
                listOfNotNull(ENUMERATION.takeIf { mocks.library.operator.library().enumerationHeld }),
        )
    }

    companion object {
        /** A bad network's answer: a `502` and an error body. */
        val BAD_GATEWAY: TransferOutcome = TransferOutcome(statusCode = 502, expectedBytes = -1L, receivedBytes = 137L)

        /** A body short of its declared length. */
        val SHORT_READ: TransferOutcome = TransferOutcome(
            statusCode = 200,
            expectedBytes = 5_000L,
            receivedBytes = 1_200L,
        )

        private const val CONSOLE_CAP = 200
        private val AWAIT = 10.seconds
        private const val BACKEND_BASE = "https://in-memory.backend/api/v2"
        private const val APP_VERSION = "99.0"
        private const val DSN = "in-memory://desktop"
        private const val APP_STORE_URL = "https://apps.apple.com/app/id0000000000"
        private const val PRESET_EVENT = "Anna's Birthday"
        private const val FOREIGN_FILENAME = "IMG.HEIC"
    }
}

/** The inspector's render snapshot (recomputed after each mutation). */
data class InspectorSnapshot(
    val joinedEventId: String?,
    val galleryRows: List<GalleryRow>,
    val backend: List<DeviceObjects>,
    val jobs: List<JobRow>,
    /** The app uploader's transfers in flight, on its background session. */
    val appUploads: List<JobRow>,
    val downloads: List<DownloadRow>,
    val jobLimit: Int,
    val backendOffline: Boolean,
    /** Why the backend refuses this phone's attestation, or `null` for a genuine phone. */
    val refusedAttestation: DeviceRefusal?,
    val membershipUnreadable: Boolean,
    /** Which of [HOLDS] are held. */
    val held: Set<String>,
) {
    companion object {
        val EMPTY =
            InspectorSnapshot(
                null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), Int.MAX_VALUE, false, null, false, emptySet(),
            )
    }
}

/** A photo in the library: [imported] when it arrived by import (another member's) rather than from the operator. */
data class GalleryRow(val assetId: String, val imported: Boolean, val policyExcluded: Boolean = false)
data class DeviceObjects(val deviceId: String, val own: Boolean, val objects: List<String>)
data class JobRow(val key: String, val attempts: Int)

/** A transfer the OS's download session holds: where it fetches from, and the app's tag for it. */
data class DownloadRow(val url: String, val description: String)

/** The library's enumeration, as a hold beside the backend's calls. */
private const val ENUMERATION = "enumeration"

/** What an operator can hold unanswered: each backend call, by its key, and the library's enumeration. */
val HOLDS: List<String> = BackendCall.entries.map { it.key } + ENUMERATION

/** The assets the selection policy decides on, as the inspector adds them. */
enum class PolicyAsset(val label: String, val prefix: String, val build: (String) -> GalleryAssetResources) {
    SCREENSHOT("+ Screenshot", "shot", { LibraryAssets.screenshot(it) }),
    SCREEN_RECORDING("+ Screen rec", "rec", { LibraryAssets.screenRecording(it) }),
    GIF("+ GIF", "gif", { LibraryAssets.gif(it) }),
    LOW_RES("+ Low-res", "lowres", { LibraryAssets.lowResPhoto(it) }),

    /** A 1080p recording: below the IMAGE floor, above the VIDEO floor — so it must still upload. */
    HD_VIDEO("+ 1080p video", "video", { LibraryAssets.hdVideo(it) }),
}

/** A preset's answer to the back-dated sheet — inert when its range is not over. */
private val PRESET_KEEP_OPEN = UiIntent.KeepOpenFor(7)

/** The create form filled as a person fills it — the name, the days swept, each wheel settled — then Create. */
private fun createIntents(name: String, from: LocalDateTime, until: LocalDateTime): List<UiIntent> = listOf(
    UiIntent.CreateName(name),
    UiIntent.RangeSweep(from.date, until.date),
    UiIntent.RangeFromHour(from.hour),
    UiIntent.RangeFromMinute(from.minute),
    UiIntent.RangeUntilHour(until.hour),
    UiIntent.RangeUntilMinute(until.minute),
    UiIntent.ConfirmCreate,
)

/** [text] on the system clipboard — where the desktop has one: a headless run, or a clipboard held elsewhere, has not. */
private fun copyToClipboard(text: String) {
    try {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    } catch (_: HeadlessException) {
        // No desktop: nothing to copy to.
    } catch (_: IllegalStateException) {
        // The clipboard is held elsewhere right now: the console line still names the link.
    }
}
