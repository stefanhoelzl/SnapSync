package app.snapsync.composition.extension

import app.snapsync.composition.process.ProcessPorts
import app.snapsync.data.identity.MintingDeviceIdentity
import app.snapsync.data.legacy.LegacyRecords
import app.snapsync.data.receiving.DownloadDatabaseFile
import app.snapsync.data.receiving.ReceivedPhotos
import app.snapsync.data.store.SharedDatabase
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.data.trust.SecureCredentialStore
import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.delivery.DeliveryFacts
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.Direction
import app.snapsync.format.TimestampText
import app.snapsync.format.TokenText
import app.snapsync.inbound.AppProcessOnly
import app.snapsync.inbound.CompositionOnly
import app.snapsync.mock.BackendMock
import app.snapsync.mock.BuildInfoMock
import app.snapsync.mock.DeviceConditionsMock
import app.snapsync.mock.EntryEventsMock
import app.snapsync.mock.ExtensionHostMock
import app.snapsync.mock.NetworkMock
import app.snapsync.mock.PhotoLibraryMock
import app.snapsync.mock.ThreadLabelMock
import app.snapsync.mock.UploadNetwork
import app.snapsync.mock.UploadQueueMock
import app.snapsync.mock.fakeCrypto
import app.snapsync.mock.fixedClock
import app.snapsync.mock.inMemoryCrashReporter
import app.snapsync.mock.inMemoryDatabases
import app.snapsync.mock.inMemoryFiles
import app.snapsync.mock.inMemoryPreferences
import app.snapsync.mock.inMemorySecureStore
import app.snapsync.ports.DbResult
import app.snapsync.ports.HttpRequest
import app.snapsync.ports.HttpResult
import app.snapsync.ports.HttpTransport
import app.snapsync.ports.MetricHandlers
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.PlatformDeviceId
import app.snapsync.ports.ProcessMetrics
import app.snapsync.ports.Reading
import app.snapsync.testids.testEventId
import app.snapsync.wire.api.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The upload extension's entry port, over the handlers its composition registers (`composeExtension`): the in-memory
 * device token is re-read at **every** operating-system invocation (capability `privacy-security`).
 *
 * The app renews into the protected item both processes share, and the extension's copy cannot see that; the re-read at
 * each `process()` is what bounds the copy's staleness to one invocation. Pinned here, in the composition's zone,
 * because nothing outside the process can see it early: on a device the token's staleness shows only as a refusal much
 * later. What each invocation answers the operating system is `UploadCycleIntegrationTest`'s.
 */
@OptIn(AppProcessOnly::class)
class ExtensionEntryTest {

    @Test
    fun a_token_the_app_renewed_between_invocations_is_the_one_the_next_invocation_sends() = runTest {
        val host = ExtensionHostMock()
        composeExtension(extensionPorts(host), lane = Dispatchers.Default, answerOn = null)
        joinedWithAToken("token-before")

        host.process(Dispatchers.Default)
        assertEquals(
            listOf<String?>("token-before"),
            publishedWith,
            "the first invocation sends the token the app stored",
        )

        // The app renews into the shared item, and a new manifest is due (a change advanced the manifest version).
        attest.setToken(TokenText.parse("token-after"))
        appDatabase.use { it.ledgerQueries.bumpManifestVersion() }
        host.process(Dispatchers.Default)
        assertEquals(
            listOf<String?>("token-before", "token-after"),
            publishedWith,
            "the copy is re-read — never cached across invocations",
        )
    }

    @Test
    fun an_invocation_s_requests_carry_what_the_extension_reads_of_its_grant_its_network_and_its_power() = runTest {
        val host = ExtensionHostMock()
        composeExtension(extensionPorts(host), lane = Dispatchers.Default, answerOn = null)
        joinedWithAToken("token")

        host.process(Dispatchers.Default)

        val context = contextOf.single().orEmpty().split(";")
        assertTrue(
            listOf("access=full", "network=restricted", "low_power=1").all { it in context },
            "$context",
        )
        assertTrue(context.none { it.startsWith("background=") }, "an extension cannot read it: $context")
    }

    private val files = inMemoryFiles()
    private val clock = fixedClock(Instant.parse("2026-07-15T00:00:00Z"))
    private val databases = inMemoryDatabases()
    private val secureStore = inMemorySecureStore()
    private val attest = SecureCredentialStore(secureStore)
    private val library = PhotoLibraryMock()

    /** The token each manifest publish carried, in order. */
    private val publishedWith = mutableListOf<String?>()

