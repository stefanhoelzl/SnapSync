@file:OptIn(ExperimentalEncodingApi::class)

package app.snapsync.mock

import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.crash.CrashEvent
import app.snapsync.domain.crash.CrashLevel
import app.snapsync.domain.crash.Crumb
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.format.ResourceRoleText
import app.snapsync.levers.SentPush
import app.snapsync.levers.UnionFetch
import app.snapsync.ports.EncryptionSlots
import app.snapsync.ports.FileArea
import app.snapsync.ports.GalleryAsset
import app.snapsync.ports.GalleryAssetResources
import app.snapsync.ports.GalleryResource
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.PlatformAssetId
import app.snapsync.ports.ResourceKind
import app.snapsync.ports.SecureSlot
import app.snapsync.ports.SecureStoreRead
import app.snapsync.ports.TransferFailure
import app.snapsync.ports.TransferNetwork
import app.snapsync.ports.TrustSlots
import app.snapsync.ports.UploadTarget
import app.snapsync.ports.WakeCadence
import app.snapsync.ports.WakeId
import app.snapsync.ports.WakeNetwork
import app.snapsync.ports.WakeTrigger
import app.snapsync.wire.models.PushRegistration
import kotlinx.datetime.TimeZoneContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * **What a mocked system keeps, as text** (`docs/control-channel.md`, "Launch-time adapters") — the durable state each
 * mock of a [MockDevice] holds, encoded one system at a time so a process restores only the systems its adapter choice
 * mocks.
 *
 * Durable means what the real system keeps across the app's process — the backend's events, the library's photos, the
 * operating system's queued jobs — and nothing a process holds: registered handlers, open observers, background-time
 * holds (a dead process's never end), a held-open deferred. Those start empty in every process, as on a device.
 *
 * The databases are not here: a persisted adapter choice's databases are FILES ([app.snapsync.mock.DatabasesMock]'s
 * directory), which persist themselves and are shared across processes as files are.
 */
object MockState {
    /** [system]'s durable state on [device], or `null` for a system that keeps none. */
    fun encode(device: MockDevice, system: MockedSystem): String? = CODECS[system]?.encode?.invoke(device)

    /** Put [text] — an [encode] of [system] — back into [device]'s mock of it. */
    fun restore(device: MockDevice, system: MockedSystem, text: String) {
        CODECS[system]?.restore?.invoke(device, text)
    }
}

private val json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/** One system's text: how its durable state is written, and how it is put back. */
private class Codec(val encode: (MockDevice) -> String?, val restore: (MockDevice, String) -> Unit)

/** A system whose state is one [serializer]'s value: [write] reads it off the device, [read] puts it back. */
private fun <D> codec(serializer: KSerializer<D>, write: (MockDevice) -> D, read: (MockDevice, D) -> Unit) = Codec(
    encode = { json.encodeToString(serializer, write(it)) },
    restore = { device, text -> read(device, json.decodeFromString(serializer, text)) },
)

/** A system whose whole state is a few named scalars. */
private fun scalars(write: (MockDevice) -> Map<String, String>, read: (MockDevice, Map<String, String>) -> Unit) =
    codec(StringsDto.serializer(), { StringsDto(write(it)) }, { device, dto -> read(device, dto.values) })

/**
 * Every system that keeps something — the databases (files), the background-time holds, the links, the screen and the
 * process information (a process's own) keep nothing here.
 */
