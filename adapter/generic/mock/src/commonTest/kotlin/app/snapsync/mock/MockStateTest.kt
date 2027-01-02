package app.snapsync.mock

import app.snapsync.domain.crash.CrashEvent
import app.snapsync.domain.crash.CrashLevel
import app.snapsync.domain.crash.CrashOptions
import app.snapsync.domain.crash.CrashShaping
import app.snapsync.domain.crash.Crumb
import app.snapsync.domain.event.EventKey
import app.snapsync.format.EncryptedFileFormat
import app.snapsync.format.Hmac
import app.snapsync.format.SealedMetaFormat
import app.snapsync.levers.AttestationRefusal
import app.snapsync.levers.LibraryPhotoKind
import app.snapsync.levers.PhotoGrant
import app.snapsync.levers.SentPush
import app.snapsync.levers.StoredDeviceConfig
import app.snapsync.ports.FileArea
import app.snapsync.ports.FileResult
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.PlatformAssetId
import app.snapsync.ports.TransferNetwork
import app.snapsync.ports.TransferSource
import app.snapsync.ports.TrustSlots
import app.snapsync.ports.UploadTarget
import app.snapsync.ports.WakeId
import app.snapsync.ports.WakeNetwork
import app.snapsync.ports.WakeTrigger
import app.snapsync.testids.testAssetId
import app.snapsync.wire.api.ChallengeReply
import app.snapsync.wire.api.CreateEventReply
import app.snapsync.wire.api.GetEventReply
import app.snapsync.wire.api.MintTokenReply
import app.snapsync.wire.api.Routes
import app.snapsync.wire.api.Unauthorized
import app.snapsync.wire.models.AppleAppAttestProof
import app.snapsync.wire.models.DeviceConfig
import app.snapsync.wire.models.EventCreate
import app.snapsync.wire.models.Manifest
import app.snapsync.wire.models.ManifestAsset
import app.snapsync.wire.models.ManifestResource
import app.snapsync.wire.models.MintRequest
import app.snapsync.wire.models.PushRegistration
import app.snapsync.wire.models.Role
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZoneContext
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * Every mocked system's durable state survives its text (`docs/control-channel.md`, "Launch-time adapters"): a device
 * driven through its ports and levers, encoded and restored into a fresh device, encodes to the same text — and the
 * restored mocks answer as the originals did.
 */
@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
class MockStateTest {

    /** [device]'s state for every system, as text. */
    private fun texts(device: MockDevice) = MockedSystem.entries.associateWith { MockState.encode(device, it) }

    private fun copyOf(device: MockDevice): MockDevice {
        val fresh = MockDevice(ownDeviceId = device.ownDeviceId)
        MockedSystem.entries.forEach { system ->
            MockState.encode(
                device,
                system,
            )?.let { MockState.restore(fresh, system, it) }
        }
        return fresh
    }

    @Test
    fun a_driven_device_round_trips_through_its_text_system_by_system() = runTest {
        val device = drive()
        val copy = copyOf(device)
        assertEquals(texts(device), texts(copy))
    }

    @Test
    fun the_restored_backend_answers_as_the_original_did() = runTest {
        val device = drive()
        val copy = copyOf(device)
        val event = device.backend.operator.let { op ->
            device.backend.state.events.keys.single().also {
                assertTrue(
                    op.isRegistered(it),
                )
            }
        }
        assertEquals("Party", copy.backend.operator.eventNameOf(event))
        assertTrue(device.backend.operator.objectsOf(DEVICE).isNotEmpty())
        assertEquals(device.backend.operator.objectsOf(DEVICE), copy.backend.operator.objectsOf(DEVICE))
        assertEquals(1, copy.backend.operator.membership(event, DEVICE).publishes)
        assertEquals(StoredDeviceConfig("tok", "sandbox", writes = 1), copy.backend.operator.deviceConfig(DEVICE))
        // The wake for the gained photo names the union position it announced, and the copy keeps it.
        val position = device.backend.operator.eventState(event).unionPosition
        assertTrue(position > 0)
        assertEquals(listOf(SentPush(event, OTHER, "other-token", seq = position)), copy.backend.operator.pushes())
        assertEquals(
            position,
            copy.backend.operator.eventState(event).unionPosition,
            "and so does the union's position",
        )
        assertIs<GetEventReply.Found>(Wire(copy.backend.port()).send(Routes.GetEvent.request(event)))
    }

