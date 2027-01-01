package app.snapsync.mock

import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.format.EnvelopeRead
import app.snapsync.format.ResourceRoleText
import app.snapsync.format.SealedMetaFormat
import app.snapsync.levers.AttestationRefusal
import app.snapsync.levers.BackendCall
import app.snapsync.levers.BackendFault
import app.snapsync.levers.BackendLevers
import app.snapsync.levers.BackendSwitches
import app.snapsync.levers.EventState
import app.snapsync.levers.MembershipRecord
import app.snapsync.levers.PublishedAsset
import app.snapsync.levers.PublishedManifest
import app.snapsync.levers.SentPush
import app.snapsync.levers.SettledEvent
import app.snapsync.levers.StoredDeviceConfig
import app.snapsync.levers.UnionFetch
import app.snapsync.levers.WorldEvent
import app.snapsync.ports.HttpRequest
import app.snapsync.ports.HttpResult
import app.snapsync.ports.HttpTransport
import app.snapsync.wire.api.Limits
import app.snapsync.wire.api.Routes
import app.snapsync.wire.models.PushRegistration
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * **The backend's mock** (`docs/testing.md`, "Mocks"): its durable state — the events, memberships, stored bytes,
 * device configs and the pushes it would send, which a relaunch of the app does not touch — the [port] a process
 * talks to, and the [operator] face a test or harness pulls levers and reads outcomes through.
 *
 * The app only ever holds what [port] returns — the device API at the [HttpTransport] port, answered as
 * `api/openapi.yaml` declares ([BackendRouter]); nothing here reaches it otherwise.
 */
class BackendMock internal constructor(internal val state: BackendState) {
    constructor(
        /**
         * The backend's clock — what an open-until date is judged against and what a minted event's creation is
         * stamped with (to the whole second), as the real one reads its own: a device's mocks pass the time they play.
         */
        now: () -> Instant,
    ) : this(BackendState(mutableMapOf(), now))

    /** A backend on the wall clock. */
    constructor() : this({ Clock.System.now() })

    /**
     * One process's face: the device API over HTTP. The version a request declares is its own header, as the
     * gateway sends it from the process's build facts.
     */
    fun port(): HttpTransport = BackendRouter(state)

    /**
     * Tells [listener] what this backend records as it records it — each request that reaches it, each one an operator's
     * hold parks — on the requesting thread, so it is told before the request goes on. One listener: the control
     * channel's event stream (`docs/testing.md`, "How a test waits").
     */
    fun watch(listener: BackendWatcher) {
        state.watcher = listener
    }

    /**
     * [port], for a process whose build's version is baked but which an operator plays as another one: every request
     * declares what [declared] holds now in place of its own header.
     */
    fun port(declared: DeclaredVersion): HttpTransport {
        val router = BackendRouter(state)
        return object : HttpTransport {
            override suspend fun send(request: HttpRequest): HttpResult = run {
                val headers = request.headers.filterKeys { !it.equals(Limits.VERSION_HEADER, ignoreCase = true) } +
                    (Limits.VERSION_HEADER to declared.value)
                router.send(HttpRequest(request.method, request.url, headers, request.body))
            }
        }
    }

    /** The levers and reads — what the backend's operator, and a test, can do to it. */
    val operator: BackendOperator = BackendOperator(state)

    /** What this backend derives of each event it holds, read at once — a settle's snapshot ([SettledEvent]). */
    fun derivedEvents(): Map<String, SettledEvent> = state.locked {
        state.events.keys.associateWith { SettledEvent(state.finished(it), state.closedForOldBuilds(it)) }
    }

    /**
     * The byte route, as an OS transfer reaches it: `PUT <base>/events/<event>/files/devices/<device>/<asset>/<role>?filename=…`
     * — or the event-less `<base>/files/devices/<device>/…` an earlier build's job still carries. Answers the HTTP status
     * the backend would, or stores the object and answers `201`. What a device's upload network delivers to.
     */
    val byteRoute: UploadNetwork = object : UploadNetwork {
        override suspend fun put(url: String, headers: Map<String, String>, bytes: ByteArray): Int {
            told(url, headers)
            return state.locked { state.receive(url, headers, bytes) }
        }

        override suspend fun cut(url: String, headers: Map<String, String>, arrived: Long) {
            told(url, headers)
            state.locked { state.receiveCut(url, headers, arrived) }
        }

        /** A request the service received, like any other: its headers as they arrived; its body is what it stores. */
        private fun told(url: String, headers: Map<String, String>) =
            state.watcher.told(WorldEvent.BackendReceived(Routes.UploadResource.ID, headers, url = url))
    }

    /**
     * Every push the backend has handed the push service, in order — what the played operating system delivers from
     * ([BackendOperator.pushes] is the operator's read of the same).
     */
    fun pushesHandedOver(): List<SentPush> = state.locked { state.pushes.toList() }

    /**
     * Until when the download link this backend signs now opens — what a photo's stable download address redirects a
     * transfer to, signed afresh for each request ([DOWNLOAD_LINK_LIFETIME] on, as the api signs it).
     */
    fun downloadLinkExpiry(): Instant = state.now() + DOWNLOAD_LINK_LIFETIME