private val CODECS: Map<MockedSystem, Codec> = mapOf(
    MockedSystem.BACKEND to codec(
        BackendDto.serializer(),
        { device -> device.backend.state.locked { BackendDto.of(device.backend.state, EventKeysDto.of(device.eventKeys)) } },
        { d, dto ->
            d.backend.state.locked { dto.into(d.backend.state) }
            dto.eventKeys.into(d.eventKeys)
        },
    ),
    MockedSystem.LIBRARY to codec(
        LibraryDto.serializer(),
        { it.library.state.locked { LibraryDto.of(it.library.state) } },
        { d, dto -> d.library.state.locked { dto.into(d.library.state) } },
    ),
    MockedSystem.FILES to codec(FilesDto.serializer(), { FilesDto.of(it.disk) }, { d, dto -> dto.into(d.disk) }),
    MockedSystem.PREFERENCES to scalars({
        it.preferences.values.snapshot()
    }, { device, values -> device.preferences.values.putAll(values) }),
    MockedSystem.KEYCHAIN to codec(
        KeychainDto.serializer(),
        { KeychainDto.of(it.keychain.items.snapshot()) },
        { d, dto -> dto.into(d.keychain.items) },
    ),
    MockedSystem.INTEGRITY to codec(
        EnclaveDto.serializer(),
        { it.enclave.keys.snapshot().let { (generated, held) -> EnclaveDto(generated, held) } },
        { device, keys -> device.enclave.keys.restore(keys.generated, keys.held) },
    ),
    MockedSystem.CRASH_REPORTER to codec(
        CrashDumpsDto.serializer(),
        {
            CrashDumpsDto(
                it.crashReporter.dumps.cell.value.map(CrashDto::of),
                it.crashReporter.events.cell.value.map(CrashDto::of),
            )
        },
        { device, dto ->
            device.crashReporter.dumps.cell.value = dto.dumps.map { it.event() }
            device.crashReporter.events.cell.value = dto.events.map { it.event() }
        },
    ),
    MockedSystem.NETWORK to scalars(
        { mapOf(ACCESS to accessName(it.connectivity.cell.value)) },
        { device, values -> values[ACCESS]?.let { device.connectivity.cell.value = accessNamed(it) } },
    ),
    MockedSystem.DEVICE_CONDITIONS to scalars(
        { DeviceConditionsText.encode(it.deviceConditions.cell.value) },
        { device, values -> device.deviceConditions.cell.value = DeviceConditionsText.apply(device.deviceConditions.cell.value, values) },
    ),
    MockedSystem.CLOCK to codec(
        ClockDto.serializer(),
        { ClockDto(it.clock.now.toEpochMilliseconds(), it.clock.zone.id) },
        { device, clock ->
            device.clock.now = Instant.fromEpochMilliseconds(clock.nowEpochMillis)
            device.clock.zone = TimeZoneContext.System.get(clock.zone)
        },
    ),
    MockedSystem.WAKE to codec(WakeDto.serializer(), { WakeDto.of(it.wakes) }, { d, dto -> dto.into(d.wakes) }),
    MockedSystem.EXTENSION_REGISTRY to scalars(
        { device ->
            mapOf(
                CARRIED to device.extensionRegistry.carried.toString(),
                REGISTERED to device.extensionRegistry.record.value.toString(),
            )
        },
        { device, values ->
            values[CARRIED]?.let { device.extensionRegistry.carried = it.toBoolean() }
            values[REGISTERED]?.let { device.extensionRegistry.record.value = it.toBoolean() }
        },
    ),
    MockedSystem.UPLOAD_QUEUE to codec(
        QueueDto.serializer(),
        { it.uploadQueue.locked { QueueDto.of(it.uploadQueue) } },
        { d, dto -> d.uploadQueue.locked { dto.into(d.uploadQueue) } },
    ),
    MockedSystem.UPLOAD_SESSION to codec(
        SessionDto.serializer(),
        { it.uploadSession.locked { SessionDto.of(it.uploadSession) } },
        { d, dto -> d.uploadSession.locked { dto.into(d.uploadSession) } },
    ),
    MockedSystem.DOWNLOADS to codec(
        DownloadsDto.serializer(),
        { device ->
            val started = device.downloads.locked { device.downloads.started.toList() }
            DownloadsDto(started.map(StartedDto::of), device.downloads.drains)
        },
        { device, dto ->
            device.downloads.locked {
                device.downloads.started += dto.started.map { it.started() }
                device.downloads.drains = dto.drains
            }
        },
    ),
    MockedSystem.LIFECYCLE to scalars(
        { mapOf(EVER_ACTIVE to it.lifecycle.everActive.toString()) },
        { device, values -> values[EVER_ACTIVE]?.let { device.lifecycle.everActive = it.toBoolean() } },
    ),
    MockedSystem.PUSH to scalars(
        { device ->
            val push = device.pushService
            listOfNotNull(
                REGISTRATIONS to push.registrations.toString(),
                push.issued?.let { ISSUED to it },
            ).toMap()
        },
        { device, values ->
            values[REGISTRATIONS]?.let { device.pushService.registrations = it.toInt() }
            device.pushService.issued = values[ISSUED]
        },
    ),
    MockedSystem.SYSTEM_UI to codec(
        SystemUiDto.serializer(),
        {
            SystemUiDto(it.systemUi.shared.value, it.systemUi.opened.value, it.systemUi.settings.value, it.systemUi.sharedTitles.value)
        },
        { device, ui ->
            device.systemUi.sharedCell.value = ui.shared
            device.systemUi.sharedTitlesCell.value = ui.sharedTitles
            device.systemUi.openedCell.value = ui.opened
            device.systemUi.settings.value = ui.settings
        },
    ),
)

