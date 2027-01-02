@file:OptIn(CompositionOnly::class, InboundImplementation::class)

package app.snapsync.launchadapters

import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.composition.extension.ExtensionDevicePorts
import app.snapsync.inbound.Answered
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Inbound
import app.snapsync.inbound.InboundImplementation
import app.snapsync.mock.ExtensionHostMock
import app.snapsync.mock.FileSystemMock
import app.snapsync.mock.MockDevice
import app.snapsync.mock.MockedSystem
import app.snapsync.ports.Clock
import app.snapsync.ports.ExtensionHandlers
import app.snapsync.ports.ExtensionRegistry
import app.snapsync.ports.FileArea
import app.snapsync.ports.FileResult
import app.snapsync.ports.Files
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.NetworkMonitor
import app.snapsync.ports.NewEvents
import app.snapsync.ports.ProcessingAnswer
import app.snapsync.ports.RegistrationAnswer
import app.snapsync.ports.SystemUi
import app.snapsync.ports.TransferSession
import app.snapsync.ports.Ui
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * What a process launches with (`docs/control-channel.md`, "Launch-time adapters"): the adapters file read through the
 * real files adapter — here the files mock standing in for it — and each mocked system's state restored from its own
 * file.
 */
class LaunchAdaptersTest {

    private val disk = FileSystemMock()
    private val files: Files = disk.port()
    private val facts = AdapterFacts(osDrivenUpload = true, appVersion = "9.9", freshDeviceId = { FRESH })

    private fun write(path: String, text: String) = disk.write(FileArea.SHARED, path, text.encodeToByteArray())

    private fun launch(process: AdapterProcess = AdapterProcess.APP) = LaunchAdapters.read(files, process, facts)

    @Test
    fun no_adapters_file_is_an_ordinary_rig_build_every_system_real() {
        assertSame(LaunchAdapters.AllReal, launch())
    }

    // A platform that does not have every real adapter (Android) names the ones it has, and what no file means.
    private val partial = AdapterFacts(
        osDrivenUpload = false,
        appVersion = "9.9",
        freshDeviceId = { FRESH },
        realAdapters = setOf(MockedSystem.SCREEN, MockedSystem.LIFECYCLE, MockedSystem.FILES),
        whenAbsent = AdapterChoice(MockedSystem.entries.toSet() - setOf(MockedSystem.SCREEN, MockedSystem.LIFECYCLE)),
    )

    @Test
    fun without_every_real_adapter_no_file_is_the_platforms_default_choice_and_restores_nothing() {
        // A state file an earlier file-chosen launch left is not the default launch's to restore.
        write(AdapterFiles.state(MockedSystem.CLOCK), "{not json")
        val chosen = assertIs<LaunchAdapters.Chosen>(LaunchAdapters.read(files, AdapterProcess.APP, partial))
        assertEquals(partial.whenAbsent, chosen.choice)
    }

    @Test
    fun without_every_real_adapter_a_choice_leaving_another_real_is_refused_naming_each() {
        // `files=real` is allowed; every system omitted is read as real, and the two named ones have no adapter.
        write(AdapterFiles.CHOICE, "files=real\nbackend=real\nclock=real\n")
        val refused = assertIs<LaunchAdapters.Refused>(LaunchAdapters.read(files, AdapterProcess.APP, partial))
        assertTrue(refused.reasons.any { it.startsWith("backend=real") }, refused.reasons.toString())
        assertTrue(refused.reasons.any { it.startsWith("clock=real") }, refused.reasons.toString())
        assertTrue(refused.reasons.none { it.startsWith("files=real") }, refused.reasons.toString())
    }

    @Test
    fun without_every_real_adapter_a_choice_within_them_is_chosen() {
        val choice =
            AdapterChoice(
                MockedSystem.entries.toSet() - setOf(MockedSystem.SCREEN, MockedSystem.LIFECYCLE, MockedSystem.FILES),
            )
        write(AdapterFiles.CHOICE, choice.render())
        assertEquals(
            choice,
            assertIs<LaunchAdapters.Chosen>(LaunchAdapters.read(files, AdapterProcess.APP, partial)).choice,
        )
    }

