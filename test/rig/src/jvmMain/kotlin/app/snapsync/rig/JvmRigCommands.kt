package app.snapsync.rig

import app.snapsync.data.membership.MembershipRepository
import app.snapsync.data.store.NoLegacyCopy
import app.snapsync.data.store.SharedDatabase
import app.snapsync.domain.event.EventId
import app.snapsync.domain.invite.InviteLink
import app.snapsync.domain.invite.RendersInvite
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.process.ProcessMetricReport
import app.snapsync.domain.process.ProcessMetricRules
import app.snapsync.format.InviteLinkText
import app.snapsync.levers.MetricReport
import app.snapsync.mock.MockedSystem
import app.snapsync.mock.metricPayloadOf
import app.snapsync.ui.state.Layer

// The JVM host's world, its own services and what it refuses of the shared vocabulary (`docs/control-channel.md`, "The
// control channel (`:test:rig`, `:test:control`)"). The typed services act on this host's world (`LeverDispatch.kt`) —
// every system a mock, the backend aside when it is the real `api/`.

/** The JVM host's world: every mock of its device, of which the app runs over all — the backend's unless it is `api/`. */
internal fun jvmWorld(rig: JvmRig, os: PlayedOs): MockWorld = MockWorld(
    device = rig.mocks,
    mocked = MockedSystem.entries.toSet() - setOfNotNull(
        MockedSystem.BACKEND.takeIf {
            rig.backend.operator(rig.mocks) == null
        },
    ),
    reach = rig.reach,
    reachRefusal = "",
    operatorRefusal = { lever -> rig.backend.unavailable(lever) },
    version = rig.version,
    store = rig.store,
    platform = rig.mocks.platform,
    os = os,
    ownDeviceId = { rig.mocks.ownDeviceId },
    joinedEventId = { joinedEventId(rig) },
    newEvents = rig.newEvents,
    clockOwner = "the JVM host's loop owns the clock: `world.advanceTo` moves it, firing every timer due on the way",
    metricsRefusal = null,
)

/**
 * The joined event: the one the screen last showed, or — where no screen was built — the one the membership in the
 * device's `ledger.db` names. `null` when neither does. It is the very state `host.state()` reports, so a caller that
 * read a joined screen there finds the event here, whatever the test did to the databases since.
 */
internal fun joinedEventId(rig: JvmRig): String? {
    val shown = rig.mocks.screen.shown.value?.layer as? Layer.Joined
    return shown?.membership?.eventId
        ?: (
            MembershipRepository(SharedDatabase(rig.mocks.databases.inspectorPort(), NoLegacyCopy)).read()
                as? MembershipRead.Joined
            )?.membership?.event?.id?.value
}

/** What the JVM host refuses of the shared vocabulary, each with its reason. */
internal fun jvmRefusals(
    rig: JvmRig,
): Map<String, String> = rig.world.serviceRefusals(rig.host)

/**
 * The JVM host's own services (`HostServices.kt`): the app's process is this JVM's, so it relaunches and reinstalls it;
 * its library is the mock's, its upload-job queue the mock's own operator plays, and it composes no launch-time adapters
 * and runs no contract in-process.
 */
// The rig hands the operator the invite whole: another rig joins with it.
@OptIn(RendersInvite::class)
internal fun jvmHostServices(rig: JvmRig, hooks: RigHooks): List<HostService<*>> = listOf(
    rig.world.screenService(rig.lane, ui = null, shown = { rig.mocks.screen.shown.value }),
    hostService(
        hooks,
        core = { rig.app.core },
        screen = { rig.mocks.screen.shown.value },
        // Process death and a cold foreground launch: the new app's host is assembled — its subscriptions installed, the
        // startup sweep among them — and shown, as a phone brings a scene up. A cold BACKGROUND launch builds no screen.
        relaunch = honoured { scene ->
            rig.app.relaunch()
            if (scene) rig.showScreen()
        },
        // Deleting the app and installing it again: its files, databases and user defaults are gone, the Keychain, the
        // photo library and the backend keep theirs (what a reinstall forgets), then a cold foreground launch.
        reinstall = honoured {
            rig.mocks.uninstallApp()
            rig.app.relaunch()
            rig.showScreen()
        },
        // This world recorded every key the app drew and the event each keyed create made, so the invite carries it.
        invite = honoured { event ->
            val id = EventId.parse(event) ?: throw IllegalArgumentException("'$event' is not an event id")
            InviteLinkText.format(InviteLink(id, rig.mocks.eventKeys.eventKeyOf(event))).raw
        },
        disk = refusing(
            "the JVM host's files are the mocked disk's, which a test reads through the app's own outcomes",
        ),
        // A report of any shape the platform's open bag can hold, handed over as the mocked provider hands one — beside
        // `process-metrics.deliver`'s recorded ones, so the rule meets the shapes no recording has.
        processMetrics = honoured { fields ->
            rig.mocks.processMetrics.hand(metricPayloadOf(fields))
            MetricReport(fields.size, ProcessMetricRules.account(ProcessMetricReport(fields)).crossings.map { it.key })
        },
    ),
    galleryService(
        seed = honoured { n, kind -> rig.world.seedMockLibrary(n, kind) },
        wipe = refusing(
            "a mocked photo library is fresh for every host, so there is nothing to wipe; the wipe's answer is PhotoKit's " +
                "source, album and folder census, which a mocked library has no counterpart for",
        ),
        addMoving = refusing(
            "a mocked photo library holds no media bytes for a camera's files to become; add a moving photo through the " +
                "typed `library` service's `add` of kind `live-photo`",
        ),
        read = honoured(rig.world.mockGalleryReader()),
    ),
    refusedAdaptersService(
        "the JVM root's caller chooses real or mock per port when it composes the app (JvmApp), so there is no launch " +
            "adapter choice to read or write; an app host's rig build reads one at every start",
    ),
    contractService(
        emptyList(),
        refusal = "host JVM runs no contract in-process: JVM contract bindings run under Gradle in the canonical check",
    ),
    uploadJobService(
        process = refusing("the mocked upload-job queue is the host's own; job sets cannot be handed in"),
        perform = refusing(
            "the mocked upload-job queue is played by its typed service (`upload-queue`), not by an operating system",
        ),
        extensionRecord = refusing("the extension's registration is mocked on this host; its record is the mock's"),
    ),
)