private const val ACCESS = "access"
private const val CARRIED = "carried"
private const val REGISTERED = "registered"
private const val EVER_ACTIVE = "everActive"
private const val REGISTRATIONS = "registrations"
private const val ISSUED = "issued"

@Serializable
private class StringsDto(val values: Map<String, String>)

@Serializable
private class FilesDto(
    val shared: Map<String, String>,
    val private: Map<String, String>,
    val denied: List<Pair<String, String>>,
) {
    fun into(disk: FileSystemMock) {
        disk.shared.putAll(shared.mapValues { Base64.decode(it.value) })
        disk.private.putAll(private.mapValues { Base64.decode(it.value) })
        disk.denied.putAll(denied.associate { (FileArea.valueOf(it.first) to it.second) to Unit })
    }

    companion object {
        fun of(disk: FileSystemMock) = FilesDto(
            shared = disk.shared.snapshot().mapValues { Base64.encode(it.value) },
            private = disk.private.snapshot().mapValues { Base64.encode(it.value) },
            denied = disk.denied.snapshot().keys.map { it.first.name to it.second },
        )
    }
}

@Serializable
private class SlotDto(
    val service: String,
    val account: String,
    val shared: Boolean,
    val value: String,
)

@Serializable
private class KeychainDto(val slots: List<SlotDto>) {
    /**
     * Back into [items], each at the slot the app addresses it by — the slots are the app's own (`TrustSlots`,
     * `EncryptionSlots`), so a stored item names one of them; an item that names none is one no build of the app would
     * read, and stays behind.
     */
    fun into(items: MutableMap<SecureSlot, SecureStoreRead.Found>) {
        slots.forEach { dto ->
            KNOWN_SLOTS.firstOrNull { it.service == dto.service && it.account == dto.account && it.shared == dto.shared }
                ?.let { items[it] = SecureStoreRead.Found(dto.value) }
        }
    }

    companion object {
        private val KNOWN_SLOTS = listOf(
            TrustSlots.DEVICE_ID,
            TrustSlots.ATTEST_TOKEN,
            TrustSlots.ATTEST_KEY_ID,
            EncryptionSlots.EVENT_KEY,
        )

        fun of(items: Map<SecureSlot, SecureStoreRead.Found>) = KeychainDto(
            items.map { (slot, found) ->
                SlotDto(
                    slot.service,
                    slot.account,
                    slot.shared,
                    found.value,
                )
            },
        )
    }
}

@Serializable
private class EnclaveDto(val generated: Int, val held: List<String>)

@Serializable
private class ClockDto(val nowEpochMillis: Long, val zone: String)

@Serializable
private class SystemUiDto(
    val shared: List<String>,
    val opened: List<String>,
    val settings: Int,
    // Defaulted: a state saved before shares carried a title still restores.
    val sharedTitles: List<String> = emptyList(),
)

@Serializable
private class StartedDto(
    val url: String,
    val description: String,
    val cancelled: Boolean,
    val finished: Boolean,
    /** The rule the transfer started under; a state saved before rules existed reads as any network. */
    val network: String = TransferNetwork.ANY.name,
    /** When the transfer's signed link stops opening; absent in a state saved before links expired. */
    val linkExpiresMillis: Long? = null,
) {
    fun started() = DownloadSessionMock.Started(
        url,
        description,
        TransferNetwork.valueOf(network),
        linkExpiresMillis?.let(Instant::fromEpochMilliseconds),
    ).also {
        it.cancelled = cancelled
        it.finished = finished
    }

    companion object {
        fun of(transfer: DownloadSessionMock.Started) = StartedDto(
            transfer.url,
            transfer.description,
            transfer.cancelled,
            transfer.finished,
            transfer.network.name,
            transfer.linkExpires?.toEpochMilliseconds(),
        )
    }
}