    @Test
    fun a_rule_an_absent_system_triggers_does_not_apply() {
        // "upload-queue=mock needs backend=mock" is about mocked PhotoKit jobs; a platform without that queue has none.
        val choice = AdapterChoice(setOf(MockedSystem.UPLOAD_QUEUE, MockedSystem.EXTENSION_REGISTRY))
        assertTrue(choice.incoherence().any { it.startsWith("upload-queue=mock") })
        assertTrue(
            choice.incoherence(absent = setOf(MockedSystem.UPLOAD_QUEUE)).none { it.startsWith("upload-queue=mock") },
        )
    }

    @Test
    fun a_choice_that_does_not_parse_is_refused_naming_the_line() {
        write(AdapterFiles.CHOICE, "clock=mock\nbakend=mock\n")
        val refused = assertIs<LaunchAdapters.Refused>(launch())
        assertTrue(refused.reasons.single().contains("line 2"), refused.reasons.toString())
    }

    @Test
    fun an_incoherent_choice_is_refused_with_every_broken_rule() {
        write(AdapterFiles.CHOICE, "backend=mock\n")
        val refused = assertIs<LaunchAdapters.Refused>(launch())
        assertTrue(refused.reasons.size >= 2, refused.reasons.toString())
    }

    @Test
    fun an_unrestorable_state_file_refuses_rather_than_starting_the_system_empty() {
        write(AdapterFiles.CHOICE, "clock=mock\n")
        write(AdapterFiles.state(MockedSystem.CLOCK), "{not json")
        val refused = assertIs<LaunchAdapters.Refused>(launch())
        assertTrue(
            refused.reasons.single().contains(AdapterFiles.state(MockedSystem.CLOCK)),
            refused.reasons.toString(),
        )
    }