    companion object {
        /** How long a signed download link opens — the api's `PRESIGN_EXPIRY_SECONDS` (`api/src/routes/support.ts`). */
        val DOWNLOAD_LINK_LIFETIME: Duration = 7.days

        /**
         * What an event's `capacity` says on the wire: the real api's placeholder, which limits nothing (decision record
         * `changes/remove-event-device-cap`, D4). An event admits any number of devices.
         */
        const val CAPACITY_PLACEHOLDER: Int = 1_000_000

        /** The most members one wake reaches, chosen at random — the real api's fan-out bound (D1). */
        const val FANOUT_MAX_RECIPIENTS: Int = 40
    }
}

/**
 * The marketing version a build declares on every call — a cell rather than a constant so an operator can play the
 * member updating the app in place.
 */
class DeclaredVersion(value: String) {
    @Volatile var value: String = value

    companion object {
        /** A version no gate refuses: what a mocked build declares unless told otherwise. */
        const val CURRENT: String = "99.0"
    }
}

/**
 * What the backend's operator can do to it and read from it — the levers a real backend has no route for, and the
 * outcomes a test asserts ([BackendLevers], which the control channel serves). Nothing here is on the device API.
 *
 * Its other members are reached through the backend's public surface instead ([PublicBackendLevers] stands in for
 * each), so a test that uses them holds against the real `api/` too; the harness and the mocks' own tests call them
 * here. An `event` or `device` the interface lets a caller omit is resolved by the channel before it gets here.
 */
class BackendOperator internal constructor(private val state: BackendState) : BackendLevers {

    // ---- levers ----------------------------------------------------------------------------------

    override suspend fun offline(on: Boolean) {
        state.offline = on
    }

    override suspend fun failUnion(on: Boolean) {
        state.failUnion = on
    }

    override suspend fun minAppVersion(minimum: String?) {
        state.minAppVersion = minimum
    }

    override suspend fun nextEventId(id: String) {
        state.nextEventId = id
    }

    override suspend fun hold(call: BackendCall) {
        state.locked { state.holds.getOrPut(call, ::OperatorHold) }.hold()
    }

    override suspend fun release(call: BackendCall) {
        state.locked { state.holds.remove(call) }?.release()
    }

    override suspend fun fail(operation: String, fault: BackendFault, times: Int?, after: Int?) {
        declared(operation)
        val count = times ?: 1
        val skipped = after ?: 0
        require(count > 0) { "times must be positive, was $count" }
        require(skipped >= 0) { "after must not be negative, was $skipped" }
        state.locked { state.faults[operation] = OperationFault(fault.answer(), count, skipped) }
    }

    override suspend fun answer(operation: String, status: Int, body: String, headers: Map<String, String>?) {
        declared(operation)
        val answer = HttpResult.Response(status, mapOf("Content-Type" to "application/json") + headers.orEmpty(), body)
        state.locked { state.faults[operation] = OperationFault(answer, left = 1, skipped = 0) }
    }

    override suspend fun recover(operation: String?) {
        state.locked { if (operation == null) state.faults.clear() else state.faults.remove(operation) }
    }

    override suspend fun sweep(event: String?) {
        val id = resolved(event)
        state.locked { state.events.remove(id) }?.let { state.watcher.told(WorldEvent.EventDeleted(id)) }
    }

    override suspend fun complete(event: String?) {
        val id = resolved(event)
        state.locked { state.complete(id) }
    }

    override suspend fun wipeBytes(device: String?) {
        val id = resolved(device)
        // Each asset the union served of it is no longer served: its loss is logged, as the union's change log records it.
        state.locked {
            state.storedFiles.keys.filter { it.second == id }.forEach { key ->
                val was = state.servable(key.first, id)
                state.storedFiles.remove(key)
                state.logChanges(key.first, id, was, state.servable(key.first, id))
            }
        }
    }

    override suspend fun refuseNextCredential() {
        state.refuseNextCredential = true
    }

    override suspend fun refuseAttestation(reason: AttestationRefusal?, detail: String?) {
        state.refuseAttestation = reason?.let { DeviceRefusal.valueOf(it.name) }
        state.refuseAttestationDetail = detail?.takeIf { reason != null }
    }

    // ---- reads -----------------------------------------------------------------------------------

    override suspend fun switches(): BackendSwitches = state.locked {
        BackendSwitches(
            offline = state.offline,
            failUnion = state.failUnion,
            minAppVersion = state.minAppVersion,
            refusingAttestation = state.refuseAttestation?.let { AttestationRefusal.valueOf(it.name) },
            held = BackendCall.entries.filter { it in state.holds },
        )
    }

    override suspend fun membership(event: String?, device: String?): MembershipRecord {
        val (e, d) = resolved(event) to resolved(device)
        return state.locked {
            val membership = state.memberships[e to d]
            MembershipRecord(
                departed = membership?.departed == true,
                publishes = state.publishes[e to d] ?: 0,
                manifest = membership?.let { (it.manifest ?: MockManifest(deviceIdOf(d), emptyList())).published() },
            )
        }
    }

