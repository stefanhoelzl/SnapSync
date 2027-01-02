@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.presentation

import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.request.LinkAnswer
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.domain.sharing.SharingProgressRead
import app.snapsync.domain.version.Store
import app.snapsync.domain.version.VersionRefusal
import app.snapsync.presentation.Switches.mobileData
import app.snapsync.query.membership.MembershipShown
import app.snapsync.testids.testEventId
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.LinkNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import org.orbitmvi.orbit.test.testWithInternalState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The version gate on the SCREEN (capability `app-update-required`): a backend refusal of this build
 * reduced into `UiState`, and the one command it offers.
 *
 * Its own file rather than more cases on `StatusContainerHostTest`, which is at its size ceiling
 * (`docs/build.md`, "Complexity ceilings (fall only)") — and the split is by capability rather than to make a number
 * pass: these exercise one read-model, one layer and one command, and share none of that class's join/create
 * fixtures.
 *
 * What each layer proves is asserted where it lives — `BackendGatewayTest` for the `426` branch,
 * `VersionGateIntegrationTest` for the whole path over the real composed core. These are the reduction: which layer
 * wins, what it carries, and that it goes away again.
 */
class VersionGateHostTest {

    @Test
    fun `a refused build reaches the update screen carrying the minimum and the remedy`() = runTest {
        val refusal = MutableStateFlow<VersionRefusal?>(null)
        gateHost(backgroundScope, refusal).testWithInternalState(this) {
            runOnCreate() // the initial state is the ordinary create layer

            refusal.value = VersionRefusal("0.4")

            val layer = awaitShown().layer
            assertIs<Layer.UpdateRequired>(layer)
            assertEquals("0.4", layer.minimumVersion)
            assertEquals("App Store", layer.store, "a screen whose only remedy is a link names where it leads")
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a build that carries no store page offers no store`() = runTest {
        val refusal = MutableStateFlow<VersionRefusal?>(VersionRefusal("0.4"))
        val host = gateHost(backgroundScope, refusal, store = null)
        assertEquals(Layer.UpdateRequired(minimumVersion = "0.4", store = null), host.screen.value.layer)
    }

    @Test
    fun `the update screen outranks a joined membership and clears again`() = runTest {
        // The rung that matters. A refused build makes no successful backend call, so a joined layer
        // would render a healthy-looking event that is doing nothing at all — the exact appearance this
        // state exists to replace. And it must CLEAR: a refusal that outlived the update would strand
        // the member on an update screen after they had already updated.
        val refusal = MutableStateFlow<VersionRefusal?>(null)
        gateHost(
            backgroundScope,
            refusal,
            config = TestMembership(
                testEventId(GATE_EVENT_ID),
                "Anna's Birthday",
                GATE_CUTOFF,
                maxPhotoDate = GATE_CEILING,
                endsAt = EventEnd(timestamp("2099-12-31T00:00:00Z")),
                deletesAt = DeletesAt(timestamp("2099-12-31T00:00:00Z")),
            ),
        ).testWithInternalState(this) {
            runOnCreate() // the initial state is the joined layer

            refusal.value = VersionRefusal("0.4")
            assertIs<Layer.UpdateRequired>(awaitShown().layer)

            refusal.value = null
            assertIs<Layer.Joined>(awaitShown().layer)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a refusal that named no version still shows the screen and names nothing`() = runTest {
        val refusal = MutableStateFlow<VersionRefusal?>(null)
        gateHost(backgroundScope, refusal).testWithInternalState(this) {
            runOnCreate()
            refusal.value = VersionRefusal(null)
            val layer = awaitShown().layer
            assertIs<Layer.UpdateRequired>(layer)
            assertNull(layer.minimumVersion, "no version was sent, so none is claimed")
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the store tap opens the url the state carries`() = runTest {
        val opened = mutableListOf<String>()
        val host = gateHost(
            backgroundScope,
            MutableStateFlow(VersionRefusal("0.4")),
            openLink = { opened += it },
        )
        assertIs<Layer.UpdateRequired>(host.screen.value.layer)

        host.onOpenAppStore().join()

        assertEquals(listOf(STORE_URL), opened)
    }

    @Test
    fun `a store page the phone did not open is told by the store's name, and the notice stays`() = runTest {
        // The word clears itself on the host's scope. That scope keeps a clock of its own, which stands still: `runTest`'s
        // skips time whenever the test waits, so the word could be cleared before the reduction, on real threads, showed it.
        val timers = CoroutineScope(SupervisorJob() + StandardTestDispatcher(TestCoroutineScheduler()))
        try {
            val host = gateHost(timers, MutableStateFlow(VersionRefusal("0.4")), link = LinkAnswer.NOT_OPENED)
            assertIs<Layer.UpdateRequired>(host.screen.value.layer)

            host.onOpenAppStore().join()

            val told = host.screen.first { it.overlays.linkNotice != null }
            assertEquals(LinkNotice.Store("App Store"), told.overlays.linkNotice)
            assertIs<Layer.UpdateRequired>(told.layer, "the update notice stays as it was")
        } finally {
            timers.cancel()
        }
    }

    @Test
    fun `the store tap does nothing when this build carries no url`() = runTest {
        // The screen renders no button in this state, so the command should be unreachable — but the
        // container reads the URL off the state rather than trusting the caller, which is what makes
        // that true rather than merely intended.
        val opened = mutableListOf<String>()
        val host = gateHost(
            backgroundScope,
            MutableStateFlow(VersionRefusal("0.4")),
            store = null,
            openLink = { opened += it },
        )
        assertIs<Layer.UpdateRequired>(host.screen.value.layer)

        host.onOpenAppStore().join()

        assertTrue(opened.isEmpty(), "no url means no hand-off, never a composed guess")
    }

    @Test
    fun `the store tap opens nothing off the update screen — even on a build that carries a url`() = runTest {
        // A tap that arrives after the refusal cleared — the screen it came from is gone — hands nothing off.
        val opened = mutableListOf<String>()
        val host = gateHost(backgroundScope, openLink = { opened += it })
        assertIs<Layer.CreateEvent>(host.screen.value.layer)

        host.onOpenAppStore().join()

        assertTrue(opened.isEmpty())
    }
}

/** The store link a build carries, offered on the update-required screen. */
private const val STORE_URL = "https://apps.apple.com/de/app/id6781692480"

private const val GATE_EVENT_ID = "11111111-1111-4111-8111-111111111111"
private val GATE_CUTOFF = CaptureCutoff(timestamp("2026-07-06T14:32:11Z"))
private val GATE_CEILING = CaptureCeiling(timestamp("2026-07-13T14:32:11Z"))

/**
 * A container carrying only what this capability needs: the refusal read-model, the build's store URL,
 * and the one command the screen fires. Everything else takes its default, which is what makes these
 * tests state that nothing ELSE is involved in reaching the update screen.
 */
private fun gateHost(
    scope: CoroutineScope,
    refusal: MutableStateFlow<VersionRefusal?> = MutableStateFlow(null),
    store: Store? = Store("App Store", STORE_URL),
    config: TestMembership? = null,
    openLink: (String) -> Unit = {},
    link: LinkAnswer = LinkAnswer.OPENED,
) = TestCommands(openLink = openLink).also { it.openLinkAnswer = { link } }.let { commands ->
    testHost(
        testQueries(
            sync = MutableStateFlow(SharingProgressRead.NotYetRead),
            permission = MutableStateFlow(PhotoGrant.FULL),
            membership = MutableStateFlow(config?.held()?.let { MembershipShown.Held(it) } ?: MembershipShown.None),
            versionRefusal = refusal,
            requests = commands.requests.flows,
            network = AlwaysOnline,
            mobileData = AlwaysAllowed,
        ),
        scope,
        commands = commands.door,
        cutoffFormatter = CutoffFormatter(
            now = instants({ Instant.parse("2026-07-09T12:00:00Z") }),
            zone = TimeZone.UTC,
        ),
        shareableCount = noQueries,
        joinDetails = unanswered,
        facts = testFacts(store = store),
        reduction = Dispatchers.Default,
    )
}