@Serializable
private class DownloadsDto(val started: List<StartedDto>, val drains: Int = 0)

@Serializable
private class LiveDto(
    val tag: String,
    val url: String,
    val headers: Map<String, String>,
    val network: String,
    val from: Long,
    /** What the transfer sends, or `null` for filler. */
    val bytes: String?,
)

/** The app's upload session: the operating system's transfers, and what its operator set. */
@Serializable
private class SessionDto(
    val live: List<LiveDto> = emptyList(),
    val created: List<String> = emptyList(),
    val cancelledByForceQuit: List<String> = emptyList(),
    val handbacks: Int = 0,
    val drains: Int = 0,
    val inProcess: Boolean = false,
    val failsAtOnce: Boolean = false,
    val transferLimit: Int = UploadSessionMock.LIVE_CAP,
) {
    fun into(session: UploadSessionMock) {
        session.live += live.map {
            val target = UploadTarget(it.url, it.headers, TransferNetwork.valueOf(it.network))
            UploadSessionMock.Live(it.tag, target, it.from, it.bytes?.let(Base64::decode))
        }
        session.created += created
        session.cancelledByForceQuit += cancelledByForceQuit
        session.handbacks = handbacks
        session.drains = drains
        session.inProcess = inProcess
        session.failsAtOnce = failsAtOnce
        session.transferLimit = transferLimit
    }

    companion object {
        fun of(session: UploadSessionMock) = SessionDto(
            live = session.live.map {
                LiveDto(
                    it.tag,
                    it.target.url,
                    it.target.headers,
                    it.target.network.name,
                    it.from,
                    it.bytes?.let(Base64::encode),
                )
            },
            created = session.created.toList(),
            cancelledByForceQuit = session.cancelledByForceQuit.toList(),
            handbacks = session.handbacks,
            drains = session.drains,
            inProcess = session.inProcess,
            failsAtOnce = session.failsAtOnce,
            transferLimit = session.transferLimit,
        )
    }
}

/** The keys this device drew for encrypted events, and the key id each of its events was created with. */
@Serializable
private class EventKeysDto(val drawn: List<String> = emptyList(), val keyIds: Map<String, String> = emptyMap()) {
    fun into(keys: EventKeyLedger) = keys.restore(drawn.map(Base64::decode), keyIds)

    companion object {
        fun of(
            keys: EventKeyLedger,
        ): EventKeysDto = keys.snapshot().let { (drawn, ids) -> EventKeysDto(drawn.map(Base64::encode), ids) }
    }
}

@Serializable
private class TriggerDto(
    val id: String,
    val kind: String,
    val earliestMillis: Long? = null,
    /** The form from before the mobile-data rule: `true` read as [WakeNetwork.ANY], `false` as [WakeNetwork.NONE]. */
    val requiresNetwork: Boolean? = null,
    val maxDelayMillis: Long? = null,
    val cadence: String? = null,
    val network: String? = null,
) {
    fun trigger(): WakeTrigger = when (kind) {
        LIBRARY_CHANGE -> WakeTrigger.LibraryChange(maxDelayMillis!!.milliseconds)
        else -> WakeTrigger.After(
            earliestMillis!!.milliseconds,
            network?.let(WakeNetwork::valueOf) ?: if (requiresNetwork == true) WakeNetwork.ANY else WakeNetwork.NONE,
            cadence?.let(WakeCadence::valueOf) ?: WakeCadence.BUSY,
        )
    }

    companion object {
        private const val AFTER = "after"
        private const val LIBRARY_CHANGE = "libraryChange"

        fun of(id: WakeId, trigger: WakeTrigger): TriggerDto = when (trigger) {
            is WakeTrigger.After -> TriggerDto(
                id.name,
                AFTER,
                trigger.earliest.inWholeMilliseconds,
                cadence = trigger.cadence.name,
                network = trigger.network.name,
            )
            is WakeTrigger.LibraryChange -> TriggerDto(
                id.name,
                LIBRARY_CHANGE,
                maxDelayMillis = trigger.maxDelay.inWholeMilliseconds,
            )
        }
    }
}