    @Test
    fun a_coherent_choice_swaps_exactly_the_mocked_systems_and_never_builds_their_real_adapters() {
        write(AdapterFiles.CHOICE, "clock=mock\nscreen=mock\n")
        val chosen = assertIs<LaunchAdapters.Chosen>(launch())
        val built = mutableListOf<String>()
        val real = MockDevice()
        val ports = chosen.ports(
            appDevice(
                clock = lazy {
                    built += "clock"
                    real.clock.port()
                },
                ui = lazy {
                    built += "ui"
                    real.screen.port()
                },
                systemUi = lazy {
                    built += "systemUi"
                    real.systemUi.port()
                },
            ),
        )
        chosen.device.clock.now = Instant.parse("2026-01-01T00:00:00Z")
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), ports.clock.value.now())
        assertTrue(ports.ui.value.toString().isNotEmpty())
        ports.systemUi.value.openSettings()
        assertEquals(listOf("systemUi"), built, "a mocked system's real adapter is never built")
        assertEquals(1, real.systemUi.settingsOpened.value, "a real system reaches the real adapter")
        assertEquals("9.9", chosen.device.declaredVersion.value, "the backend mock hears the build's own version")
        assertEquals(FRESH, chosen.device.ownDeviceId)
    }

    @Test
    fun the_network_is_the_mock_s_when_mocked_and_the_real_adapter_s_otherwise() = runTest {
        write(AdapterFiles.CHOICE, "network=mock\n")
        val mocked = assertIs<LaunchAdapters.Chosen>(launch())
        val real = MockDevice().also { it.connectivity.access = NetworkAccess.Online(restricted = false) }
        val ports = mocked.ports(appDevice(network = lazy { real.connectivity.port() }))
        mocked.device.connectivity.access = NetworkAccess.Blocked
        assertEquals(
            NetworkAccess.Blocked,
            ports.network.value.watch().first(),
            "a mocked network answers the mock's lever",
        )
        assertEquals(listOf(MockedSystem.NETWORK), mocked.save(), "the lever's value is kept for the next launch")
        assertEquals(
            NetworkAccess.Blocked,
            assertIs<LaunchAdapters.Chosen>(launch()).device.connectivity.access,
        )

        write(AdapterFiles.CHOICE, "clock=mock\n")
        val unmocked = assertIs<LaunchAdapters.Chosen>(launch())
        val realPorts = unmocked.ports(appDevice(network = lazy { real.connectivity.port() }))
        assertEquals(
            NetworkAccess.Online(restricted = false),
            realPorts.network.value.watch().first(),
            "a real network reaches the real adapter",
        )
    }

    @Test
    fun what_the_app_saves_the_next_launch_restores_and_an_unchanged_system_is_not_rewritten() = runTest {
        write(AdapterFiles.CHOICE, "clock=mock\nsystem-ui=mock\n")
        val first = assertIs<LaunchAdapters.Chosen>(launch())
        first.device.clock.now = Instant.parse("2026-03-04T05:06:07Z")
        first.device.systemUi.port().share("hi", "Party")
        assertEquals(setOf(MockedSystem.CLOCK, MockedSystem.SYSTEM_UI), first.save().toSet())
        assertEquals(emptyList(), first.save(), "nothing changed, nothing written")
        first.device.systemUi.port().openSettings()
        assertEquals(listOf(MockedSystem.SYSTEM_UI), first.save())

        val second = assertIs<LaunchAdapters.Chosen>(launch())
        assertEquals(Instant.parse("2026-03-04T05:06:07Z"), second.device.clock.now)
        assertEquals(listOf("hi"), second.device.systemUi.shared.value)
        assertEquals(1, second.device.systemUi.settingsOpened.value)
    }

    @Test
    fun the_extension_gets_its_own_faces() {
        write(
            AdapterFiles.CHOICE,
            "files=mock\nintegrity=mock\nbackend=mock\nupload-queue=mock\nupload-session=mock\n" +
                "downloads=mock\nlibrary=mock\npush=mock\nextension-registry=mock\n",
        )
        val chosen = assertIs<LaunchAdapters.Chosen>(launch(AdapterProcess.EXTENSION))
        val ports = chosen.ports(extensionDevice())
        assertEquals(
            FileResult.AreaUnavailable,
            ports.files.value.read(FileArea.PRIVATE, "x"),
            "the extension reaches only the shared area",
        )
    }

    @Test
    fun a_refused_launch_and_the_extensions_own_process_under_a_mocked_registration_compose_nothing() = runTest {
        write(AdapterFiles.CHOICE, "backend=mock\n")
        assertAnsweredWithoutComposing(launch(AdapterProcess.APP))

        write(AdapterFiles.CHOICE, "extension-registry=mock\n")
        assertAnsweredWithoutComposing(launch(AdapterProcess.EXTENSION))

        // Inside the app — the control channel invoking the extension's root — the composition runs.
        val host = ExtensionHostMock()
        var composed = false
        chosenExtensionHost(host.port(), launch(AdapterProcess.APP)).inbound(
            handlers(onProcess = {
                composed = true
                ProcessingAnswer.COMPLETED
            }, onTerminate = {}),
        )
        host.process(Dispatchers.Default)
        assertTrue(composed)
    }

    @Test
    fun a_launch_that_takes_the_extension_away_answers_it_without_composing_in_either_process() = runTest {
        write(AdapterFiles.CHOICE, "uploaders=app\n")
        AdapterProcess.entries.forEach { assertAnsweredWithoutComposing(launch(it)) }
    }

    @Test
    fun an_uploader_taken_away_is_taken_over_the_mock_and_the_real_adapter_alike() = runTest {
        val device = MockDevice(osDrivenUpload = true)
        val real = appDevice(
            extensionRegistry = lazy { device.extensionRegistry.port() },
            uploadSession = lazy { device.uploadSession.port() },
        )
        for (mocks in listOf("", MOCKED_UPLOADS)) {
            write(AdapterFiles.CHOICE, mocks + "uploaders=app\n")
            val app = assertIs<LaunchAdapters.Chosen>(launch()).ports(real)
            assertEquals(RegistrationAnswer.Unsupported, app.extensionRegistry.value.setEnabled(true))
            assertFalse(app.uploadSession.value is FullTransferSession)

            write(AdapterFiles.CHOICE, mocks + "uploaders=extension\n")
            val extension = assertIs<LaunchAdapters.Chosen>(launch()).ports(real)
            assertIs<FullTransferSession>(extension.uploadSession.value)
            assertFalse(extension.extensionRegistry.value is WithheldExtensionRegistry)
        }
    }

    @Test
    fun the_extension_alone_is_refused_where_the_operating_system_has_none() {
        write(AdapterFiles.CHOICE, "uploaders=extension\n")
        val none = AdapterFacts(osDrivenUpload = false, appVersion = "9.9", freshDeviceId = { FRESH })
        val refused = assertIs<LaunchAdapters.Refused>(LaunchAdapters.read(files, AdapterProcess.APP, none))
        assertTrue(refused.reasons.single().startsWith("uploaders=extension"), refused.reasons.toString())
    }

    @Test
    fun new_events_are_encrypted_unless_the_choice_says_plain() {
        assertEquals(NewEvents.ENCRYPTED, launch().newEvents, "an ordinary rig build")
        write(AdapterFiles.CHOICE, "new-events=plain\n")
        assertEquals(NewEvents.PLAIN, launch().newEvents)
    }

    private suspend fun assertAnsweredWithoutComposing(launch: LaunchAdapters) {
        val host = ExtensionHostMock()
        chosenExtensionHost(host.port(), launch).inbound(
            handlers(onProcess = { error("composed under $launch") }, onTerminate = { error("composed") }),
        )
        assertEquals(ProcessingAnswer.COMPLETED, host.process(Dispatchers.Default))
        host.terminate()
    }

    /** The extension's two handlers, as its composition registers them. */
    private fun handlers(onProcess: () -> ProcessingAnswer, onTerminate: () -> Unit) = ExtensionHandlers(
        onProcess = object : Answered<Unit, ProcessingAnswer> {
            override fun answer(arg: Unit) = onProcess()
        },
        onTerminate = object : Inbound<Unit, Unit> {
            override fun deliver(arg: Unit) = onTerminate()
        },
    )

    private companion object {
        const val FRESH = "00000000-0000-4000-9000-0000000000f1"

        /** Every upload system mocked, with what each needs mocked beside it. */
        const val MOCKED_UPLOADS = "backend=mock\nintegrity=mock\ndownloads=mock\npush=mock\nupload-queue=mock\n" +
            "upload-session=mock\nextension-registry=mock\n"
    }

    /** An app's real ports, each failing if built — but the ones a test hands in. */
    private fun appDevice(
        clock: Lazy<Clock> = unbuilt("clock"),
        network: Lazy<NetworkMonitor> = unbuilt("network"),
        systemUi: Lazy<SystemUi> = unbuilt("systemUi"),
        ui: Lazy<Ui<UiState, UiIntent>> = unbuilt("ui"),
        extensionRegistry: Lazy<ExtensionRegistry> = unbuilt("extensionRegistry"),
        uploadSession: Lazy<TransferSession> = unbuilt("uploadSession"),
    ) = AppDevicePorts(
        clock = clock, crypto = unbuilt("crypto"), crashReporter = unbuilt("crashReporter"), files = unbuilt("files"),
        databases = unbuilt("databases"), preferences = unbuilt("preferences"), secureStore = unbuilt("secureStore"),
        platformDeviceId = unbuilt("platformDeviceId"), integrity = unbuilt("integrity"),
        processInfo = unbuilt("processInfo"), network = network, deviceConditions = unbuilt("deviceConditions"),
        http = unbuilt("http"), backgroundTime = unbuilt("backgroundTime"), wake = unbuilt("wake"),
        extensionRegistry = extensionRegistry, gallery = unbuilt("gallery"),
        uploadSession = uploadSession, download = unbuilt("download"),
        systemUi = systemUi, lifecycle = unbuilt("lifecycle"), links = unbuilt("links"),
        pushNotifications = unbuilt("pushNotifications"), ui = ui, dateFormatting = unbuilt("dateFormatting"),
    )

    /** An extension's real ports, each failing if built. */
    private fun extensionDevice() = ExtensionDevicePorts(
        clock = unbuilt("clock"), crypto = unbuilt("crypto"), crashReporter = unbuilt("crashReporter"),
        files = unbuilt("files"), databases = unbuilt("databases"), preferences = unbuilt("preferences"),
        secureStore = unbuilt("secureStore"),
        galleryReader = unbuilt("galleryReader"), uploadQueue = unbuilt("uploadQueue"), http = unbuilt("http"),
        network = unbuilt("network"), deviceConditions = unbuilt("deviceConditions"),
    )

    private fun <T> unbuilt(port: String): Lazy<T> = lazy { error("the real $port was built") }
}