    @Test
    fun a_refused_phone_stays_refused_across_a_relaunch_and_is_told_why() = runTest {
        val device = MockDevice(ownDeviceId = DEVICE, osDrivenUpload = true)
        device.backend.operator.refuseAttestation(AttestationRefusal.DEVICE_MODIFIED)
        val copy = copyOf(device)
        assertEquals(AttestationRefusal.DEVICE_MODIFIED, copy.backend.operator.switches().refusingAttestation)

        val backend = Wire(copy.backend.port())
        val challenge = assertIs<ChallengeReply.Issued>(backend.send(Routes.Challenge.request())).challenge.challenge
        val proof = AppleAppAttestProof("k", Base64.encode("attestation:k:$challenge".encodeToByteArray()))
        val mint = backend.send(Routes.MintToken.request(MintRequest(DEVICE, challenge, proof)))
        assertEquals(
            MintTokenReply.Rejected("attestation rejected: device-modified"),
            mint,
            "even a genuine proof, as v2 names it",
        )
        val create = Routes.CreateEvent.request(EventCreate(name = "Party", startsAt = "2026-06-01T00:00:00Z"))
        assertEquals(Unauthorized, backend.send(create))

        copy.backend.operator.refuseAttestation(null)
        assertIs<CreateEventReply.Created>(backend.send(create))
    }

    @Test
    fun the_restored_library_keeps_its_photos_grant_selection_and_albums() = runTest {
        val copy = copyOf(drive())
        assertEquals(listOf("A1", "S1"), copy.library.contents.value.map { it.id.value })
        assertTrue(copy.library.contents.value[1].asset.isScreenshot)
        assertEquals(LibraryGrant.LIMITED, copy.library.grant.value)
        assertEquals(listOf("A1"), copy.library.selection.value?.map { it.id.value })
        val album = copy.library.operator.albums().single()
        assertEquals("album-0" to "Party", album.id to album.title)
        assertEquals(listOf("A1"), album.asked)
        assertEquals(listOf("D2/F1"), copy.library.operator.imports().imported)
    }

    @Test
    fun the_restored_disk_keychain_clock_and_queue_answer_as_the_originals_did() = runTest {
        val copy = copyOf(drive())
        assertEquals("{}", copy.disk.read(FileArea.SHARED, "eventconfig.json")?.decodeToString())
        assertTrue(copy.disk.isDenied(FileArea.PRIVATE, "secret"))
        assertEquals(Instant.parse("2026-07-01T12:00:00Z"), copy.clock.now)
        assertEquals(TimeZoneContext.System.get("Europe/Berlin"), copy.clock.port().timeZone())
        assertEquals(
            mapOf(WakeId.Heartbeat to WakeTrigger.After(1.hours, network = WakeNetwork.ANY)),
            copy.wakes.pending.value,
        )
        assertEquals(listOf("A1/primary"), copy.uploadQueue.view().live)
        assertEquals(1, copy.uploadQueue.view().created.size)
        assertEquals(true, copy.extensionRegistry.record.value)
        assertTrue(copy.extensionRegistry.carried, "the OS carrying the extension is the device's, so it survives")
        assertEquals(NetworkAccess.Blocked, copy.connectivity.access)
        assertEquals(CONDITIONS, copy.deviceConditions.reading)
        assertEquals(listOf("hello"), copy.systemUi.shared.value)
        assertEquals(listOf("Party"), copy.systemUi.sharedTitles.value)
        assertEquals("dump", copy.crashReporter.sent.value.single().message)
        assertEquals(mapOf("k" to "v"), copy.crashReporter.received.value.single().contexts["standing"])
        assertEquals(1, copy.enclave.keys.snapshot().second.size)
        assertEquals("v", (copy.keychain.items[SLOT])?.value)
    }