@Serializable
private class WakeDto(val pending: List<TriggerDto>, val scheduled: Int) {
    fun into(wakes: WakeMock) {
        wakes.pending.value = pending.associate { WakeId.valueOf(it.id) to it.trigger() }
        wakes.scheduled = scheduled
    }

    companion object {
        fun of(wakes: WakeMock) = WakeDto(
            pending = wakes.pending.value.map { (id, trigger) -> TriggerDto.of(id, trigger) },
            scheduled = wakes.scheduled,
        )
    }
}

@Serializable
private class CrumbDto(val level: String, val message: String?, val category: String?, val data: Map<String, String>)

@Serializable
private class CrashDto(
    val message: String?,
    val formatted: String?,
    val params: List<String>?,
    val fingerprint: List<String>,
    val breadcrumbs: List<CrumbDto>,
    val tags: Map<String, String>,
    val contexts: Map<String, Map<String, String>>,
) {
    /** The event as it left — its throwable is the process's, and stays behind. */
    fun event() = CrashEvent(
        message = message,
        formatted = formatted,
        params = params,
        fingerprint = fingerprint,
        breadcrumbs = breadcrumbs.map { Crumb(CrashLevel.valueOf(it.level), it.message, it.category, it.data) },
        tags = tags,
        contexts = contexts,
    )

    companion object {
        fun of(event: CrashEvent) = CrashDto(
            event.message,
            event.formatted,
            event.params,
            event.fingerprint,
            event.breadcrumbs.map { CrumbDto(it.level.name, it.message, it.category, it.data) },
            event.tags,
            event.contexts,
        )
    }
}

@Serializable
private class CrashDumpsDto(val dumps: List<CrashDto>, val events: List<CrashDto> = emptyList())

@Serializable
private class JobDto(
    /** The id of the library asset the job sends — the in-memory library's handle; `""` for another library's. */
    val asset: String,
    val contentType: String,
    val url: String,
    val headers: Map<String, String>,
    val state: String,
    /** What the platform said of the job's failure, `null` while it has none. */
    val failure: String?,
    val retriedOnce: Boolean,
    /** The rule the job was created under; a state saved before rules existed reads as any network. */
    val network: String = TransferNetwork.ANY.name,
)

@Serializable
private class QueueDto(
    val jobs: List<JobDto>,
    val created: List<Pair<String, String>>,
    val jobLimit: Int,
    val failCreate: Boolean,
) {
    fun into(queue: UploadQueueMock) {
        // A job's payload is the library resource the process that created it held: restored as the in-memory library's
        // handle of the same asset.
        jobs.forEach {
            queue.jobs += UploadQueueMock.Job(
                it.contentType,
                InMemoryResource(PlatformAssetId(it.asset)),
                UploadTarget(it.url, it.headers, TransferNetwork.valueOf(it.network)),
            ).apply {
                state = UploadQueueMock.JobState.valueOf(it.state)
                failure = it.failure?.let(::TransferFailure)
                retriedOnce = it.retriedOnce
            }
        }
        created.forEach { queue.created += CreatedUpload(it.first, it.second) }
        queue.jobLimit = jobLimit
        queue.failCreate = failCreate
    }

    companion object {
        fun of(queue: UploadQueueMock) = QueueDto(
            jobs = queue.jobs.map {
                JobDto(
                    (it.resource as? InMemoryResource)?.asset?.value.orEmpty(),
                    it.contentType,
                    it.target.url,
                    it.target.headers,
                    it.state.name,
                    it.failure?.detail,
                    it.retriedOnce,
                    it.target.network.name,
                )
            },
            created = queue.created.map { it.job to it.contentType },
            jobLimit = queue.jobLimit,
            failCreate = queue.failCreate,
        )
    }
}

@Serializable
private class EventDto(
    /** `null` for a sealed event, whose name is [sealedMeta] (decision record `changes/seal-event-name`). */
    val name: String?,
    val createdAtMillis: Long,
    val startsAtMillis: Long,
    val endsAtMillis: Long,
    /** Absent in a state saved before open-until dates: such an event is open until its end. */
    val openUntilMillis: Long? = null,
    val completed: Boolean = false,
    val keyId: String? = null,
    /** Absent in a state saved before names were sealed. */
    val sealedMeta: String? = null,
)