    override suspend fun eventState(event: String?): EventState {
        val id = resolved(event)
        return state.locked {
            EventState(
                unionReads = state.unionReads[id] ?: 0,
                detailReads = state.eventReads[id] ?: 0,
                unionFetches = state.fetches[id].orEmpty().toList(),
                unionPosition = state.position(id),
                finished = state.finished(id),
                completed = state.events[id]?.completed == true,
            )
        }
    }

    override suspend fun deviceConfig(device: String?): StoredDeviceConfig {
        val id = resolved(device)
        return state.locked {
            val config = state.deviceConfigs[id]
            StoredDeviceConfig(config?.token, config?.env, state.deviceConfigWrites[id] ?: 0)
        }
    }

    override suspend fun pushes(): List<SentPush> = state.locked { state.pushes.toList() }

    // ---- what the public surface stands in for ([PublicBackendLevers]) -------------------------

    /** The object keys stored for [deviceId], in every event. */
    fun objectsOf(deviceId: String): Set<String> = state.locked {
        state.storedFiles.filterKeys { it.second == deviceId }.values.flatten().mapTo(mutableSetOf(), ::storedKey)
    }

    /** The event's union — each member's complete assets by device, departed members included; `null` for an unknown event. */
    fun unionOf(eventId: String): List<Pair<String, AssetId>>? = state.locked {
        state.union(
            eventId,
        )?.map { (deviceId, asset) -> deviceId to asset.assetId }
    }

    /** Whether the backend holds [eventId]. */
    fun isRegistered(eventId: String): Boolean = state.locked { eventId in state.events }

    /** The name the backend serves for [eventId]. */
    fun eventNameOf(eventId: String): String? = state.locked { state.events[eventId]?.let { state.readableName(it) } }

    /** Another member joining [eventId] and publishing [manifest] there — the routes' rules, without the requests. */
    fun seedMember(eventId: String, manifest: MockManifest) {
        state.locked {
            state.join(eventId, manifest.deviceId.value)
            state.publish(eventId, manifest.deviceId.value, manifest)
        }
    }

    /**
     * One resource's bytes land for [deviceId] in [eventId] — the byte route without the request; by default in the
     * device's present membership, as the event-less route files them. Nowhere when it has none.
     */
    fun deposit(deviceId: String, assetId: AssetId, role: ResourceRole, filename: String, eventId: String? = null) {
        state.locked {
            val event = eventId ?: state.presentEventOf(deviceId) ?: return@locked
            state.deposit(event, deviceId, DeviceFile(assetId, role, filename))
        }
    }
}

/** An omitted event or device, which the control channel names before a call gets here. */
private fun resolved(id: String?): String = requireNotNull(id) {
    "no event or device was named: the control channel names the joined event and this device for an omitted one"
}

/** A held manifest as the operator reads it. */
private fun MockManifest.published() = PublishedManifest(
    assets = assets.map { a -> PublishedAsset(a.assetId.value, a.resources.map { ResourceRoleText.of(it.role) }) },
    final = final,
    version = version,
)

/**
 * The backend's durable state, as the real `api/` keeps it in its database and byte store. Every [BackendMock.port]
 * and the [BackendOperator] read and write this one value, each request and each operator read [locked] whole — the
 * transaction a real backend runs a request in.
 */