    /** What the operating system still carries when a process ends, and what its operator set, is there for the next. */
    @Test
    fun an_upload_session_keeps_its_transfers_with_what_they_send_and_what_its_operator_set() = runTest {
        val device = MockDevice()
        device.disk.write(FileArea.SHARED, "staged/a", "0123456789".encodeToByteArray())
        val path = assertIs<FileResult.Ok<String>>(device.disk.port().locate(FileArea.SHARED, "staged/a")).value
        val target = UploadTarget("https://x/a", mapOf("h" to "v"), TransferNetwork.UNRESTRICTED_ONLY)
        val session = device.uploadSession
        session.port().create(TransferSource.File("gone"), target, "cancelled")
        session.forceQuit()
        session.port().create(TransferSource.File(path, from = 4), target, "resumed")
        session.port().create(TransferSource.File("unreadable"), target, "filler")
        session.drains = 3
        session.operator.inProcess(true)
        session.operator.failAtOnce(true)
        session.operator.transferLimit(7)

        val copy = copyOf(device).uploadSession
        assertEquals(session.view(), copy.view())
        assertEquals(listOf("cancelled"), copy.cancelledByForceQuit)
        assertEquals("456789", copy.live.first().bytes?.decodeToString(), "what it sends, from where it resumes")
        assertEquals(listOf(4L, 0L), copy.live.map { it.from })
        assertEquals(target, copy.live.first().target)
        assertNull(copy.live.last().bytes, "filler stays filler")
        assertEquals(listOf(3, 7), listOf(copy.drains, copy.transferLimit))
        assertTrue(copy.inProcess && copy.failsAtOnce)
    }

    @Test
    fun a_download_session_keeps_each_links_expiry_and_its_drains() {
        val device = MockDevice()
        device.clock.now = Instant.parse("2026-07-01T12:00:00Z")
        device.downloads.port().start("https://x/a", emptyMap(), "A", TransferNetwork.ANY)
        device.downloads.drains = 2

        val copy = copyOf(device).downloads
        assertEquals(device.downloads.started.single().linkExpires, copy.started.single().linkExpires)
        assertTrue(copy.started.single().linkExpires != null)
        assertEquals(2, copy.drains)
    }

    /** A relaunched world still plays the members of an event this device created encrypted. */
    @Test
    fun the_backend_keeps_the_keys_of_the_events_this_device_created() = runTest {
        val device = MockDevice()
        val key = device.eventKeys.recording(fakeCrypto()).randomBytes(EventKey.LENGTH)
        val hmac = object : Hmac {
            override fun mac(key: ByteArray, message: ByteArray) = fakeCrypto().hmacSha256(key, message)
        }
        val keyId = EncryptedFileFormat.keyIdOf(key, hmac).toHexString()
        val sealed = SealedMetaFormat.encode(
            ByteArray(SealedMetaFormat.NONCE_LENGTH),
            ByteArray(SealedMetaFormat.TAG_LENGTH),
        )
        val create = EventCreate(startsAt = "2026-06-01T00:00:00Z", keyId = keyId, sealedMeta = sealed)
        val created = Wire(device.eventKeys.recording(device.backend.port())).send(Routes.CreateEvent.request(create))
        val event = assertIs<CreateEventReply.Created>(created).event.eventId

        val copy = copyOf(device).eventKeys
        copy.recording(fakeCrypto())
        assertEquals(device.eventKeys.eventKeyOf(event), copy.eventKeyOf(event))
        assertTrue(copy.eventKeyOf(event) != null && copy.drawnKey(keyId) != null)
    }

    @Test
    fun a_phone_keeps_the_push_token_it_was_issued() {
        val device = MockDevice()
        device.pushService.issued = "token-1"
        assertEquals("token-1", copyOf(device).pushService.issued)
        assertNull(copyOf(MockDevice()).pushService.issued, "and one that was issued none has none")
    }

    @Test
    fun systems_a_process_holds_keep_nothing() {
        val device = MockDevice()
        listOf(MockedSystem.DATABASES, MockedSystem.BACKGROUND_TIME, MockedSystem.LINKS, MockedSystem.SCREEN).forEach {
            assertNull(MockState.encode(device, it), "$it is held by a process, not kept")
        }
    }