@Serializable
private class MembershipDto(
    val event: String,
    val device: String,
    val departed: Boolean,
    val manifest: String?,
    val manifestVersion: Long?,
    val receivedPosition: Long? = null,
)

@Serializable
private class CountDto(val event: String, val device: String, val count: Int)

@Serializable
private class StoredFileDto(
    val asset: String,
    val role: String,
    val filename: String,
    /** The SHA-256 its bytes were declared with; absent for an upload that declared none, or a state saved before. */
    val sha256: String? = null,
)

/** The backend's operator-set levers and counters. */
@Serializable
private class BackendLeversDto(
    val offline: Boolean,
    val failUnion: Boolean = false,
    val refuseNextCredential: Boolean,
    val refuseAttestation: DeviceRefusal? = null,
    val refuseAttestationDetail: String? = null,
    val minAppVersion: String?,
) {
    fun into(state: BackendState) {
        state.offline = offline
        state.failUnion = failUnion
        state.refuseNextCredential = refuseNextCredential
        state.refuseAttestation = refuseAttestation
        state.refuseAttestationDetail = refuseAttestationDetail
        state.minAppVersion = minAppVersion
    }
}

/** The backend's attestation: the challenges it issued, the tokens it minted, the key each device attested with. */
@Serializable
private class AttestDto(
    val challenges: List<String> = emptyList(),
    val minted: List<String> = emptyList(),
    val attestedKeys: Map<String, String> = emptyMap(),
) {
    fun into(state: BackendState) {
        state.challenges.addAll(challenges)
        state.minted.addAll(minted)
        state.attestedKeys.putAll(attestedKeys)
    }
}