internal class BackendState(
    /** The byte store, by (event, device): what the byte route stored, each event its own (change `per-event-storage-layout`). */
    val storedFiles: MutableMap<Pair<String, String>, MutableSet<DeviceFile>>,
    /** The backend's clock — what an open-until date is judged against, and what a minted event is stamped with. */
    val now: () -> Instant,
) {
    private val lock = mockLock()

    fun <T> locked(block: () -> T): T = lock.locked(block)

    /**
     * The SHA-256 each landed resource's bytes were declared with, by `<event>/<device>/<asset>/<role>` — what the
     * upload-state read answers "landed" for.
     */
    val landedSha256 = mutableMapOf<String, String>()

    /**
     * What an upload that ended short of its declared range kept, by the same key: its SHA-256 and how many bytes
     * arrived — what the upload-state read answers "stored" for. The mock's OS uploader lands a transfer whole, so only
     * a request to its HTTP face leaves one.
     */
    val partial = mutableMapOf<String, Pair<String, Long>>()

    class Event(
        /**
         * A plain event's name, or an encrypted one's created before names were sealed; `null` for a sealed event, whose
         * name is [sealedMeta] — as the real row (migration 0017).
         */
        var name: String?,
        val createdAt: Instant,
        val startsAt: Instant,
        val endsAt: Instant,
        /**
         * Until when the event stays open — its end, or the date its host chose for an
         * event created after its end. Write-once, like the real row.
         */
        val openUntil: Instant = endsAt,
        /** Completed — the sweep's verdict: memberships and assets gone, the record kept. */
        var completed: Boolean = false,
        /** An ENCRYPTED event's key id (16 lowercase hex); `null` for a plain event. Write-once, like the real row. */
        val keyId: String? = null,
        /** A sealed event's sealed metadata record — its name — which the backend never opens. Renamed in place. */
        var sealedMeta: String? = null,
    )

    class Membership(
        var departed: Boolean = false,
        var manifest: MockManifest? = null,
        var manifestVersion: Long? = null,
        /** The union position up to which the device said it holds every photo of the others; `null` before any. */
        var receivedPosition: Long? = null,
        /** Whether the device's last report said it receives nothing (it shares only). */
        var receivesNothing: Boolean = false,
    )

    enum class JoinOutcome { ENROLLED, CLOSED, NO_SUCH_EVENT }

    enum class PublishOutcome { APPLIED, OLDER, NOT_A_MEMBER, NO_SUCH_EVENT, COMPLETED }

    val events = mutableMapOf<String, Event>()
    val memberships = mutableMapOf<Pair<String, String>, Membership>()
    val deviceConfigs = mutableMapOf<String, PushRegistration>()
    val deviceConfigWrites = mutableMapOf<String, Int>()
    val publishes = mutableMapOf<Pair<String, String>, Int>()

    /** Reads of each event's union and of its details, as the backend served them — what a device cost it. */
    val unionReads = mutableMapOf<String, Int>()
    val eventReads = mutableMapOf<String, Int>()
    val pushes = mutableListOf<SentPush>()

    /**
     * The union log (decision record `changes/incremental-union`, D4): every asset an event's union gained or lost, in
     * one global order — what a delta read is served from — and every read of it.
     */
    class Change(val seq: Long, val eventId: String, val deviceId: String, val assetId: AssetId, val gained: Boolean)
    val changes = mutableListOf<Change>()
    var nextSeq = 1L
    val fetches = mutableMapOf<String, MutableList<UnionFetch>>()
    val challenges = mutableSetOf<String>()
    val minted = mutableSetOf<String>()

    /** The key each device attested with — what a renewal must assert with. */
    val attestedKeys = mutableMapOf<String, String>()

    @Volatile var offline = false

    @Volatile var failUnion = false

    @Volatile var refuseNextCredential = false

    @Volatile var refuseAttestation: DeviceRefusal? = null

    @Volatile var refuseAttestationDetail: String? = null
    val holds = mutableMapOf<BackendCall, OperatorHold>()

    /** The fault each operation answers with, and for which of its next requests. */
    val faults = mutableMapOf<String, OperationFault>()

    /** What an operator set [operationId]'s next request to be answered with, taken — or `null`. */
    fun takeFault(operationId: String): HttpResult? {
        val set = faults[operationId] ?: return null
        val next = when {
            set.skipped > 0 -> set.copy(skipped = set.skipped - 1)
            set.left > 1 -> set.copy(left = set.left - 1)
            else -> null
        }
        if (next == null) faults.remove(operationId) else faults[operationId] = next
        return set.answer.takeIf { set.skipped == 0 }
    }

    /** A read of the event's details reached the backend — counted before an operator's hold answers it. */
    fun countEventRead(eventId: String) {
        eventReads[eventId] = (eventReads[eventId] ?: 0) + 1
    }

    @Volatile var nextEventId: String? = null

    @Volatile var minAppVersion: String? = null

    /** Wait while an operator holds [call] — outside the lock, which the operator's release needs. */
    suspend fun awaitRelease(call: BackendCall) {
        locked { holds[call] }?.let { hold ->
            watcher.told(WorldEvent.BackendHeld(call))
            hold.await()
        }
    }

    /** Who is told what this backend records, as it records it — the control channel's event stream, or no one. */
    @Volatile var watcher: BackendWatcher = BackendWatcher {}

    /**
     * TEST-WORLD ONLY: what opens a sealed name with a key a mocked device drew (`EventKeyLedger.openedName`) — what a
     * real backend can never do, kept out of every route and used only for what the world observes ([readableName]).
     */
    @Volatile var nameOpeners: List<(keyId: String, sealedMeta: String) -> String?> = emptyList()

    fun issueChallenge(): String = "in-memory-challenge-${challenges.size + 1}".also { challenges += it }

    /**
     * A well-formed token, distinct per mint — `<deviceId>.<expiry>.<signature>`, as the real backend's — that lives
     * [TOKEN_LIFETIME_SECONDS] from now on this backend's clock; its signature is the challenge it was minted over.
     */
    fun mint(deviceId: String, challenge: String): String =
        "$deviceId.${now().epochSeconds + TOKEN_LIFETIME_SECONDS}.$challenge".also { minted += it }

    /** The minimum a build declaring [declared] falls short of, or null while the gate is off or the build is new enough. */
    fun minimumRefusing(declared: String?): String? {
        val minimum = minAppVersion ?: return null
        if (declared != null && compareAppVersions(declared, minimum) >= 0) return null
        return minimum
    }

    fun join(eventId: String, deviceId: String): JoinOutcome {
        val event = events[eventId] ?: return JoinOutcome.NO_SUCH_EVENT
        // A completed event admits nobody, a returning device included, as the real enrolment's existence test.
        if (event.completed) return JoinOutcome.CLOSED
        val existing = memberships[eventId to deviceId]
        if (existing != null) {
            // A rejoin clears the stored version, as the real enrolment does: a device whose counter restarted must
            // not have every publish refused as older.
            existing.departed = false
            existing.manifestVersion = null
            // A rejoined device has settled nothing yet for its new membership.
            existing.manifest = existing.manifest?.withFinal(false)
            watcher.told(WorldEvent.MemberJoined(eventId, deviceId))
            return JoinOutcome.ENROLLED
        }
        // An open event admits any number of devices (decision record `changes/remove-event-device-cap`, D3).
        memberships[eventId to deviceId] = Membership()
        watcher.told(WorldEvent.MemberJoined(eventId, deviceId))
        return JoinOutcome.ENROLLED
    }

    fun publish(eventId: String, deviceId: String, manifest: MockManifest): PublishOutcome {
        val event = events[eventId] ?: return PublishOutcome.NO_SUCH_EVENT
        if (event.completed) return PublishOutcome.COMPLETED
        val membership = memberships[eventId to deviceId] ?: return PublishOutcome.NOT_A_MEMBER
        val held = membership.manifestVersion
        val incoming = manifest.version
        // An older snapshot landing last is answered, and changes nothing: one at least as new is already there.
        if (held != null && incoming != null && incoming < held) {
            return PublishOutcome.OLDER
        }
        val before = servable(eventId, deviceId)
        val declared = membership.manifest?.assets.orEmpty().mapTo(mutableSetOf()) { it.assetId.value }
        membership.manifest = manifest
        membership.manifestVersion = incoming
        publishes[eventId to deviceId] = (publishes[eventId to deviceId] ?: 0) + 1
        val after = servable(eventId, deviceId)
        logChanges(eventId, deviceId, before, after)
        val declaring = manifest.assets.mapTo(mutableSetOf()) { it.assetId.value }
        watcher.told(
            WorldEvent.ManifestPublished(
                eventId,
                deviceId,
                incoming,
                added = (declaring - declared).sorted(),
                withdrawn = (declared - declaring).sorted(),
                final = manifest.final,
            ),
        )
        // Nothing closes. A settled declaration is kept as declared, whenever it comes: a device settles once its
        // member's own range has ended, which may be before the event's end (the real route does the same, which the
        // Backend contract pins against the real api/). Only a publish that made something newly servable wakes
        // anyone, as on the real route.
        if (!before.containsAll(after)) notifyMembers(eventId, deviceId, announce = true)
        return PublishOutcome.APPLIED
    }

    /**
     * A leave: the membership is gone, and keeps what it shared in the union. Whether the member left having
     * everything (`done` or `left` on the real backend) is observable through no route, so the mock keeps no record of
     * it.
     */
    fun leave(eventId: String, deviceId: String) {
        val membership = memberships[eventId to deviceId]?.takeUnless { it.departed } ?: return
        membership.departed = true
        watcher.told(WorldEvent.MemberLeft(eventId, deviceId))
    }

    /**
     * What a present member said it received: the highest [position] reported, never lowered, and whether it
     * [receivesNothing] as its LATEST report says — `false` for a device that is not in the event, as the real route
     * answers it.
     */
    fun received(eventId: String, deviceId: String, position: Long, receivesNothing: Boolean = false): Boolean {
        val membership = memberships[eventId to deviceId]?.takeUnless { it.departed } ?: return false
        membership.receivedPosition = maxOf(membership.receivedPosition ?: -1L, position)
        membership.receivesNothing = receivesNothing
        watcher.told(WorldEvent.ReceivedReported(eventId, deviceId, position, receivesNothing))
        return true
    }

    /** The event's present members, how many of them settled, and how many are still sharing. */
    fun members(eventId: String): MemberTally {
        val active = present(eventId)
        return MemberTally(
            active.size,
            active.values.count { it.manifest?.final == true },
            active.count { (key, m) -> !sharedAll(eventId, key.second, m) },
        )
    }

    /** The sweep's completion: memberships and their assets go, the record stays. */
    fun complete(eventId: String) {
        val event = events[eventId] ?: return
        event.completed = true
        watcher.told(WorldEvent.EventDeleted(eventId))
        memberships.keys.filter { it.first == eventId }.forEach { memberships.remove(it) }
        // The union log goes with the photos.
        changes.removeAll { it.eventId == eventId }
        fetches.remove(eventId)
    }

    /** The position [eventId]'s union stands at: its last gain's, or 0 before any. */
    fun position(eventId: String): Long = changes.lastOrNull { it.eventId == eventId && it.gained }?.seq ?: 0L

    /**
     * The union from [after] — only the assets gained past it, still through the union's own filter — and the position
     * it covers; `null` for an unknown event. Logs the read under [reader].
     */
    fun unionPage(
        eventId: String,
        after: Long?,
        reader: String?,
        trigger: String?,
    ): Pair<List<Pair<String, MockManifestAsset>>, Long>? {
        val all = union(eventId) ?: return null
        val position = position(eventId)
        val page = if (after == null) {
            all
        } else {
            val since = changes.filter { it.eventId == eventId && it.gained && it.seq > after }
                .mapTo(mutableSetOf()) { it.deviceId to it.assetId }
            all.filter { (deviceId, asset) -> (deviceId to asset.assetId) in since }
        }
        if (!events.getValue(eventId).completed) {
            fetches.getOrPut(eventId) { mutableListOf() } += UnionFetch(reader, trigger, after, position, page.size)
        }
        return page to position
    }

    internal fun logChanges(eventId: String, deviceId: String, before: Set<AssetId>, after: Set<AssetId>) {
        fun log(asset: AssetId, gained: Boolean) {
            changes += Change(nextSeq++, eventId, deviceId, asset, gained)
            watcher.told(WorldEvent.UnionChanged(eventId, deviceId, asset.value, gained))
        }
        (after - before).sorted().forEach { log(it, gained = true) }
        (before - after).sorted().forEach { log(it, gained = false) }
    }

    /** Every member's complete assets — an asset is served once every resource it declares has landed. */
    fun union(eventId: String): List<Pair<String, MockManifestAsset>>? {
        if (eventId !in events) return null
        return memberships.filterKeys { it.first == eventId }.flatMap { (key, membership) ->
            val deviceId = key.second
            val landed = landed(eventId, deviceId)
            membership.manifest?.assets.orEmpty()
                .filter { asset -> asset.resources.isNotEmpty() && asset.landedIn(landed) }
                .map { deviceId to it }
        }
    }

    /**
     * The event's DECLARED total — what a member's received total counts — as the real union read's
     * `SnapSync-Declared` header answers it: every asset the whole [union] serves, plus every asset a member still in
     * the event declares that is not complete yet. A departed member's undelivered assets never land, so they do not
     * count.
     */
    fun declared(eventId: String): Long {
        val complete = union(eventId)?.size ?: return 0L
        val pending = present(eventId).entries.sumOf { (key, membership) ->
            val landed = landed(eventId, key.second)
            membership.manifest?.assets.orEmpty().count { asset -> asset.resources.isEmpty() || !asset.landedIn(landed) }
        }
        return (complete + pending).toLong()
    }

    /** [file] stored for [deviceId] in [eventId] — [bytes] the object stored, or `null` for an operator's deposit. */
    @OptIn(ExperimentalEncodingApi::class)
    fun deposit(eventId: String, deviceId: String, file: DeviceFile, bytes: ByteArray? = null) {
        val was = servable(eventId, deviceId)
        storedFiles.getOrPut(eventId to deviceId) { mutableSetOf() } += file
        watcher.told(
            WorldEvent.BytesStored(
                eventId,
                deviceId,
                file.assetId.value,
                ResourceRoleText.of(file.role),
                bytes?.let(Base64::encode),
            ),
        )
        // After the write, as the real byte route does: when this byte completed an asset, the event logs the gain and
        // wakes its other members.
        val now = servable(eventId, deviceId)
        logChanges(eventId, deviceId, was, now)
        if (!was.containsAll(now)) notifyMembers(eventId, deviceId, announce = true)
    }

    /** The event [deviceId] is still in — where an event-less byte route files its upload — or `null`. */
    fun presentEventOf(deviceId: String): String? =
        memberships.entries.firstOrNull { (key, m) -> key.second == deviceId && !m.departed && events[key.first]?.completed == false }
            ?.key?.first

    /** An upload of [bytes] to [url] with [headers], as the byte route takes it: the status it answers. */
    fun receive(url: String, headers: Map<String, String>, bytes: ByteArray? = null): Int {
        val version = headers.entries.firstOrNull { it.key.equals(Limits.VERSION_HEADER, ignoreCase = true) }?.value
        if (minimumRefusing(version) != null) return UPGRADE_REQUIRED
        val route = url.substringAfter("/files/devices/", missingDelimiterValue = "")
        // `/events/<event>/files/devices/…` names its event; the event-less form of an earlier build does not.
        val named = url.substringBefore("/files/devices/").substringAfter("/events/", missingDelimiterValue = "")
            .takeIf { it.isNotEmpty() }?.let(::percentDecoded)
        val segments = route.substringBefore('?').split('/').map(::percentDecoded)
        val filename = route.substringAfter('?', "").split('&')
            .firstOrNull { it.startsWith("filename=") }?.removePrefix("filename=")?.let(::percentDecoded)
        val role = segments.getOrNull(2)?.let { wire -> ResourceRoleText.parse(wire) }
        if (segments.size != 3 || role == null || !AssetId.isCanonical(segments[1]) || filename.isNullOrEmpty()) return BAD_REQUEST
        if (offline) return BAD_GATEWAY
        val deviceId = segments[0]
        // The byte route is gated like every other: a token this backend minted, unexpired, for the device it names.
        val token = headers.entries.firstOrNull { it.key.equals(AUTHORIZATION, ignoreCase = true) }?.value
            ?.removePrefix("Bearer ")?.trim()
        if (token == null || !authorizes(token)) return UNAUTHORIZED
        if (token.substringBefore('.') != deviceId) return FORBIDDEN
        val eventId = when (named) {
            // Only a member still in the event writes into it.
            null -> presentEventOf(deviceId) ?: return CONFLICT
            else -> named.takeIf { isPresent(it, deviceId) } ?: return FORBIDDEN
        }
        // An encrypted event takes a file's name only sealed — its shape is all a backend can check (decision record
        // `changes/seal-file-names`, D3).
        if (events[eventId]?.keyId != null && SealedMetaFormat.decode(filename) !is EnvelopeRead.Read) return BAD_REQUEST
        deposit(eventId, deviceId, DeviceFile(AssetId.parse(segments[1])!!, role, filename), bytes)
        val key = "$eventId/$deviceId/${segments[1]}/${ResourceRoleText.of(role)}"
        val shaHeader = Routes.UploadResource.HEADER_X_SNAPSYNC_SHA256
        val sha256 = headers.entries.firstOrNull { it.key.equals(shaHeader, ignoreCase = true) }?.value
        if (sha256 == null) landedSha256 -= key else landedSha256[key] = sha256
        partial -= key
        return CREATED
    }

    /** Whether [deviceId] is still a member of [eventId] — who may write into it, and ask where its upload stands. */
    fun mayUpload(eventId: String, deviceId: String): Boolean = isPresent(eventId, deviceId)

    private fun isPresent(eventId: String, deviceId: String): Boolean =
        memberships[eventId to deviceId]?.departed == false && events[eventId]?.completed == false

    internal fun servable(eventId: String, deviceId: String): Set<AssetId> =
        union(eventId).orEmpty().filter { it.first == deviceId }.mapTo(mutableSetOf()) { it.second.assetId }

    /**
     * Every OTHER active member of [eventId] holding a push registration — at most
     * [BackendMock.FANOUT_MAX_RECIPIENTS] of them, picked at random as the real fan-out does — is sent one silent push,
     * recorded here. A wake that [announce]s a gain names the union position.
     */
    private fun notifyMembers(eventId: String, publisherId: String, announce: Boolean) {
        val seq = if (announce) position(eventId) else null
        val recipients = memberships
            .filter { (key, membership) -> key.first == eventId && key.second != publisherId && !membership.departed }
            .mapNotNull { (key, _) -> deviceConfigs[key.second]?.let { key.second to it.token } }
        // Sampled only past the bound, and kept in membership order, so a small event's pushes read as they always did.
        val woken = if (recipients.size <= BackendMock.FANOUT_MAX_RECIPIENTS) {
            recipients.toSet()
        } else {
            recipients.shuffled().take(BackendMock.FANOUT_MAX_RECIPIENTS).toSet()
        }
        recipients.filter { it in woken }.forEach { (deviceId, token) ->
            pushes += SentPush(eventId, deviceId, token, seq)
            watcher.told(WorldEvent.PushSent(eventId, deviceId, token))
        }
    }

    companion object {
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val CONFLICT = 409
        const val CREATED = 201
        const val UPGRADE_REQUIRED = 426
        const val BAD_GATEWAY = 502

        const val UNAUTHORIZED = 401
        const val AUTHORIZATION = "Authorization"

        /** How long a minted token lives: 30 days, the real backend's lifetime. */
        const val TOKEN_LIFETIME_SECONDS: Long = 30L * 24 * 60 * 60
    }
}