    /** The delivery context each manifest publish carried, in order. */
    private val contextOf = mutableListOf<String?>()

    private val backend = BackendMock().port().let { mock ->
        object : HttpTransport {
            override suspend fun send(request: HttpRequest): HttpResult = run {
                if (request.method == Routes.PublishManifest.METHOD && request.url.endsWith("/manifest")) {
                    publishedWith += request.headers["Authorization"]?.removePrefix("Bearer ")
                    contextOf += request.headers[DeliveryFacts.HEADER]
                    HttpResult.Response(200, emptyMap(), "")
                } else {
                    mock.send(request)
                }
            }
        }
    }

    /**
     * The shared database as the APP opens it: its first open copies the records' legacy homes (none here), which is
     * what lets the extension's cycle run rather than pause.
     */
    private val appDatabase by lazy { SharedDatabase(databases, LegacyRecords(files, inMemoryPreferences())) }

    /** What the app leaves behind for the extension: an identity, a token, a membership and the download store. */
    private suspend fun joinedWithAToken(token: String) {
        MintingDeviceIdentity(
            secureStore,
            platformDeviceId = object : PlatformDeviceId {
                override fun stableId(): String? = run { null }
            },
        ).id()
        attest.setToken(TokenText.parse(token))
        // The membership row as a join writes it.
        appDatabase.use {
            it.membershipQueries.saveMembership(
                eventId = Stored.Valid(testEventId("11111111-1111-4111-8111-111111111111")),
                name = "Anna's Birthday",
                minPhotoDate = StoredDate.Read(CaptureCutoff(TimestampText.parse("2026-07-14T18:00:00Z")!!)),
                startsAt = StoredDate.Read(EventStart(TimestampText.parse("2026-07-14T18:00:00Z")!!)),
                endsAt = StoredDate.Read(EventEnd(TimestampText.parse("2099-12-31T00:00:00Z")!!)),
                maxPhotoDate = StoredDate.Read(CaptureCeiling(TimestampText.parse("2026-07-21T18:00:00Z")!!)),
                deletesAt = StoredDate.Read(DeletesAt(TimestampText.parse("2099-12-31T00:00:00Z")!!)),
                direction = Direction.Both,
                saveToAlbum = AlbumChoice.LibraryOnly,
                membersActive = null,
                membersSettled = null,
                membersWaiting = null,
                keyId = null,
                openUntil = null,
                deleted = false,
            )
        }
        // The app creates and migrates the download store — the extension only ever opens it read-only — and has
        // recognised this membership's received photos, without which the extension shares nothing of it.
        ReceivedPhotos(
            DownloadDatabaseFile(databases),
        ).markRecognised(testEventId("11111111-1111-4111-8111-111111111111"))
    }

    /** The extension's ports over the device's mocks, as its root assembles them. */
    private fun extensionPorts(host: ExtensionHostMock) = ExtensionPorts(
        process = ProcessPorts(
            crashReporter = inMemoryCrashReporter(),
            processMetrics = NoReports,
            logSinks = emptyList(),
            files = files,
            clock = clock,
            crypto = fakeCrypto(),
            threadLabel = ThreadLabelMock(),
            entryEvents = EntryEventsMock().port(),
            build = BuildInfoMock().port(),
        ),
        databases = databases,
        preferences = inMemoryPreferences(),
        secureStore = secureStore,
        gallery = library.port(),
        uploadQueue = UploadQueueMock(
            UploadNetwork { _, _, _ -> error("no upload is expected") },
            restricted = { false },
        ).port(),
        http = backend,
        network = NetworkMock(NetworkAccess.Online(restricted = true)).port(),
        // The extension's own read: what a process without UIKit answers.
        deviceConditions = DeviceConditionsMock(
            DeviceConditionsMock.TYPICAL.copy(
                powerSaving = Reading.Known(true),
                backgroundRefresh = Reading.Unsupported,
                batteryPercent = Reading.Unsupported,
                charging = Reading.Unsupported,
            ),
        ).port(),
        host = host.port(),
    )
}

/** [statements]' answer on this shared database, set up to succeed. */
private fun <T> SharedDatabase.use(statements: (LedgerDatabase) -> T): T =
    assertIs<DbResult.Ok<T>>(execute(statements)).value

/** The extension has no process-metrics provider: nothing is ever delivered. */
private object NoReports : ProcessMetrics {
    @CompositionOnly
    override fun inbound(handlers: MetricHandlers) = Unit
}