    /** A device driven through its ports and levers into a state every system has something of. */
    private suspend fun drive(): MockDevice {
        val device = MockDevice(ownDeviceId = DEVICE, osDrivenUpload = true)
        val backend = Wire(device.backend.port())
        val created = backend.send(
            Routes.CreateEvent.request(EventCreate(name = "Party", startsAt = "2026-06-01T00:00:00Z")),
        )
        val event = assertIs<CreateEventReply.Created>(created).event.eventId
        backend.send(Routes.JoinEvent.request(event, DEVICE))
        backend.send(Routes.JoinEvent.request(event, OTHER))
        backend.send(Routes.PutDevice.request(DEVICE, DeviceConfig(PushRegistration("apns", "tok", "sandbox"))))
        backend.send(Routes.PutDevice.request(OTHER, DeviceConfig(PushRegistration("apns", "other-token", "sandbox"))))
        val asset = foreignAsset("A1")
        backend.send(Routes.PublishManifest.request(event, DEVICE, manifestOf(listOf(asset), version = 3)))
        device.backend.operator.deposit(
            DEVICE,
            testAssetId("A1"),
            app.snapsync.domain.asset.ResourceRole.PRIMARY,
            "A1-primary.jpg",
        )
        device.backend.operator.minAppVersion("0.5")

        device.library.operator.add("A1")
        device.library.operator.add("S1", LibraryPhotoKind.SCREENSHOT)
        // Registered under the full grant, the only grant a registration is written under; it survives the narrowing.
        device.extensionRegistry.port().setEnabled(true)
        device.library.operator.permission(PhotoGrant.LIMITED)
        device.library.state.selection.value = listOf(LibraryAssets.photo("A1"))
        val gallery = device.library.port()
        val album = checkNotNull(gallery.createAlbum("Party"))
        gallery.addToAlbum(album, setOf(PlatformAssetId("A1")))
        device.library.state.imports.restoreImported(listOf("D2/F1"))

        device.disk.write(FileArea.SHARED, "eventconfig.json", "{}".encodeToByteArray())
        device.disk.write(FileArea.PRIVATE, "secret", byteArrayOf(0, 1, 2, -1))
        device.disk.deny(FileArea.PRIVATE, "secret")
        device.preferences.port().set("k", "v")
        device.keychain.port().write(SLOT, "v")
        device.enclave.port(available = true).attest("challenge")
        device.crashReporter.port().apply {
            start(CrashOptions("dsn"), CrashShaping.STANDARD)
            sendDump(
                CrashEvent(
                    message = "dump",
                    breadcrumbs = listOf(Crumb(CrashLevel.INFO, "c")),
                    contexts = mapOf("note" to mapOf("text" to "t")),
                ),
            )
            setContext("standing", mapOf("k" to "v"))
            capture(CrashEvent(message = "event"))
        }
        device.connectivity.access = NetworkAccess.Blocked
        device.deviceConditions.reading = CONDITIONS
        device.clock.now = Instant.parse("2026-07-01T12:00:00Z")
        device.clock.zone = TimeZoneContext.System.get("Europe/Berlin")
        device.wakes.port().schedule(WakeId.Heartbeat, WakeTrigger.After(1.hours, network = WakeNetwork.ANY))
        device.uploadQueue.port().create(
            InMemoryResource(PlatformAssetId("photo")),
            UploadTarget(
                "https://x/api/v2/files/devices/$DEVICE/A1/primary?filename=A1-primary.jpg",
                mapOf("Content-Type" to "image/jpeg"),
                TransferNetwork.UNRESTRICTED_ONLY,
            ),
        )
        device.uploadQueue.operator.failJob("A1/primary", "http:503")
        device.uploadSession.handbacks = 2
        device.downloads.port().start(
            "https://in-memory.backend/api/v2/events/E/files/devices/D2/F1/primary",
            emptyMap(),
            "F1-primary",
            TransferNetwork.UNRESTRICTED_ONLY,
        )
        device.lifecycle.everActive = true
        device.pushService.port().register()
        device.systemUi.port().share("hello", "Party")
        device.systemUi.port().openSettings()
        return device
    }

    private fun foreignAsset(id: String) = ManifestAsset(
        id,
        LibraryAssets.DEFAULT_DATE,
        listOf(ManifestResource(Role.PRIMARY, "image/jpeg", "$id-primary.jpg", "$id-primary.jpg")),
    )

    private fun manifestOf(assets: List<ManifestAsset>, version: Long) =
        Manifest(deviceId = DEVICE, assets = assets, version = version, `final` = false)

    private companion object {
        const val DEVICE = "00000000-0000-4000-9000-00000000000d"
        const val OTHER = "00000000-0000-4000-9000-00000000000e"

        /** One of the app's own Keychain slots — a restore puts an item back only at a slot the app addresses. */
        val SLOT = TrustSlots.ATTEST_TOKEN
    }

    private val CONDITIONS = DeviceConditionsMock.TYPICAL.copy(
        powerSaving = app.snapsync.ports.Reading.Known(true),
        thermal = app.snapsync.ports.Reading.Failed("thermal: no answer"),
    )
}