@Serializable
private class BackendDto(
    val storedFiles: Map<String, List<StoredFileDto>>,
    val events: Map<String, EventDto>,
    val memberships: List<MembershipDto>,
    val deviceConfigs: Map<String, Triple<String, String, String>>,
    val deviceConfigWrites: Map<String, Int>,
    val publishes: List<CountDto>,
    val pushes: List<Triple<String, String, String>>,
    val levers: BackendLeversDto,
    /** The attestation the backend holds; defaulted, so a state saved before it loads (its tokens then re-minted). */
    val attest: AttestDto = AttestDto(),
    // The union log and its counter (decision record `changes/incremental-union`, D4): a device keeps its cursor across
    // a relaunch, so the positions it points into must survive one too. Defaulted, so a state saved before them loads.
    val unionLog: List<UnionChangeDto> = emptyList(),
    val nextSeq: Long = 1,
    val fetches: Map<String, List<UnionFetchDto>> = emptyMap(),
    /** Each push's announced position, by index into [pushes]; absent for a state saved before positions. */
    val pushSeqs: List<Long?> = emptyList(),
    /** The created events' keys; defaulted, so a state saved before them loads. */
    val eventKeys: EventKeysDto = EventKeysDto(),
) {
    fun into(state: BackendState) {
        // Keyed `<event>/<device>` since `per-event-storage-layout`; a key of a state saved before it names no event,
        // and its bytes belonged to none — they are not restored.
        storedFiles.forEach { (key, files) ->
            val event = key.substringBefore('/', missingDelimiterValue = "").ifEmpty { return@forEach }
            state.storedFiles[event to key.substringAfter('/')] = files.mapTo(mutableSetOf()) {
                DeviceFile(AssetId.parse(it.asset)!!, ResourceRoleText.parse(it.role)!!, it.filename)
            }
            files.forEach { file -> file.sha256?.let { state.landedSha256["$key/${file.asset}/${file.role}"] = it } }
        }
        levers.into(state)
        events.forEach { (id, e) ->
            state.events[id] = BackendState.Event(
                e.name,
                Instant.fromEpochMilliseconds(e.createdAtMillis),
                Instant.fromEpochMilliseconds(e.startsAtMillis),
                Instant.fromEpochMilliseconds(e.endsAtMillis),
                Instant.fromEpochMilliseconds(e.openUntilMillis ?: e.endsAtMillis),
                e.completed,
                e.keyId,
                e.sealedMeta,
            )
        }
        memberships.forEach {
            state.memberships[it.event to it.device] =
                BackendState.Membership(
                    it.departed,
                    it.manifest?.let(::mockManifestFromJson),
                    it.manifestVersion,
                    it.receivedPosition,
                )
        }
        deviceConfigs.forEach { (device, config) -> state.deviceConfigs[device] = PushRegistration(config.first, config.second, config.third) }
        state.deviceConfigWrites.putAll(deviceConfigWrites)
        publishes.forEach { state.publishes[it.event to it.device] = it.count }
        pushes.forEachIndexed { i, push -> state.pushes += SentPush(push.first, push.second, push.third, pushSeqs.getOrNull(i)) }
        unionLog.forEach {
            state.changes += BackendState.Change(it.seq, it.event, it.device, AssetId.parse(it.asset)!!, it.gained)
        }
        state.nextSeq = nextSeq
        fetches.forEach { (event, list) ->
            state.fetches[event] = list.mapTo(mutableListOf()) { UnionFetch(it.device, it.trigger, it.from, it.to, it.served) }
        }
        attest.into(state)
    }

    companion object {
        fun of(state: BackendState, eventKeys: EventKeysDto) = BackendDto(
            eventKeys = eventKeys,
            storedFiles = state.storedFiles.entries.associate { (key, files) ->
                "${key.first}/${key.second}" to files.map {
                    val sha256 = state.landedSha256["${key.first}/${key.second}/${it.assetId.value}/${ResourceRoleText.of(it.role)}"]
                    StoredFileDto(it.assetId.value, ResourceRoleText.of(it.role), it.filename, sha256)
                }
            },
            events = state.events.mapValues { (_, e) ->
                EventDto(
                    e.name,
                    e.createdAt.toEpochMilliseconds(),
                    e.startsAt.toEpochMilliseconds(),
                    e.endsAt.toEpochMilliseconds(),
                    e.openUntil.toEpochMilliseconds(),
                    e.completed,
                    e.keyId,
                    e.sealedMeta,
                )
            },
            memberships = state.memberships.map { (key, m) ->
                MembershipDto(
                    key.first,
                    key.second,
                    m.departed,
                    m.manifest?.encodeToJson(),
                    m.manifestVersion,
                    m.receivedPosition,
                )
            },
            deviceConfigs = state.deviceConfigs.mapValues { Triple(it.value.kind, it.value.token, it.value.env) },
            deviceConfigWrites = state.deviceConfigWrites.toMap(),
            publishes = state.publishes.map { CountDto(it.key.first, it.key.second, it.value) },
            pushes = state.pushes.map { Triple(it.eventId, it.deviceId, it.token) },
            pushSeqs = state.pushes.map { it.seq },
            unionLog = state.changes.map {
                UnionChangeDto(
                    it.seq,
                    it.eventId,
                    it.deviceId,
                    it.assetId.value,
                    it.gained,
                )
            },
            nextSeq = state.nextSeq,
            fetches = state.fetches.mapValues { (_, list) ->
                list.map { UnionFetchDto(it.deviceId, it.trigger, it.from, it.to, it.served) }
            },
            attest = AttestDto(state.challenges.toList(), state.minted.toList(), state.attestedKeys.toMap()),
            levers = BackendLeversDto(
                offline = state.offline,
                failUnion = state.failUnion,
                refuseNextCredential = state.refuseNextCredential,
                refuseAttestation = state.refuseAttestation,
                refuseAttestationDetail = state.refuseAttestationDetail,
                minAppVersion = state.minAppVersion,
            ),
        )
    }
}

@Serializable
private class UnionChangeDto(
    val seq: Long,
    val event: String,
    val device: String,
    val asset: String,
    val gained: Boolean,
)

@Serializable
private class UnionFetchDto(val device: String?, val trigger: String?, val from: Long?, val to: Long, val served: Int)

@Serializable
private class ResourceDto(val kind: String, val contentType: String, val filename: String)