/**
 * Compare two `X.Y` marketing versions numerically, part by part; an unparseable version sorts oldest — as the real
 * gate does, so `0.10` is newer than `0.9`.
 */
internal fun compareAppVersions(a: String, b: String): Int {
    fun parts(v: String): List<Int>? =
        v.trim().takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() || c == '.' } }
            ?.split('.')?.map { it.toIntOrNull() ?: return null }
    val pa = parts(a)
    val pb = parts(b)
    if (pa == null) return if (pb == null) 0 else -1
    if (pb == null) return 1
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val d = (pa.getOrNull(i) ?: 0) - (pb.getOrNull(i) ?: 0)
        if (d != 0) return d
    }
    return 0
}

/** `%XX` escapes decoded byte-wise as UTF-8 — the byte route's path and query arrive as the app's request builder encoded them. */
internal fun percentDecoded(raw: String): String {
    val bytes = mutableListOf<Byte>()
    var i = 0
    while (i < raw.length) {
        val escaped = raw.takeIf { raw[i] == '%' && i + 2 <= raw.lastIndex }
            ?.substring(i + 1, i + 3)?.toIntOrNull(HEX)
        if (escaped != null) {
            bytes += escaped.toByte()
            i += 3
        } else {
            bytes += raw[i].toString().encodeToByteArray().toList()
            i++
        }
    }
    return bytes.toByteArray().decodeToString()
}

private const val HEX = 16

/** The memberships of [eventId] still in it. */
internal fun BackendState.present(eventId: String) =
    memberships.filter { (key, m) -> key.first == eventId && !m.departed }

/** Whether [membership] of [deviceId] has SHARED everything: settled, and every resource it declares landed. */
internal fun BackendState.sharedAll(eventId: String, deviceId: String, membership: BackendState.Membership): Boolean {
    val landed = landed(eventId, deviceId)
    return membership.manifest?.final == true && membership.manifest?.assets.orEmpty().all { it.landedIn(landed) }
}

/**
 * What has landed for [deviceId] in [eventId], by asset and role — the identity the real union compares a declaration
 * with (`completeAssets`); what a resource is called arrives with its bytes, and a manifest names none.
 */
internal fun BackendState.landed(eventId: String, deviceId: String): Set<Pair<AssetId, ResourceRole>> =
    storedFiles[eventId to deviceId].orEmpty().mapTo(mutableSetOf()) { it.assetId to it.role }

/** The file landed for [deviceId]'s [asset] as its [role] in [eventId], or `null` before its bytes arrive. */
internal fun BackendState.landedFile(
    eventId: String,
    deviceId: String,
    asset: AssetId,
    role: ResourceRole,
): DeviceFile? =
    storedFiles[eventId to deviceId].orEmpty().firstOrNull { it.assetId == asset && it.role == role }