@Serializable
private class AssetDto(
    val id: String,
    val created: String?,
    val resources: List<ResourceDto>,
    val isScreenshot: Boolean,
    val isScreenRecording: Boolean,
    val isVideo: Boolean,
    val isEdited: Boolean,
    val pixelArea: Long?,
) {
    /** The photo as the library holds it — its resources under the in-memory library's handle. */
    fun asset() = GalleryAssetResources(
        GalleryAsset(
            id = PlatformAssetId(id),
            created = created?.let(Instant::parse),
            isScreenshot = isScreenshot,
            isScreenRecording = isScreenRecording,
            isVideo = isVideo,
            isEdited = isEdited,
            pixelArea = pixelArea,
            primaryFilename = null,
        ),
        resources.map {
            GalleryResource(
                ResourceKind.valueOf(it.kind),
                it.contentType,
                it.filename,
                InMemoryResource(PlatformAssetId(id)),
            )
        },
    )

    companion object {
        fun of(asset: GalleryAssetResources) = AssetDto(
            id = asset.id.value,
            created = asset.asset.created?.toString(),
            resources = asset.resources.map { ResourceDto(it.kind.name, it.contentType, it.originalFilename) },
            isScreenshot = asset.asset.isScreenshot,
            isScreenRecording = asset.asset.isScreenRecording,
            isVideo = asset.asset.isVideo,
            isEdited = asset.asset.isEdited,
            pixelArea = asset.asset.pixelArea,
        )
    }
}

@Serializable
private class LibraryDto(
    val library: List<AssetDto>,
    val access: String,
    val answer: String,
    val userAlbums: Map<String, List<String>>,
    val selection: List<AssetDto>?,
    val attempts: List<Pair<String, Int>>,
    val albumCounter: Int,
    val created: Map<String, Pair<String, List<String>>>,
    val createdLog: List<Pair<String, String>>,
    val addedLog: List<Pair<String, List<String>>>,
    val deletedAlbums: List<String>,
    val failNextEnumeration: Boolean,
    val byIdReadable: Boolean,
    val imported: List<String>,
) {
    fun into(state: LibraryState) {
        state.library.value = library.map { it.asset() }
        state.access.value = LibraryGrant.valueOf(access)
        state.answer = LibraryGrant.valueOf(answer)
        state.writableAlbums?.value = userAlbums.mapValues { (_, ids) -> ids.mapTo(mutableSetOf(), ::PlatformAssetId) }
        state.selection.value = selection?.map { it.asset() }
        attempts.forEach { (correlation, n) -> state.attempts[correlation] = n }
        state.albumCounter = albumCounter
        created.forEach { (id, album) ->
            state.created[id] = LibraryState.Album(album.first, album.second.mapTo(mutableSetOf(), ::PlatformAssetId))
        }
        state.createdLog.addAll(createdLog)
        addedLog.forEach { (album, ids) -> state.addedLog += album to ids.map(::PlatformAssetId) }
        state.deletedAlbums.addAll(deletedAlbums)
        state.failNextEnumeration = failNextEnumeration
        state.byIdReadable = byIdReadable
        state.imports.restoreImported(imported)
    }

    companion object {
        fun of(state: LibraryState) = LibraryDto(
            library = state.library.value.map(AssetDto::of),
            access = state.access.value.name,
            answer = state.answer.name,
            userAlbums = state.userAlbums.value.mapValues { (_, ids) -> ids.map { it.value } },
            selection = state.selection.value?.map(AssetDto::of),
            attempts = state.attempts.map { (correlation, n) -> correlation to n },
            albumCounter = state.albumCounter,
            created = state.created.mapValues { (_, album) -> album.title to album.members.map { it.value } },
            createdLog = state.createdLog.toList(),
            addedLog = state.addedLog.map { (album, ids) -> album to ids.map { it.value } },
            deletedAlbums = state.deletedAlbums.toList(),
            failNextEnumeration = state.failNextEnumeration,
            byIdReadable = state.byIdReadable,
            imported = state.imports.imported,
        )
    }
}

/** A network access as the state file spells it — fixed names, since a state saved earlier holds them. */
private fun accessName(access: NetworkAccess): String = when (access) {
    is NetworkAccess.Online -> if (access.restricted) "RESTRICTED" else "ONLINE"
    NetworkAccess.Offline -> "OFFLINE"
    NetworkAccess.Blocked -> "BLOCKED"
}

private fun accessNamed(name: String): NetworkAccess = when (name) {
    "RESTRICTED" -> NetworkAccess.Online(restricted = true)
    "OFFLINE" -> NetworkAccess.Offline
    "BLOCKED" -> NetworkAccess.Blocked
    else -> NetworkAccess.Online(restricted = false)
}