/** Whether every resource this asset declares has landed. */
private fun MockManifestAsset.landedIn(landed: Set<Pair<AssetId, ResourceRole>>): Boolean =
    resources.all { (assetId to it.role) in landed }

/**
 * Whether [eventId] is FINISHED now: its open-until date has passed, someone joined it, and every member still in it
 * shared everything and either receives nothing or holds every photo of the others up to the union's position.
 */
internal fun BackendState.finished(eventId: String): Boolean {
    val event = events[eventId] ?: return false
    if (event.openUntil >= now() || memberships.keys.none { it.first == eventId }) return false
    val head = position(eventId)
    return present(eventId).all { (key, m) ->
        sharedAll(eventId, key.second, m) && (m.receivesNothing || (m.receivedPosition ?: -1L) >= head)
    }
}

/**
 * The `closedAt` builds that predate open-until dates read (`PENDING_CLEANUPS.md`): set for a completed event, and
 * otherwise once the open-until date has passed and everyone still in the event has shared everything — as the real
 * route derives it.
 */
internal fun BackendState.closedForOldBuilds(eventId: String): Boolean {
    val event = events[eventId] ?: return false
    if (event.completed) return true
    if (event.openUntil >= now() || memberships.keys.none { it.first == eventId }) return false
    return present(eventId).all { (key, m) -> sharedAll(eventId, key.second, m) }
}

/** A device id the backend holds, as the app reads it — every one is a canonical UUID, as the routes accept no other. */
internal fun deviceIdOf(text: String): DeviceId = requireNotNull(DeviceId.parse(text)) { "not a device id: '$text'" }

/** Told what the backend records, on the requesting thread, before the request goes on. */
fun interface BackendWatcher {
    fun told(event: WorldEvent.Backend)
}

/**
 * Whether [token] authorizes a request now, as the real gate judges one: minted here, and not past its expiry (valid
 * while `now <= expiry`). The device it acts for rides inside it.
 */
internal fun BackendState.authorizes(token: String): Boolean =
    token in minted && (token.split('.').getOrNull(1)?.toLongOrNull() ?: 0) >= now().epochSeconds

/** Refuses an [operation] the device API does not declare. */
private fun declared(operation: String) = require(operation in BackendRouter.OPERATION_IDS) {
    val known = BackendRouter.OPERATION_IDS.sorted().joinToString("|")
    "operation must be one of the device API's operationIds ($known), was '$operation'"
}

/**
 * An OS transfer's `PUT` whose connection dropped once [arrived] bytes of its body had: what arrived is kept for an
 * upload that declared its file's SHA-256, counted from the byte it was resumed at, as the real route keeps it
 * (`api/src/routes/resumable-upload.ts`). One without a digest cannot resume, and keeps nothing.
 */
internal fun BackendState.receiveCut(url: String, headers: Map<String, String>, arrived: Long) {
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    val sha256 = header(Routes.UploadResource.HEADER_X_SNAPSYNC_SHA256) ?: return
    val from = header(Routes.UploadResource.HEADER_CONTENT_RANGE)
        ?.removePrefix("bytes ")?.substringBefore('-')?.toLongOrNull() ?: 0
    val (device, asset, role) = url.substringAfter("/files/devices/").substringBefore('?').split('/')
    val event = url.substringBefore("/files/devices/").substringAfter("/events/")
    if (!mayUpload(event, device)) return
    partial["$event/$device/$asset/$role"] = sha256 to from + arrived
}

/** An operator's [answer] for one operation: given to its next [left] requests, once [skipped] more have passed. */
internal data class OperationFault(val answer: HttpResult, val left: Int, val skipped: Int)

/** An event's present members, how many of them settled, and how many are still sharing — as the mock counts them. */
class MemberTally(val active: Int, val settled: Int, val waitingFor: Int)

/**
 * Lets the world read the names of the events [opener]'s device sealed (see [BackendState.nameOpeners]) — test-world
 * only, and never consulted by a route.
 */
internal fun BackendMock.opensSealedNamesWith(opener: (keyId: String, sealedMeta: String) -> String?) {
    state.nameOpeners = state.nameOpeners + opener
}

/** [event]'s name as the world reads it: the readable one, or its sealed record opened by a mocked device's key. */
internal fun BackendState.readableName(event: BackendState.Event): String? = event.name ?: run {
    val sealed = event.sealedMeta ?: return@run null
    val keyId = event.keyId ?: return@run null
    nameOpeners.firstNotNullOfOrNull { it(keyId, sealed) }
}
