@file:OptIn(RendersInvite::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.presentation

import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.event.CreationAnswer
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventPhotos
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.foreground.ForegroundReturn
import app.snapsync.domain.foreground.InFront
import app.snapsync.domain.invite.InviteLinkVerdict
import app.snapsync.domain.invite.RendersInvite
import app.snapsync.domain.membership.JoinChoice
import app.snapsync.domain.membership.JoinCommit
import app.snapsync.domain.request.CreateRequest
import app.snapsync.domain.service.FailureCause
import app.snapsync.domain.service.ServiceFault
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.Direction
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.domain.sharing.SharingProgress
import app.snapsync.domain.sharing.SharingProgressRead
import app.snapsync.domain.trust.AttestationState
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.presentation.JoinGateRules.settled
import app.snapsync.presentation.JoinedLayer.message
import app.snapsync.presentation.JoinedLayer.shown
import app.snapsync.presentation.ShownFacts.eventTiming
import app.snapsync.presentation.Switches.mobileData
import app.snapsync.presentation.UiIntents.onIntent
import app.snapsync.presentation.UnjoinedLayer.asksAccessOnJoin
import app.snapsync.presentation.UnjoinedLayer.message
import app.snapsync.query.RequestStatus
import app.snapsync.query.membership.JoinDetails
import app.snapsync.query.membership.MembershipShown
import app.snapsync.query.receiving.DownloadProgress
import app.snapsync.testids.testEventId
import app.snapsync.ui.state.AccessFix
import app.snapsync.ui.state.Arrow
import app.snapsync.ui.state.DirectionCount
import app.snapsync.ui.state.EventTiming
import app.snapsync.ui.state.JoinPhase
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.PendingSwitch
import app.snapsync.ui.state.RefusalCause
import app.snapsync.ui.state.RenameState
import app.snapsync.ui.state.ScreenMessage
import app.snapsync.ui.state.SwitchTo
import app.snapsync.ui.state.SyncCounts
import app.snapsync.ui.state.SyncHealth
import app.snapsync.ui.state.TimeLeft
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState
import app.snapsync.ui.state.step
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.orbitmvi.orbit.test.testWithInternalState
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val EVENT_ID = "11111111-1111-4111-8111-111111111111"

/** Real-time budget for the liveness pin's awaits — generous, because it waits on real dispatchers. */
private val LIVENESS_TIMEOUT = 10.seconds

/** A membership always carries a cutoff (capability `photo-sharing`); no join can pass `null`. */
private val CUTOFF = CaptureCutoff(timestamp("2026-07-06T14:32:11Z"))
private val CEILING = CaptureCeiling(timestamp("2026-07-13T14:32:11Z"))

/** The event's end and deletion as these tests save a membership: far away, so neither is ever reached. */
private val FAR_END = EventEnd(timestamp("2099-12-31T00:00:00Z"))
private val FAR_DELETION = DeletesAt(timestamp("2099-12-31T00:00:00Z"))

// Config seam + store as one fake: save writes the cell, which is exactly how the real Keychain
// adapter behaves. Defaults to present so the sync-state tests reach the joined layer.
private val SAMPLE_CONFIG = TestMembership(
    eventId = testEventId(EVENT_ID),
    name = "Anna's Birthday",
    minPhotoDate = CaptureCutoff(timestamp("2026-07-06T14:32:11Z")),
    maxPhotoDate = CaptureCeiling(timestamp("2026-07-13T14:32:11Z")),
    endsAt = FAR_END,
    deletesAt = FAR_DELETION,
)

// Joined-state helpers keep the assertions readable. Since the joined state carries its membership and
// the invite URL derived from it (capability `sync-status`), an EXPECTED state has to carry them
// too — so these default to the same config the fake config source holds, and derive the URL the same
// way the reduction does.
private fun joined(
    health: SyncHealth,
    pendingSwitch: PendingSwitch? = null,
    config: TestMembership = SAMPLE_CONFIG,
    canChoosePhotos: Boolean = false,
    renameState: RenameState = RenameState.Idle,
    counts: SyncCounts? = null,
    // The fixed clock's reading of the membership's bounds; a test that moves the clock names its own.
    timing: EventTiming = eventTiming(config.startsAt, config.endsAt, NOW_CUTOFF),
) = UiState(
    Layer.Joined(
        membership = config.shown(),
        inviteUrl = shownInvite(config.eventId),
        health = health,
        today = TODAY,
        pendingSwitch = pendingSwitch,
        canChoosePhotos = canChoosePhotos,
        accessFix = (health as? SyncHealth.NeedsAccess)?.let { if (it.canAsk) AccessFix.ASK else AccessFix.SETTINGS },
        timing = timing,
        counts = counts,
        renameState = renameState,
    ),
)

/** The counts line for [shared] and [received] as `done to total` pairs. */
private fun counts(shared: Pair<Int, Int>, received: Pair<Int, Int> = 0 to 0) =
    SyncCounts(progress(shared), progress(received))

private fun progress(p: Pair<Int, Int>) = DirectionCount.Progress(p.first, p.second)

/** The membership a commit provisions: the cutoff the member confirmed, under the loaded name. */
private fun committed(cutoff: String, name: String = "Anna's Birthday") =
    TestMembership(
        testEventId(EVENT_ID),
        name,
        CaptureCutoff(timestamp(cutoff)),
        maxPhotoDate = CEILING,
        endsAt = FAR_END,
        deletesAt = FAR_DELETION,
    )

/** The screen showing [layer] with no overlays — what every expectation in this file means. */
private fun shownAs(layer: Layer) = UiState(layer)

/**
 * The pending event and the phase a join surface reached — what these tests are about.
 *
 * They deliberately do NOT compare the whole state: a loaded phase also carries the range the reduction
 * resolved from the form, and restating that here would assert the resolution rules a second time, in the
 * one place that cannot notice when they change. `RangeResolutionTest` owns those.
 */
private fun UiState.joinStep(): JoinPhase.Detailed.Step? = (layer as? Layer.JoiningEvent)?.phase?.step

private fun UiState.asksAccessOnJoin(): Boolean = (layer as Layer.JoiningEvent).asksAccessOnJoin

private fun assertJoining(state: UiState, eventId: String, phase: JoinPhase) {
    val layer = state.layer
    assertTrue(layer is Layer.JoiningEvent, "expected the join surface, got $layer")
    assertEquals(eventId, layer.eventId)
    assertEquals(phase, layer.phase)
}

/**
 * Choose a participation, then confirm — what the surface does.
 *
 * The commit carries nothing now: it commits what the reduction resolved from the form (capability
 * `sync-status`), so a test that wants a particular direction or album opt-in has to make that
 * choice rather than hand the container a pre-resolved answer. The RANGE is left at its defaults, which
 * resolve to the full event window — the value these tests were passing explicitly.
 */
private fun StatusContainerHost.confirmJoinAs(
    direction: Direction = Direction.Both,
    saveToAlbum: Boolean = false,
) {
    form.onShareOn(switchTo(direction.includesUpload))
    form.onReceiveOn(switchTo(direction.includesDownload))
    form.onSaveToAlbum(switchTo(saveToAlbum))
    onConfirmJoin()
}

private fun syncing(
    up: Arrow,
    down: Arrow = Arrow.HIDDEN,
    config: TestMembership = SAMPLE_CONFIG,
    counts: SyncCounts,
) = joined(SyncHealth.Syncing(up, down), config = config, counts = counts)

/** The direction-masking tests' membership: SAMPLE_CONFIG's window, receive-only. */
private val downloadOnly = SAMPLE_CONFIG.copy(direction = Direction.DownloadOnly)

/** Settled with [shared] of the member's photos shared and nothing to receive. */
private fun inSync(shared: Int = 0) = joined(SyncHealth.InSync, counts = counts(shared to shared))
private val joinedLoading get() = joined(SyncHealth.Loading)
private fun needsAccess(p: PhotoGrant) = joined(SyncHealth.NeedsAccess(canAsk = p == PhotoGrant.UNDECIDED))

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class FakeSharingProgress private constructor(private val flow: MutableStateFlow<SharingProgressRead>) :
    StateFlow<SharingProgressRead> by flow {
    constructor(initial: SharingProgressRead = SharingProgressRead.Read(snapshot())) : this(MutableStateFlow(initial))
    constructor(initial: SharingProgress) : this(SharingProgressRead.Read(initial))

    /** The progress it holds now, read, as a test sets it. */
    var progress: SharingProgress
        get() = (flow.value as SharingProgressRead.Read).progress
        set(v) {
            flow.value = SharingProgressRead.Read(v)
        }
}

// A plain permission cell (no port interface): the host observes a bare StateFlow since the step-9
// split — presentation never names `ports/`, so neither do its fakes.
internal class FakePermissionSource(
    initial: PhotoGrant = PhotoGrant.FULL,
) {
    val permission = MutableStateFlow(initial)
}

internal class FakeConfig(initial: TestMembership? = SAMPLE_CONFIG) {
    private val flow = MutableStateFlow(initial)
    val config: StateFlow<MembershipShown> = flow.held()
    val keys: EventKeyView = flow.plainKeys()
    fun save(config: TestMembership) {
        flow.value = config
    }
    fun clear() {
        flow.value = null
    }
}

// The permission actions are bundle commands since step 9 (`requestAccess`/`openSettings`); this spy
// supplies their bound halves.
private class SpyRequester {
    var requests = 0
    var settingsOpens = 0

    fun request() {
        requests++
    }

    fun openSettings() {
        settingsOpens++
    }
}

private class SpyCreator {
    val created = mutableListOf<String>()
    val starts = mutableListOf<String>()
    val ends = mutableListOf<String>()
    fun create(request: CreateRequest) {
        created += request.name.text
        starts += request.startsAt.at.text()
        ends += request.endsAt.at.text()
    }
}

private fun snapshot(
    pending: Int = 0,
    completed: Int = 0,
    total: Int = 0,
) = SharingProgress(shared = completed, total = total, handedOver = pending)

/** What the fixed clock below yields as a cutoff — the seed when `createdAt` is absent or unparseable. */
private val NOW_CUTOFF = timestamp("2026-07-09T12:00:00Z")

/** The fixed clock's date, in the UTC these tests run in. */
private val TODAY = LocalDate(2026, 7, 9)

/**
 * The event's window ceiling (`endsAt` / the join `until`), a plausible week-long window after every
 * `startsAt` used below (CUTOFF, and the `2026-07-0x…` literals). Threaded through `JoinDetails.Found`,
 * the join phases, and `onConfirmJoin`/`onConfirmSwitch`'s `until` (capability event date-range).
 */
private val ENDS_AT = EventEnd(timestamp("2026-07-13T14:32:11Z"))

/** The event's server-derived retention deadline (capability `event-lifetime`), carried on every details
 *  load; the gate states it before confirm. */
private val DELETES_AT = DeletesAt(timestamp("2026-08-05T14:32:11Z"))

/**
 * The **real** [CutoffFormatter] on a fixed instant in UTC. Deliberately not a hand-rolled fake: the
 * `createdAt` → cutoff normalization depends on the actual ISO-8601 codec (the backend mints `createdAt`
 * with milliseconds, which must be truncated to the second-precision invariant), and a fake formatter
 * would assert nothing about that.
 */
private fun fixedCutoffFormatter() = CutoffFormatter(
    now = instants({ NOW_CUTOFF.at }),
    zone = TimeZone.UTC,
)

/** A clock the test can move, so the not-started tick can be watched retiring itself. */
private class MovableClock(var instant: Instant) : Clock {
    override fun now(): Instant = instant
}

private fun movableCutoffFormatter(clock: MovableClock) =
    CutoffFormatter(now = instants(clock::now), zone = TimeZone.UTC)

private fun host(
    source: FakeSharingProgress,
    scope: CoroutineScope,
    // The reduction lane: a test that moves time hands the test's own, so the screen's clock follows it.
    reduction: CoroutineDispatcher = Dispatchers.Default,
    permission: FakePermissionSource = FakePermissionSource(),
    requester: SpyRequester = SpyRequester(),
    configFake: FakeConfig = FakeConfig(),
    loadJoinDetails: suspend (String) -> JoinDetails = { JoinDetails.Unanswered(ServiceFault.UNREACHABLE) },
    commitJoin: suspend (JoinChoice) -> JoinCommit = { _ -> JoinCommit.Failed(FailureCause.OnDevice) },
    leave: () -> Unit = {},
    verification: DeviceVerification = testVerification(),
    commands: TestCommands = TestCommands(
        leave = leave,
        commitJoin = commitJoin,
        requestAccess = requester::request,
        openSettings = requester::openSettings,
    ),
) = testHost(
    testQueries(
        source,
        permission.permission,
        configFake.config,
        eventKey = configFake.keys,
        requests = commands.requests.flows,
        verification = verification,
        network = AlwaysOnline,
        mobileData = AlwaysAllowed,
    ),
    scope,
    joinDetails = joinDetails(loadJoinDetails),
    commands = commands.door,
    cutoffFormatter = fixedCutoffFormatter(),
    shareableCount = noQueries,
    reduction = reduction,
)

/** A first join (config absent) whose details load succeeds — the gate the explainer is decided in. */
private fun TestScope.firstJoinGate(
    permission: PhotoGrant,
    requester: SpyRequester,
    configFake: FakeConfig = FakeConfig(null),
    commitJoin: suspend (JoinChoice) -> JoinCommit = { _ -> JoinCommit.Failed(FailureCause.OnDevice) },
    // Counts details fetches — a switch's post-leave derivation must re-use the load, never re-run it.
    onLoad: () -> Unit = {},
    leave: () -> Unit = {},
) = host(
    FakeSharingProgress(SharingProgressRead.NotYetRead),
    backgroundScope,
    permission = FakePermissionSource(permission),
    requester = requester,
    configFake = configFake,
    loadJoinDetails = {
        onLoad()
        found("My Party", EventStart(timestamp("2026-07-06T00:00:00Z")), ENDS_AT, DELETES_AT)
    },
    commitJoin = commitJoin,
    leave = leave,
)

class StatusContainerHostTest {

    // The pin (`docs/architecture.md`, "Concurrency and failure"): Orbit's event loop runs on the lane the composition
    // names, never on Orbit's own default — which an upgrade could change, and which a host that must see every task
    // could not see.
    @Test
    fun `the container reduces on the lane the composition names`() = runTest {
        val lane = Dispatchers.Default.limitedParallelism(1)
        val host = testHost(
            testQueries(
                FakeSharingProgress(SharingProgressRead.NotYetRead),
                FakePermissionSource().permission,
                FakeConfig().config,
                eventKey = FakeConfig().keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            commands = TestCommands().door,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            joinDetails = unanswered,
            reduction = lane,
        )
        assertSame(lane, host.container.scope.coroutineContext[ContinuationInterceptor])
    }

    // The create layer is the top rung: config absent, reduced from the creation status.
    private fun createHost(
        creation: RequestStatus<CreationAnswer>,
        permission: FakePermissionSource = FakePermissionSource(PhotoGrant.FULL),
        creator: SpyCreator = SpyCreator(),
        scope: CoroutineScope,
        foreground: MutableStateFlow<ForegroundReturn> = MutableStateFlow(ForegroundReturn.NONE),
        // Whether a create is answered, as the live door's work answers it, or runs on.
        answers: Boolean = true,
    ): StatusContainerHost {
        val config = FakeConfig(null)
        val created = MutableStateFlow(creation)
        return TestCommands(
            create = { request ->
                creator.create(request)
                if (answers) created.value = RequestStatus.Done(request.id, CreationAnswer.Failed(ServiceFault.UNREACHABLE))
                null
            },
        ).let { commands ->
            testHost(
                testQueries(
                    FakeSharingProgress(),
                    permission.permission,
                    config.config,
                    eventKey = config.keys,
                    creation = created,
                    foreground = foreground,
                    requests = commands.requests.flows,
                    network = AlwaysOnline,
                    mobileData = AlwaysAllowed,
                ),
                scope,
                commands = commands.door,
                cutoffFormatter = fixedCutoffFormatter(),
                shareableCount = noQueries,
                joinDetails = unanswered,
                reduction = Dispatchers.Default,
            )
        }
    }

    // ── the not-started clock line (capability `sync-status`) ──────────────────────────────

    /** An event that has not begun: its start is after the fixed NOW_CUTOFF (2026-07-09T12:00:00Z). */
    private val futureStart = EventStart(timestamp("2026-07-09T18:00:00Z"))

    private fun notStartedConfig(startsAt: EventStart = futureStart) = TestMembership(
        eventId = testEventId(EVENT_ID),
        name = "Anna's Birthday",
        // The floor guarantees this shape: `minPhotoDate == max(chosen, startsAt) == startsAt` pre-start.
        minPhotoDate = CaptureCutoff(startsAt.at),
        maxPhotoDate = CEILING,
        startsAt = startsAt,
        endsAt = FAR_END,
        deletesAt = FAR_DELETION,
    )

    @Test
    fun `a future event start reduces to NotStarted whatever the snapshot says`() = runTest {
        // The snapshot says there is work to do; the clock says the event has not begun. The clock wins,
        // because nothing of this member's CAN be syncing — the floor makes it impossible.
        val host = host(
            FakeSharingProgress(snapshot(pending = 3, total = 5)),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(notStartedConfig()),
        )
        assertEquals(joined(SyncHealth.NotStarted, config = notStartedConfig()), host.screen.value)
    }

    @Test
    fun `permission outranks the not-started state`() = runTest {
        // Permission is the only ACTIONABLE state, and it must be resolved BEFORE the event begins or the
        // member misses the start. Burying it behind the clock line would ambush them with a permission
        // prompt at the very moment the party starts.
        val host = host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.REFUSED),
            configFake = FakeConfig(notStartedConfig()),
        )
        assertEquals(
            joined(SyncHealth.NeedsAccess(canAsk = false), config = notStartedConfig()),
            host.screen.value,
        )
    }

    @Test
    fun `a past event start reduces from the snapshot exactly as before`() = runTest {
        val host = host(
            FakeSharingProgress(snapshot(completed = 5, total = 5)),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG), // startsAt defaults to CUTOFF, which precedes now
        )
        assertEquals(inSync(shared = 5), host.screen.value)
    }

    @Test
    fun `an event starting exactly now is already started`() = runTest {
        // The boundary: the comparison is `startsAt > now`, so the start instant itself is NOT "not
        // started" — consistent with the cutoff's own at-or-after (`creationDate >= cutoff`) inclusivity.
        val host = host(
            FakeSharingProgress(snapshot(completed = 0, total = 0)),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(notStartedConfig(startsAt = EventStart(NOW_CUTOFF))),
        )
        assertEquals(
            joined(SyncHealth.InSync, config = notStartedConfig(EventStart(NOW_CUTOFF)), counts = counts(0 to 0)),
            host.screen.value,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `away from the front the clock stands still, and a return reads it afresh`() = runTest {
        val clock = MovableClock(NOW_CUTOFF.at)
        val config = FakeConfig(notStartedConfig())
        val inFront = MutableStateFlow(InFront.AWAY)
        val host = testHost(
            testQueries(
                FakeSharingProgress(snapshot(completed = 0, total = 0)),
                FakePermissionSource(PhotoGrant.FULL).permission,
                config.config,
                eventKey = config.keys,
                inFront = inFront,
            ),
            backgroundScope,
            cutoffFormatter = movableCutoffFormatter(clock),
            reduction = StandardTestDispatcher(testScheduler),
        )
        host.testWithInternalState(this) {
            runOnCreate()
            runCurrent()
            assertEquals(SyncHealth.NotStarted, (containerHost.screen.value.layer as Layer.Joined).health)
            // The start passes while the app is away: no tick reads it.
            clock.instant = Instant.parse("2026-07-09T18:00:01Z")
            advanceTimeBy(61_000)
            assertEquals(SyncHealth.NotStarted, (containerHost.screen.value.layer as Layer.Joined).health)

            inFront.value = InFront.IN_FRONT
            advanceTimeBy(1_000)
            assertEquals(SyncHealth.InSync, (containerHost.screen.value.layer as Layer.Joined).health)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the foreground tick retires the clock line when the start passes`() = runTest {
        // NotStarted is the one health driven by WALL-CLOCK time, not the ledger — no snapshot emission
        // would ever retire it. Without the tick the clock line would sit there past the start until
        // something unrelated happened to re-emit.
        val clock = MovableClock(NOW_CUTOFF.at)
        val config = FakeConfig(notStartedConfig())
        val host = testHost(
            testQueries(
                FakeSharingProgress(snapshot(completed = 0, total = 0)),
                FakePermissionSource(PhotoGrant.FULL).permission,
                config.config,
                eventKey = config.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = movableCutoffFormatter(clock),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = StandardTestDispatcher(testScheduler),
        )
        host.testWithInternalState(this) {
            runOnCreate()

            // A minute passes; the event still has not begun, so the line stands.
            advanceTimeBy(61_000)
            assertEquals(
                joined(SyncHealth.NotStarted, config = notStartedConfig()),
                containerHost.screen.value,
            )

            // The start passes. The next tick re-derives from the snapshot — no ledger event required,
            // and no source has changed.
            clock.instant = Instant.parse("2026-07-09T18:00:01Z")
            advanceTimeBy(61_000)
            assertEquals(
                joined(
                    SyncHealth.InSync,
                    config = notStartedConfig(),
                    counts = counts(0 to 0),
                    timing = eventTiming(futureStart, FAR_END, timestamp("2026-07-09T18:00:01Z")),
                ),
                containerHost.screen.value,
            )

            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `work in flight maps to Syncing with a pulsing up arrow`() = runTest {
        val source = FakeSharingProgress()
        host(source, backgroundScope).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(pending = 35, completed = 12, total = 47)
            expectShown(syncing(up = Arrow.PULSING, counts = counts(12 to 47))) // completed<total, pending>0
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `work remaining but no jobs yet maps to Syncing with a static up arrow`() = runTest {
        val source = FakeSharingProgress()
        host(source, backgroundScope).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(completed = 0, total = 5) // pending 0
            expectShown(syncing(up = Arrow.STATIC, counts = counts(0 to 5)))
            cancelAndIgnoreRemainingItems()
        }
    }

    // A joined host with an explicit participation direction + download progress, for arrow masking.
    private fun directionHost(
        source: FakeSharingProgress,
        scope: CoroutineScope,
        direction: Direction,
        download: DownloadProgress = DownloadProgress(0, 0),
    ): StatusContainerHost {
        val cfg =
            FakeConfig(
                TestMembership(
                    testEventId(EVENT_ID),
                    "Anna's Birthday",
                    CUTOFF,
                    maxPhotoDate = CEILING,
                    direction = direction,
                    endsAt = FAR_END,
                    deletesAt = FAR_DELETION,
                ),
            )
        return TestCommands().let { commands ->
            testHost(
                testQueries(
                    source,
                    FakePermissionSource(PhotoGrant.FULL).permission,
                    cfg.config,
                    eventKey = cfg.keys,
                    download = MutableStateFlow(download),
                    requests = commands.requests.flows,
                    network = AlwaysOnline,
                    mobileData = AlwaysAllowed,
                ),
                scope,
                cutoffFormatter = fixedCutoffFormatter(),
                shareableCount = noQueries,
                commands = commands.door,
                joinDetails = unanswered,
                reduction = Dispatchers.Default,
            )
        }
    }

    // ---- An opted-out arm hides itself through its ZERO TOTAL, not through a mask -----------------------
    //
    // Four tests used to live here asserting the direction mask: they fed a download-only membership
    // `total = 5` (a gallery of un-uploaded photos) and checked the arrow was force-hidden over the top.
    // That input is now UNREACHABLE — a non-contributing membership's N is 0 (capability
    // `photo-sharing`), and an upload-only membership never reconciles, so its download total is 0
    // (capability `receiving-photos`). They tested a mechanism that no longer exists against a state the system
    // can no longer produce.
    //
    // The contract they protected is not lost; it is proved across the three layers that actually own it:
    //  · `:core` feature/status — a non-contributing membership totals 0, without walking the library
    //  · here                  — a zero total hides its arrow, and a NON-zero one shows it (below)
    //  · `:test:integration`   — a real download-only join reads "In sync" through the real stack
    // Which is the point: the direction contract is now kept by the counts, so this layer need not know it.

    @Test
    fun `an opted-out arm hides its arrow through a zero total`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        // A download-only membership as the system can actually present it: nothing to upload (N=0),
        // imports still arriving. No mask involved — `0 < 0` is false.
        directionHost(source, backgroundScope, Direction.DownloadOnly, DownloadProgress(2, 5, inFlight = 1))
            .testWithInternalState(this) {
                runOnCreate()
                source.progress = snapshot(completed = 0, total = 0)
                expectShown(
                    syncing(
                        up = Arrow.HIDDEN,
                        down = Arrow.PULSING,
                        config = downloadOnly,
                        counts = SyncCounts(DirectionCount.Off, progress(2 to 5)),
                    ),
                )
                cancelAndIgnoreRemainingItems()
            }
    }

    @Test
    fun `both arms at zero read In sync whatever the membership`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        directionHost(source, backgroundScope, Direction.DownloadOnly, DownloadProgress(5, 5))
            .testWithInternalState(this) {
                runOnCreate()
                source.progress = snapshot(completed = 0, total = 0) // contributes nothing → nothing outstanding
                expectShown(
                    joined(
                        SyncHealth.InSync,
                        config = downloadOnly,
                        counts = SyncCounts(DirectionCount.Off, progress(5 to 5)),
                    ),
                )
                cancelAndIgnoreRemainingItems()
            }
    }

    /**
     * **The smoke detector** (capability `sync-status`).
     *
     * If a non-contributing membership ever reports upload work, the arrow SHOWS. There is no mask left to
     * swallow it. This is the single most important assertion in this file, and it is the one the old mask
     * made impossible: for a full release cycle a download-only member's camera roll uploaded to a stranger's
     * event while this screen read a serene "In sync", because the one surface that could have told them was
     * the surface hiding it (capability `background-upload`).
     *
     * If the counts are right this state never occurs. If they are wrong, an arrow the member never asked for
     * is the only signal anyone gets — so the display must never assert a contract the system is not keeping.
     */
    @Test
    fun `an upload arrow shows if a non-contributing membership ever reports upload work`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        directionHost(source, backgroundScope, Direction.DownloadOnly, DownloadProgress(5, 5))
            .testWithInternalState(this) {
                runOnCreate()
                // The direction gate is NOT being honoured somewhere upstream: work is being reported for a
                // membership that promised to share nothing.
                source.progress = snapshot(pending = 2, completed = 1, total = 5)
                // Surfaced, not concealed.
                // Counted too, not shown as "not sharing": the counts line obeys the same rule as the arrow.
                expectShown(
                    syncing(
                        up = Arrow.PULSING,
                        down = Arrow.HIDDEN,
                        config = downloadOnly,
                        counts = counts(1 to 5, received = 5 to 5),
                    ),
                )
                cancelAndIgnoreRemainingItems()
            }
    }

    @Test
    fun `config absent with idle creation shows the create input`() = runTest {
        val host = createHost(Creating.Idle, scope = backgroundScope)
        assertEquals(shownAs(createLayerAt(fixedCutoffFormatter(), error = null)), host.screen.value)
    }

    @Test
    fun `config absent with in-flight creation shows the creating state`() = runTest {
        val host = createHost(Creating.InFlight, scope = backgroundScope)
        assertEquals(shownAs(Layer.CreatingEvent), host.screen.value)
    }

    @Test
    fun `config absent with a refused create shows the input naming what was refused — name or dates`() = runTest {
        for ((reason, copy) in listOf(
            CreationAnswer.InvalidName to ScreenMessage.CREATE_NAME_REFUSED,
            CreationAnswer.InvalidWindow to ScreenMessage.CREATE_DATES_REFUSED,
        )) {
            val host = createHost(Creating.answered(reason), scope = backgroundScope)
            assertEquals(shownAs(createLayerAt(fixedCutoffFormatter(), error = copy)), host.screen.value)
        }
    }

    @Test
    fun `a create still running shows the preparing screen, whether or not its run has begun`() = runTest {
        val host = createHost(Creating.Idle, scope = backgroundScope, answers = false)
        host.onCreateEvent("My Party", LocalDateTime(2026, 7, 14, 18, 0), LocalDateTime(2026, 7, 18, 18, 0))
        withContext(Dispatchers.Default) {
            withTimeout(5.seconds) { host.screen.first { it.layer == Layer.CreatingEvent } }
        }
    }

    @Test
    fun `a create answered with its event shows the form with nothing refused`() = runTest {
        // The minted event opens the join gate, which the form gives way to; the form itself has no error to show.
        val created = Creating.answered(CreationAnswer.Created(testEventId(EVENT_ID), key = null))
        val host = createHost(created, scope = backgroundScope)
        assertEquals(shownAs(createLayerAt(fixedCutoffFormatter())), host.screen.value)
    }

    @Test
    fun `config absent with a server failure shows the input with how the service failed`() = runTest {
        val host =
            createHost(Creating.answered(CreationAnswer.Failed(ServiceFault.UNREACHABLE)), scope = backgroundScope)
        assertEquals(
            shownAs(createLayerAt(fixedCutoffFormatter(), error = ScreenMessage.SERVICE_UNREACHABLE)),
            host.screen.value,
        )
    }

    @Test
    fun `create layer ignores permission`() = runTest {
        val host = createHost(
            Creating.Idle,
            permission = FakePermissionSource(PhotoGrant.REFUSED),
            scope = backgroundScope,
        )
        // Config absent outranks a non-granted permission — still the create input, not the joined layer.
        assertEquals(shownAs(createLayerAt(fixedCutoffFormatter())), host.screen.value)
    }

    @Test
    fun `onCreateEvent delegates to the creator`() = runTest {
        val creator = SpyCreator()
        val host = createHost(Creating.Idle, creator = creator, scope = backgroundScope)
        host.testWithInternalState(this) {
            containerHost.onCreateEvent(
                "My Party",
                LocalDateTime(2026, 7, 14, 18, 0),
                LocalDateTime(2026, 7, 18, 18, 0),
            )
        }
        advanceUntilIdle()
        assertEquals(listOf("My Party"), creator.created)
        // The screen hands over LOCAL picks; the container converts them through the one cutoff codec, so
        // `:ui:screens` never touches a clock, a timezone, or a cutoff string.
        assertEquals(listOf("2026-07-14T18:00:00Z"), creator.starts)
        assertEquals(listOf("2026-07-18T18:00:00Z"), creator.ends)
    }

    @Test
    fun `a name that is none is refused on the form and creates nothing`() = runTest {
        val creator = SpyCreator()
        val host = createHost(Creating.Idle, creator = creator, scope = backgroundScope)
        val refused = shownAs(createLayerAt(fixedCutoffFormatter(), error = ScreenMessage.CREATE_NAME_REFUSED))
        for (none in listOf("   ", "x".repeat(101))) {
            host.onCreateEvent(none, LocalDateTime(2026, 7, 14, 18, 0), LocalDateTime(2026, 7, 18, 18, 0))
            withContext(Dispatchers.Default) {
                withTimeout(5.seconds) { host.screen.first { it == refused } }
            }
        }
        assertEquals(emptyList(), creator.created, "nothing was asked")
    }

    // The mint itself is pinned in `CreateEventTest` (application/event) and the full create→gate→join stack in
    // `:test:integration`'s `create_event_lifts_the_setup_gate`. What stays here is presentation's own half: a create
    // answered with its minted id routes into the gate, and a failed status shows the error and opens no gate.

    @Test
    fun `a minted event routes into the join gate then confirming joins with the cutoff`() = runTest {
        val config = FakeConfig(null)
        val host = TestCommands(
            create = { CreationAnswer.Created(testEventId(EVENT_ID), key = null) },
            commitJoin = { join ->
                config.save(
                    TestMembership(
                        join.event.id,
                        join.event.name.text,
                        minPhotoDate = join.from,
                        maxPhotoDate = CEILING,
                        startsAt = join.event.range.start,
                        direction = join.direction,
                        endsAt = FAR_END,
                        deletesAt = FAR_DELETION,
                    ),
                )
                JoinCommit.Committed
            },
        ).let { commands ->
            testHost(
                testQueries(
                    FakeSharingProgress(),
                    FakePermissionSource(PhotoGrant.FULL).permission,
                    config.config,
                    eventKey = config.keys,
                    requests = commands.requests.flows,
                    creation = commands.requests.creation.status,
                    network = AlwaysOnline,
                    mobileData = AlwaysAllowed,
                ),
                backgroundScope,
                commands = commands.door,
                joinDetails = joinDetails {
                    found(
                        "My Party",
                        EventStart(timestamp("2026-07-06T00:00:00Z")),
                        ENDS_AT,
                        DELETES_AT,
                    )
                },
                cutoffFormatter = fixedCutoffFormatter(),
                shareableCount = noQueries,
                reduction = Dispatchers.Default,
            )
        }
        host.testWithInternalState(this) {
            runOnCreate()
            // A create answered with its minted id routes into the gate (non-auto-confirmed).
            containerHost.onCreateEvent("My Party", LocalDateTime(2026, 7, 6, 0, 0), LocalDateTime(2026, 7, 18, 18, 0))
            // minted → routed into the gate → loaded, offering Join with the event's start as the default.
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            containerHost.confirmJoinAs()
            // Confirm provisions → config present + granted + snapshot total 0 → settled. The state now
            // carries the membership the commit persisted, so the expectation names it.
            expectShown(
                joined(
                    SyncHealth.InSync,
                    config = committed("2026-07-06T00:00:00Z", "My Party"),
                    counts = counts(0 to 0),
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(
            CaptureCutoff(timestamp("2026-07-06T00:00:00Z")),
            config.config.value.held?.share?.range?.from,
        )
    }

    @Test
    fun `a failed create surfaces the inline error and opens no gate`() = runTest {
        val config = FakeConfig(null)
        val creationStatus = MutableStateFlow<RequestStatus<CreationAnswer>>(Creating.Idle)
        val host = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource(PhotoGrant.FULL).permission,
                config.config,
                eventKey = config.keys,
                creation = creationStatus,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        host.testWithInternalState(this) {
            runOnCreate()
            // A create the service failed is answered on the status with how it failed — the inline error says so, and
            // no gate opens: only a create answered with its minted event opens one.
            creationStatus.value = Creating.answered(CreationAnswer.Failed(ServiceFault.UNREACHABLE))
            expectShown(shownAs(createLayerAt(fixedCutoffFormatter(), error = ScreenMessage.SERVICE_UNREACHABLE)))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a re-join shows the listing-derived snapshot and never a join state`() = runTest {
        // Seed Loading so the transition to the listing snapshot is a real change (equal states conflate).
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        host(source, backgroundScope).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(completed = 12, total = 47)
            expectShown(
                syncing(up = Arrow.STATIC, counts = counts(12 to 47)),
            ) // rising synced count, no join screen
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `empty library maps to In sync`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 1, total = 3))
        host(source, backgroundScope).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(completed = 0, total = 0)
            expectShown(inSync())
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `all present photos synced maps to In sync`() = runTest {
        // Seed a Syncing state so the transition to settled is a real change.
        val source = FakeSharingProgress(snapshot(completed = 1, total = 10))
        host(source, backgroundScope).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(completed = 34, total = 34)
            expectShown(inSync(shared = 34))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a newer snapshot replaces the displayed state entirely`() = runTest {
        val source = FakeSharingProgress()
        host(source, backgroundScope).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(completed = 1, total = 10)
            expectShown(syncing(up = Arrow.STATIC, counts = counts(1 to 10)))
            source.progress = snapshot(completed = 10, total = 10)
            expectShown(inSync(shared = 10))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `initial state derives from source values and never a guess`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val container = host(source, backgroundScope).container

        assertEquals(inSync(shared = 34), container.stateFlow.value.ui)
    }

    @Test
    fun `denied permission with config present folds into the NeedsAccess status line`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val permission = FakePermissionSource(PhotoGrant.REFUSED)
        val container = host(source, backgroundScope, permission = permission).container

        assertEquals(needsAccess(PhotoGrant.REFUSED), container.stateFlow.value.ui)
    }

    @Test
    fun `not-determined permission with config present shows NeedsAccess`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val permission = FakePermissionSource(PhotoGrant.UNDECIDED)
        val container = host(source, backgroundScope, permission = permission).container

        assertEquals(needsAccess(PhotoGrant.UNDECIDED), container.stateFlow.value.ui)
    }

    @Test
    fun `a limited grant reduces from the snapshot and never to NeedsAccess`() = runTest {
        // A partial grant is a working state (capability `photo-access`): the selection defines
        // the scope, so the settled snapshot reads In sync — not the permission-attention line — and the
        // joined layer carries the choose-more-photos resting affordance.
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val permission = FakePermissionSource(PhotoGrant.LIMITED)
        val container = host(source, backgroundScope, permission = permission).container

        assertEquals(
            joined(SyncHealth.InSync, canChoosePhotos = true, counts = counts(34 to 34)),
            container.stateFlow.value.ui,
        )
    }

    @Test
    fun `a full grant offers no choose-photos affordance`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val permission = FakePermissionSource(PhotoGrant.FULL)
        val container = host(source, backgroundScope, permission = permission).container

        assertEquals(false, (container.stateFlow.value.ui.layer as Layer.Joined).canChoosePhotos)
    }

    @Test
    fun `revoking permission mid-sync switches the status line to NeedsAccess`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val permission = FakePermissionSource(PhotoGrant.FULL)
        host(source, backgroundScope, permission = permission).testWithInternalState(this) {
            runOnCreate()
            permission.permission.value = PhotoGrant.REFUSED
            expectShown(needsAccess(PhotoGrant.REFUSED))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `absent config shows the create layer even when granted`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        val permission = FakePermissionSource(PhotoGrant.FULL)
        val container =
            host(source, backgroundScope, permission = permission, configFake = FakeConfig(null)).container

        assertEquals(shownAs(createLayerAt(fixedCutoffFormatter())), container.stateFlow.value.ui)
    }

    @Test
    fun `loading snapshot with config and granted permission maps to a joined loading`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        val permission = FakePermissionSource(PhotoGrant.FULL)
        val container = host(source, backgroundScope, permission = permission).container

        assertEquals(joinedLoading, container.stateFlow.value.ui)
    }

    // A known problem shows before the app has looked: missing access needs no count, so it is never held behind one.
    @Test
    fun `permission outranks a loading snapshot when config is present`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        val permission = FakePermissionSource(PhotoGrant.UNDECIDED)
        val container = host(source, backgroundScope, permission = permission).container

        assertEquals(needsAccess(PhotoGrant.UNDECIDED), container.stateFlow.value.ui)
    }

    @Test
    fun `absent config outranks a loading snapshot`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        val permission = FakePermissionSource(PhotoGrant.UNDECIDED)
        val container =
            host(source, backgroundScope, permission = permission, configFake = FakeConfig(null)).container

        assertEquals(shownAs(createLayerAt(fixedCutoffFormatter())), container.stateFlow.value.ui)
    }

    @Test
    fun `granting permission reveals the current sync state`() = runTest {
        val source = FakeSharingProgress(snapshot(completed = 34, total = 34))
        val permission = FakePermissionSource(PhotoGrant.UNDECIDED)
        host(source, backgroundScope, permission = permission).testWithInternalState(this) {
            runOnCreate()
            permission.permission.value = PhotoGrant.FULL
            expectShown(inSync(shared = 34))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a second-precision event createdAt survives normalization unchanged`() = runTest {
        // A `createdAt` already at second precision round-trips through normalization unchanged
        // (capability `photo-sharing`).
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = {
                found(
                    "Anna's Birthday",
                    EventStart(timestamp("2026-07-06T14:32:11Z")),
                    ENDS_AT,
                    DELETES_AT,
                )
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "Anna's Birthday",
                    EventStart(timestamp("2026-07-06T14:32:11Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the gate defaults the cutoff to the event start rather than to now`() = runTest {
        // The seed-from-createdAt (and its fall-back-to-now) is GONE. `startsAt` is always present on a
        // successful load — the backend synthesizes one for legacy markers and `BackendEventDirectory`
        // fails the load rather than invent one — so the default is simply the event's start. Normalizing
        // a millisecond-bearing value is that source's job now, and is tested there.
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = {
                found(
                    "Anna's Birthday",
                    EventStart(timestamp("2026-07-04T18:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                )
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            // Note it is NOT NOW_CUTOFF (2026-07-09): the event's own start wins.
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "Anna's Birthday",
                    EventStart(timestamp("2026-07-04T18:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a first-join deeplink opens the gate and confirming enrolls then joins`() = runTest {
        val configFake = FakeConfig(null)
        val enrolled = mutableListOf<EventId>()
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = configFake,
            loadJoinDetails = { found("Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { join ->
                enrolled += join.event.id
                configFake.save(
                    TestMembership(
                        join.event.id,
                        join.event.name.text,
                        CUTOFF,
                        maxPhotoDate = CEILING,
                        endsAt = FAR_END,
                        deletesAt = FAR_DELETION,
                    ),
                )
                JoinCommit.Committed
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            containerHost.confirmJoinAs()
            expectShown(joinedLoading) // commit saved config -> present + granted + Loading snapshot
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(listOf(testEventId(EVENT_ID)), enrolled)
    }

    @Test
    fun `a 404 on details blocks the join with no commit`() = runTest {
        var commits = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = { JoinDetails.NotFound },
            commitJoin = { _ ->
                commits++
                JoinCommit.Committed
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(awaitShown(), EVENT_ID, JoinPhase.NotFound)
            containerHost.confirmJoinAs() // inert when not Ready
            containerHost.onCancelJoin()
            expectShown(shownAs(createLayerAt(fixedCutoffFormatter())))
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, commits)
    }

    @Test
    fun `a load failure is retryable`() = runTest {
        var attempt = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = {
                if (attempt++ == 0) {
                    JoinDetails.Unanswered(ServiceFault.UNREACHABLE)
                } else {
                    found(
                        "Anna's Birthday",
                        EventStart(CUTOFF.at),
                        ENDS_AT,
                        DELETES_AT,
                    )
                }
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(awaitShown(), EVENT_ID, JoinPhase.LoadFailed)
            containerHost.onRetryLoad()
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a failed enrollment leaves a retryable commit-failed state and does not join`() = runTest {
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = { found("Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { _ -> JoinCommit.Failed(FailureCause.OnDevice) },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            containerHost.confirmJoinAs()
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.CommitFailed,
                    "Anna's Birthday",
                    EventStart(CUTOFF.at),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `re-scanning the already-joined event is a no-op`() = runTest {
        var loads = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG),
            loadJoinDetails = {
                loads++
                found("x", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            expectNoItems()
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, loads)
    }

    /**
     * The platform delivers the same link TWICE (capability `join-event`): measured on build 687, once on
     * an iOS 18.7.9 cold launch ~130 ms apart and again on iOS 26.6 both while running (8 ms) and cold
     * (105 ms), because the scene delegate and SwiftUI's `.onOpenURL` are both live and neither is
     * reliable alone. "Exactly once" is therefore enforced here, not assumed of the hooks.
     *
     * `loads` is the oracle rather than the state: a second `startPending` would reset the phase to
     * Loading and re-fetch, and the re-fetch is the visible cost.
     */
    @Test
    fun `the same link delivered twice starts one pending join`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        var loads = 0
        val ready = phaseAt(JoinPhase.Detailed.Step.Ready, "New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG),
            loadJoinDetails = {
                loads++
                found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
            },
        ).testWithInternalState(this) {
            runOnCreate()
            val link = invited(testEventId(other))
            containerHost.onInvite(link)
            expectShown(joined(SyncHealth.Loading, PendingSwitch(other, ready)))
            containerHost.onInvite(link).join()
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(1, loads)
    }

    /**
     * A **different** link still supersedes — the duplicate rung keys on the event, not on "some link
     * already arrived", so switching from one invite to another remains possible without dismissing.
     */
    @Test
    fun `a different link supersedes the pending join`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val third = "33333333-3333-4333-8333-333333333333"
        val ready = phaseAt(JoinPhase.Detailed.Step.Ready, "New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG),
            loadJoinDetails = { found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            expectShown(joined(SyncHealth.Loading, PendingSwitch(other, ready)))
            containerHost.onInvite(invited(testEventId(third), null))
            // The synchronous fake resolves within the intent, so the Loading frame collapses into Ready.
            expectShown(joined(SyncHealth.Loading, PendingSwitch(third, ready)))
            cancelAndIgnoreRemainingItems()
        }
    }

    /**
     * The same link after the member dismissed the surface is a fresh delivery — the boundary is what the
     * member is currently deciding, not a timer and not "this link was seen once".
     */
    @Test
    fun `the same link after a dismissal is acted on again`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        var loads = 0
        val ready = phaseAt(JoinPhase.Detailed.Step.Ready, "New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG),
            loadJoinDetails = {
                loads++
                found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
            },
        ).testWithInternalState(this) {
            runOnCreate()
            val link = invited(testEventId(other))
            containerHost.onInvite(link)
            expectShown(joined(SyncHealth.Loading, PendingSwitch(other, ready)))
            containerHost.onCancelSwitch().join()
            containerHost.onInvite(link).join()
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(2, loads)
    }

    /**
     * The switch's confirm runs the **leave and nothing else** (capability `join-event`). It commits no
     * join: once the leave clears the config, the surviving pending join reduces — through the reduction's
     * config-absent rung — to the regular full-screen join surface, where the member makes the choices the
     * old compact dialog made for them.
     */
    @Test
    fun `confirming a switch leaves and opens the regular join surface`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val configFake = FakeConfig(SAMPLE_CONFIG)
        val order = mutableListOf<String>()
        val ready = phaseAt(JoinPhase.Detailed.Step.Ready, "New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = configFake,
            loadJoinDetails = { found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { join ->
                order += "join"
                configFake.save(
                    TestMembership(
                        join.event.id,
                        join.event.name.text,
                        CUTOFF,
                        maxPhotoDate = CEILING,
                        endsAt = FAR_END,
                        deletesAt = FAR_DELETION,
                    ),
                )
                JoinCommit.Committed
            },
            leave = {
                order += "leave"
                configFake.clear()
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            expectShown(joined(SyncHealth.Loading, PendingSwitch(other, ready)))
            containerHost.onConfirmSwitch()
            // The leave alone: config gone, the SAME pending join now full-screen for the new event.
            assertJoining(awaitShown(), other, ready)
            cancelAndIgnoreRemainingItems()
        }
        // The leave ran; no join was committed by the confirm — that is the member's next act.
        assertEquals(listOf("leave"), order)
        assertEquals(null, configFake.config.value.held)
    }

    /**
     * The member's choices now cross from the join surface a switch reveals — the whole point of the
     * change. The old compact dialog could only ever produce `Direction.Both` with the album off.
     */
    @Test
    fun `a switch joins with the member’s chosen direction and album`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val configFake = FakeConfig(SAMPLE_CONFIG)
        var joinedDirection: Direction? = null
        var joinedAlbum: AlbumChoice? = null
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = configFake,
            loadJoinDetails = { found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { join ->
                joinedDirection = join.direction
                joinedAlbum = join.album
                configFake.save(
                    TestMembership(
                        join.event.id,
                        join.event.name.text,
                        CUTOFF,
                        maxPhotoDate = CEILING,
                        endsAt = FAR_END,
                        deletesAt = FAR_DELETION,
                    ),
                )
                JoinCommit.Committed
            },
            leave = { configFake.clear() },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            skipItems(1)
            containerHost.onConfirmSwitch()
            skipItems(1)
            // On the join surface the leave revealed: receive-only, album on — unreachable before.
            containerHost.confirmJoinAs(Direction.DownloadOnly, saveToAlbum = true)
            expectShown(
                joined(
                    SyncHealth.Loading,
                    config = SAMPLE_CONFIG.copy(eventId = testEventId(other), name = "New Event"),
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(Direction.DownloadOnly, joinedDirection)
        assertEquals(AlbumChoice.SaveToAlbum, joinedAlbum)
    }

    /**
     * `LeaveEvent` is best-effort: a failing `ConfigStore.clear()` is logged and swallowed. A failed clear
     * leaves the confirmation exactly as it was, so the member can simply confirm again.
     */
    @Test
    fun `a switch whose config clear fails keeps the confirmation presented`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val ready = phaseAt(JoinPhase.Detailed.Step.Ready, "New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT)
        var commits = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG),
            loadJoinDetails = { found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { _ ->
                commits++
                JoinCommit.Committed
            },
            leave = { /* the clear failed: config stays present, as LeaveEvent's swallow leaves it */ },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            expectShown(joined(SyncHealth.Loading, PendingSwitch(other, ready)))
            containerHost.onConfirmSwitch()
            // Unchanged: still the joined layer with the same confirmation, ready to confirm again.
            expectNoItems()
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, commits)
    }

    /** Cancelling on the surface the leave revealed ends with no event — the create layer. */
    @Test
    fun `cancelling after a switch’s leave lands on the create layer`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val configFake = FakeConfig(SAMPLE_CONFIG)
        var commits = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = configFake,
            loadJoinDetails = { found("New Event", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { _ ->
                commits++
                JoinCommit.Committed
            },
            leave = { configFake.clear() },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            skipItems(1)
            containerHost.onConfirmSwitch()
            skipItems(1)
            containerHost.onCancelJoin()
            expectShown(shownAs(createLayerAt(fixedCutoffFormatter())))
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, commits)
        assertEquals(null, configFake.config.value.held)
    }

    @Test
    fun `the interactive gate logs a failed details load - the dialog is invisible headlessly`() = runTest {
        // A `SNAPSYNC_EVENT_LINK` without `autoJoin=true` opens the interactive gate; a 404 there
        // parks on the NotFound dialog, which a headless run cannot see. The log line is the run's
        // only abort signal (found missing by device Session C: only the HTTP `→ 404` line appeared).
        val log = TestLog()
        val containerHost = testHost(
            testQueries(
                FakeSharingProgress(SharingProgressRead.NotYetRead),
                FakePermissionSource(PhotoGrant.FULL).permission,
                FakeConfig(null).config,
                eventKey = FakeConfig(null).keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            joinDetails = joinDetails { JoinDetails.NotFound },
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            commands = TestCommands().door,
            reduction = Dispatchers.Default,
        )
        containerHost.testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            val line = withTimeout(LIVENESS_TIMEOUT) {
                while (log.lines.none { it.event == "details load did not succeed" }) delay(10)
                log.lines.first { it.event == "details load did not succeed" }
            }
            assertEquals(testEventId(EVENT_ID), line.fields.first { it.name == "eventId" }.value)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the chosen participation direction crosses to commit on confirm`() = runTest {
        val configFake = FakeConfig(null)
        var committedDirection: Direction? = null
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = configFake,
            loadJoinDetails = { found("Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { join ->
                committedDirection = join.direction
                configFake.save(
                    TestMembership(
                        join.event.id,
                        join.event.name.text,
                        CUTOFF,
                        maxPhotoDate = CEILING,
                        direction = join.direction,
                        endsAt = FAR_END,
                        deletesAt = FAR_DELETION,
                    ),
                )
                JoinCommit.Committed
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            containerHost.confirmJoinAs(Direction.DownloadOnly)
            expectShown(joined(SyncHealth.Loading, config = downloadOnly))
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(Direction.DownloadOnly, committedDirection)
        assertEquals(Direction.DownloadOnly, configFake.config.value.held?.share?.direction)
    }

    @Test
    fun `an invalid deeplink flashes the self-clearing transient error and changes nothing`() = runTest {
        // The set-then-clear choreography is presentation-owned (migration finale, step-12 D6): the
        // shell renders `transientError` verbatim and decides nothing.
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        val permission = FakePermissionSource(PhotoGrant.FULL)
        val h = host(
            source,
            backgroundScope,
            StandardTestDispatcher(testScheduler),
            permission,
            configFake = FakeConfig(null),
        )
        // Driven through the orbit-test fixture so the intent event loop runs on THIS test's
        // virtual scheduler (its dispatcherOverride) — Orbit's public SettingsBuilder cannot pin
        // it, and calling the intent on the bare container WAS the twice-measured ios-test flake
        // (when commonTest still ran on the simulator):
        // the default event loop is Dispatchers.Default, so while this test sat suspended in
        // `join()`, runTest's clock could auto-advance THROUGH the self-clear delay before the
        // first assert observed the set (set-then-clear conflated on a real thread's schedule).
        h.testWithInternalState(this) {
            // The reduction has to be collecting for the transient error to reach the state: it is an
            // INPUT to `reduceFrom` now, not a sibling read-model the shell polled.
            runOnCreate()
            containerHost.onInvite(InviteLinkVerdict.NotAnInvite).join()
            runCurrent()
            assertEquals(
                ScreenMessage.INVALID_LINK,
                (containerHost.screen.value.layer as Layer.CreateEvent).passing,
            )
            // …and it self-clears a few seconds after it last appeared — the delay runs on this
            // test's virtual clock (the host scope is backgroundScope).
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(null, (containerHost.screen.value.layer as Layer.CreateEvent).passing)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `intents pass through to the requester`() = runTest {
        val permission = FakePermissionSource(PhotoGrant.UNDECIDED)
        val requester = SpyRequester()
        host(FakeSharingProgress(), backgroundScope, permission = permission, requester = requester)
            .testWithInternalState(this) {
                containerHost.onIntent(UiIntent.RequestPermission)
                containerHost.onIntent(UiIntent.OpenSettings)
            }
        advanceUntilIdle()

        assertEquals(1, requester.requests)
        assertEquals(1, requester.settingsOpens)
    }

    @Test
    fun `onLeaveEvent invokes the injected leave action`() = runTest {
        var leaves = 0
        val configFake = FakeConfig()
        val containerHost = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource().permission,
                configFake.config,
                eventKey = configFake.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            commands = TestCommands(leave = { leaves++ }).door,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        containerHost.testWithInternalState(this) {
            containerHost.onLeaveEvent()
        }
        advanceUntilIdle()

        assertEquals(1, leaves)
    }

    @Test
    fun `onLeaveEvent with the default no-op leave is inert`() = runTest {
        host(FakeSharingProgress(), backgroundScope).testWithInternalState(this) {
            containerHost.onLeaveEvent()
        }
        advanceUntilIdle()
    }

    @Test
    fun `invite url derives from config and round-trips to the same event`() = runTest {
        val configFake = FakeConfig(SAMPLE_CONFIG)
        val host = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource().permission,
                configFake.config,
                eventKey = configFake.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        val invite = (host.screen.value.layer as Layer.Joined).inviteUrl!!
        assertEquals(shownInvite(testEventId(EVENT_ID)), invite)
    }

    @Test
    fun `no configured event means no joined state to carry an invite url`() = runTest {
        val configFake = FakeConfig(null)
        val host = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource().permission,
                configFake.config,
                eventKey = configFake.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        // The invite URL has no home outside the joined state now, so "no event" IS "no invite URL":
        // there is no state that could carry one, rather than a state carrying a null (capability
        // `manage-membership`).
        assertTrue(host.screen.value.layer !is Layer.Joined)
    }

    @Test
    fun `a rejected link while joined is told to the member rather than swallowed`() = runTest {
        // `onOpenUrl` decodes every delivered link, whatever layer is showing — so a member who scans a
        // bad QR while already joined used to get nothing: the message was set and the joined layer had
        // nowhere to render it. "Nothing happened" and "that code wasn't valid" are different answers.
        val h = host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            StandardTestDispatcher(testScheduler),
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(SAMPLE_CONFIG),
        )
        h.testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(InviteLinkVerdict.NotAnInvite).join()
            runCurrent()
            assertEquals(
                ScreenMessage.INVALID_LINK,
                (containerHost.screen.value.layer as Layer.Joined).notice,
            )
            // …and it self-clears on the same window the create layer's does — one choreography, both layers.
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(null, (containerHost.screen.value.layer as Layer.Joined).notice)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the joined state carries the persisted config the name comes from`() = runTest {
        val configFake = FakeConfig(SAMPLE_CONFIG)
        val host = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource().permission,
                configFake.config,
                eventKey = configFake.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        // One name, one source: the heading, the rename prefill and the reconfigure header all read
        // this membership, so there is no second event-name value to drift from it.
        assertEquals("Anna's Birthday", (host.screen.value.layer as Layer.Joined).membership.name)
    }

    @Test
    fun `onShareInvite hands the invite url and the event's name to the injected share`() = runTest {
        val shared = mutableListOf<Pair<String, String>>()
        val configFake = FakeConfig(SAMPLE_CONFIG)
        val containerHost = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource().permission,
                configFake.config,
                eventKey = configFake.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            commands = TestCommands(share = { url, title -> shared += url to title }).door,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        containerHost.testWithInternalState(this) {
            containerHost.onShareInvite()
        }
        advanceUntilIdle()

        assertEquals(
            listOf(inviteText(testEventId(EVENT_ID)).raw to SAMPLE_CONFIG.name),
            shared,
        )
    }

    @Test
    fun `onShareInvite with no configured event does not share`() = runTest {
        val shared = mutableListOf<Pair<String, String>>()
        val configFake = FakeConfig(null)
        val containerHost = testHost(
            testQueries(
                FakeSharingProgress(),
                FakePermissionSource().permission,
                configFake.config,
                eventKey = configFake.keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            commands = TestCommands(share = { url, title -> shared += url to title }).door,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        )
        containerHost.testWithInternalState(this) {
            containerHost.onShareInvite()
        }
        advanceUntilIdle()

        assertTrue(shared.isEmpty())
    }

    @Test
    fun `onShareInvite with the default no-op share is inert`() = runTest {
        host(FakeSharingProgress(), backgroundScope).testWithInternalState(this) {
            containerHost.onShareInvite()
        }
        advanceUntilIdle()
    }

    @Test
    fun `observing NOT_DETERMINED never auto-requests`() = runTest {
        val permission = FakePermissionSource(PhotoGrant.UNDECIDED)
        val requester = SpyRequester()
        host(FakeSharingProgress(), backgroundScope, permission = permission, requester = requester)
            .testWithInternalState(this) {
                runOnCreate()
                cancelAndIgnoreRemainingItems()
            }
        advanceUntilIdle()

        assertEquals(0, requester.requests)
    }

    // ---- photo access asked on Join (capability `join-event`, `photo-access`) --------------------------

    @Test
    fun `a first join with permission never asked says the confirm will ask and asks nothing yet`() = runTest {
        val requester = SpyRequester()
        firstJoinGate(PhotoGrant.UNDECIDED, requester).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            val state = awaitShown()
            assertJoining(
                state,
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            assertTrue(state.asksAccessOnJoin(), "a never-asked first join must say its confirm asks for access")
            cancelAndIgnoreRemainingItems()
        }
        // Deliberate-tap only: rendering the join surface must not have raised the system dialog.
        assertEquals(0, requester.requests)
    }

    @Test
    fun `confirming a never-asked join raises the dialog and joins`() = runTest {
        val requester = SpyRequester()
        var commits = 0
        firstJoinGate(
            PhotoGrant.UNDECIDED,
            requester,
            commitJoin = { _ ->
                commits++
                JoinCommit.Failed(FailureCause.OnDevice)
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            skipItems(1)
            containerHost.onConfirmJoin()
            do { val s = awaitShown() } while (s.joinStep() != JoinPhase.Detailed.Step.CommitFailed)
            cancelAndIgnoreRemainingItems()
        }
        // The join does not wait on the answer: one request, and the commit ran.
        assertEquals(1, requester.requests)
        assertEquals(1, commits)
    }

    @Test
    fun `a granted user joins without a request`() = runTest { answeredJoin(PhotoGrant.FULL) }

    @Test
    fun `a limited user joins without a request`() = runTest { answeredJoin(PhotoGrant.LIMITED) }

    /** From DENIED a request is a silent no-op, so announcing a dialog there would be false. */
    @Test
    fun `a refused user joins without a request`() = runTest { answeredJoin(PhotoGrant.REFUSED) }

    private suspend fun TestScope.answeredJoin(answered: PhotoGrant) {
        val requester = SpyRequester()
        var commits = 0
        firstJoinGate(
            answered,
            requester,
            commitJoin = { _ ->
                commits++
                JoinCommit.Failed(FailureCause.OnDevice)
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            val state = awaitShown()
            assertJoining(
                state,
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            assertFalse(state.asksAccessOnJoin(), "$answered must not announce a dialog")
            // capability `join-event`, "Limited access is told what is shared": only a partial grant shares a
            // selection.
            assertEquals(
                answered == PhotoGrant.LIMITED,
                (state.layer as Layer.JoiningEvent).range?.sharesSelection,
                "$answered: what the surface says is shared",
            )
            containerHost.onConfirmJoin()
            do { val s = awaitShown() } while (s.joinStep() != JoinPhase.Detailed.Step.CommitFailed)
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, requester.requests, "$answered must join without a request")
        assertEquals(1, commits, "$answered must still join")
    }

    /**
     * While the switch confirmation is up the previous event is still configured, so the rule does not
     * speak for the new join yet — nothing is announced and nothing is asked.
     */
    @Test
    fun `a switch asks nothing before its leave`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val requester = SpyRequester()
        firstJoinGate(
            PhotoGrant.UNDECIDED,
            requester,
            configFake = FakeConfig(SAMPLE_CONFIG),
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            expectShown(
                joined(
                    SyncHealth.NeedsAccess(canAsk = true),
                    PendingSwitch(
                        other,
                        phaseAt(
                            JoinPhase.Detailed.Step.Ready,
                            "My Party",
                            EventStart(timestamp("2026-07-06T00:00:00Z")),
                            ENDS_AT,
                            DELETES_AT,
                        ),
                    ),
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, requester.requests)
    }

    /**
     * Once the leave clears the config, the join surface for the new event announces the dialog exactly as
     * a first joiner's would — read live, from the details the confirmation already loaded.
     */
    @Test
    fun `a switch announces the dialog after its leave when permission was never asked`() = runTest {
        val other = "22222222-2222-4222-8222-222222222222"
        val requester = SpyRequester()
        val configFake = FakeConfig(SAMPLE_CONFIG)
        var loads = 0
        firstJoinGate(
            PhotoGrant.UNDECIDED,
            requester,
            configFake = configFake,
            onLoad = { loads++ },
            leave = { configFake.clear() },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(other), null))
            skipItems(1)
            containerHost.onConfirmSwitch()
            val state = awaitShown()
            assertJoining(
                state,
                other,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            assertTrue(state.asksAccessOnJoin())
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, requester.requests)
        // One fetch total — the join surface re-uses the details, it does not re-load them.
        assertEquals(1, loads)
    }

    @Test
    fun `cancelling a never-asked join asks nothing and enrolls nothing and saves no config`() = runTest {
        val requester = SpyRequester()
        val configFake = FakeConfig(null)
        var commits = 0
        firstJoinGate(
            PhotoGrant.UNDECIDED,
            requester,
            configFake = configFake,
            commitJoin = { _ ->
                commits++
                JoinCommit.Committed
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            skipItems(1)
            containerHost.onCancelJoin()
            expectShown(shownAs(createLayerAt(fixedCutoffFormatter())))
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, requester.requests)
        assertEquals(0, commits, "cancelling must not commit a join")
        assertEquals(null, configFake.config.value.held, "cancelling must not save a config")
    }

    @Test
    fun `a device that cannot verify itself reports Unattested rather than a cheerful Syncing`() = runTest {
        // Without this, a device whose token died shows "Syncing…" forever while every upload 401s. The
        // engine retries and loses nothing — but nothing ever arrives either, and nothing says so.
        val source = FakeSharingProgress()
        val attested = MutableStateFlow(verified(attested = true))
        host(source, backgroundScope, verification = testVerification(attested)).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(pending = 5, completed = 0, total = 5)
            expectShown(syncing(up = Arrow.PULSING, counts = counts(0 to 5)))

            attested.value = verified(attested = false) // a renewal was attempted while the app was open — and it failed

            expectShown(joined(SyncHealth.Unattested()))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `it clears itself the moment the device can verify again`() = runTest {
        // This is why a user should essentially never see it: opening the app IS a wake, and every wake
        // renews. The state exists to catch the case where that renewal keeps failing.
        val source = FakeSharingProgress()
        val attested = MutableStateFlow(verified(attested = false))
        host(source, backgroundScope, verification = testVerification(attested)).testWithInternalState(this) {
            // The initial state is already Unattested (asserted by the test above), so nothing is emitted
            // until the flag flips — Orbit only re-emits on a CHANGE.
            runOnCreate()
            source.progress = snapshot(pending = 5, completed = 0, total = 5)

            attested.value = verified(attested = true) // the next wake renewed successfully

            expectShown(syncing(up = Arrow.PULSING, counts = counts(0 to 5)))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `missing permission outranks a missing token`() = runTest {
        // Without library access there is nothing to upload, so an unusable token is not yet the user's
        // problem — and two attention states at once would just be confusing.
        val source = FakeSharingProgress()
        val permission = FakePermissionSource(PhotoGrant.FULL)
        host(
            source,
            backgroundScope,
            permission = permission,
            verification = testVerification(MutableStateFlow(verified(attested = false))),
        )
            .testWithInternalState(this) {
                // Starts Unattested (no token, granted permission); revoking access must OUTRANK it.
                runOnCreate()
                source.progress = snapshot(pending = 5, completed = 0, total = 5)

                permission.permission.value = PhotoGrant.REFUSED

                expectShown(needsAccess(PhotoGrant.REFUSED))
                cancelAndIgnoreRemainingItems()
            }
    }
}

/**
 * The join gate's own half of the container's behaviour (capability `join-event`), split out because
 * [StatusContainerHostTest] outgrew its size ceiling. Same file, so both classes keep the file-private
 * fixtures — the split is by SUBJECT (what a scanned link does) rather than by an arbitrary line count.
 */
class StatusContainerHostJoinGateTest {

    @Test
    fun `a confirm with both switches off joins nothing`() = runTest {
        var commits = 0
        firstJoinGate(
            PhotoGrant.FULL,
            SpyRequester(),
            commitJoin = { _ ->
                commits++
                JoinCommit.Failed(FailureCause.OnDevice)
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            skipItems(1)
            containerHost.onIntent(UiIntent.ShareOn(SwitchTo.OFF))
            containerHost.onIntent(UiIntent.ReceiveOn(SwitchTo.OFF))
            containerHost.onConfirmJoin()
            // A later intent lands only after the confirm ran (intents run in order), so this proves it did nothing.
            containerHost.onIntent(UiIntent.ShareOn(SwitchTo.ON))
            do { val s = awaitShown() } while ((s.layer as? Layer.JoiningEvent)?.range?.shareOn != true)
            cancelAndIgnoreRemainingItems()
        }
        // A join always carries a direction (capability `join-event`): Neither is never committed.
        assertEquals(0, commits)
    }

    @Test
    fun `an invalid deeplink over an open join surface shows its notice there and leaves the join untouched`() = runTest {
        // Capability `join-event`: the message shows on WHATEVER screen the user is on — the open join
        // screen included — and a damaged link changes nothing, so the pending join stays exactly as it was.
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = {
                found(
                    "Anna's Birthday",
                    EventStart(timestamp("2026-07-04T18:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                )
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(
                invited(testEventId(EVENT_ID), null),
            ).join()
            runCurrent()
            val ready =
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "Anna's Birthday",
                    EventStart(timestamp("2026-07-04T18:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                )
            assertJoining(containerHost.screen.value, EVENT_ID, ready)

            containerHost.onInvite(InviteLinkVerdict.NotAnInvite).join()
            runCurrent()
            val flashed = containerHost.screen.value
            assertJoining(flashed, EVENT_ID, ready)
            assertEquals(ScreenMessage.INVALID_LINK, (flashed.layer as Layer.JoiningEvent).notice)

            advanceTimeBy(5_000)
            runCurrent()
            val cleared = containerHost.screen.value
            assertJoining(cleared, EVENT_ID, ready)
            assertEquals(null, (cleared.layer as Layer.JoiningEvent).notice)
            cancelAndIgnoreRemainingItems()
        }
    }

    // ── the gate never rests in a phase with no action (spec `join-event`) ───────────────────────

    /**
     * `Loading` and `Committing` pin NO action — `JoiningEventScreen`: "In-flight phases offer no actions"
     * — so a failed join that parked the gate on one would be a dead-end the member cannot leave without
     * force-quitting. These two pin where a failed join lands.
     *
     * Which phase a failed commit lands on turns on whether the membership was PERSISTED: a join cut short after its
     * membership was written is answered `Failed`, and the steps after the write are follow-up the next foreground
     * repeats.
     *
     * The gate is driven to `Ready` via `expectState` (which waits for it) and the settled state is read
     * afterwards, rather than expecting each emission: the injected seams here do not suspend, so the
     * `Loading` and `Committing` frames conflate away.
     */
    @Test
    fun `a commit that throws after the membership was persisted lands on the joined screen`() = runTest {
        val configFake = FakeConfig(null)
        firstJoinGate(
            PhotoGrant.FULL,
            SpyRequester(),
            configFake = configFake,
            // A join whose work ends early once the membership is persisted: the core answers it `Failed`.
            commitJoin = { _ ->
                configFake.save(SAMPLE_CONFIG)
                throw IllegalStateException("provision blew up after saveConfig")
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            containerHost.confirmJoinAs()
            // The pending join is discarded, so the persisted config alone decides the state: the joined
            // layer, with no overlay and no spinner. `Committing` conflates away — nothing here suspends.
            expectShown(joinedLoading)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a commit that throws before the membership was persisted stays retryable`() = runTest {
        firstJoinGate(
            PhotoGrant.FULL,
            SpyRequester(),
            configFake = FakeConfig(null),
            commitJoin = { _ -> throw IllegalStateException("enroll blew up") },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.Ready,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            containerHost.confirmJoinAs()
            // The retryable phase, not a parked `Committing` spinner with no button on it.
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.CommitFailed,
                    "My Party",
                    EventStart(timestamp("2026-07-06T00:00:00Z")),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    // ── container liveness (spec `sync-status`) ───────────────────────────────────────────

    /**
     * The pin behind "A failing command never disables the status container", and the reason the
     * container configures an Orbit `exceptionHandler` at all.
     *
     * Orbit runs each intent as `runCatching { … }.exceptionOrNull()?.let { handler?.handleException(…)
     * ?: throw it }`. With **no** handler it re-throws, which cancels `RealContainer.intentJob` — a plain
     * `Job(parent)`, not a `SupervisorJob` — and from then on every `orbit()` call is a child of a
     * cancelled job and silently never runs. Every user tap crosses this one container, so the screen
     * would keep rendering its last state, look alive, and answer nothing for the rest of the process.
     *
     * ⚠️ It deliberately does **not** use `orbit-test`'s `test()` harness, which every other test here
     * uses. Measured while writing this: the harness substitutes an exception handler of its own when the
     * container carries none, so under it a later intent runs whether or not production configures one —
     * i.e. the harness MASKS exactly the defect this pins, and a `test()`-based version passes on the
     * container it is meant to be guarding. So this drives the real container on a real scope with real
     * dispatchers, and awaits real signals rather than the test scheduler.
     *
     * This is an **upstream-behaviour pin**: remove the `buildSettings` block and it fails, and an Orbit
     * upgrade that changes the semantics fails the build rather than quietly restoring the dead container.
     */
    @Test
    fun `a throwing command neither stops later commands nor kills the scope`() = runTest {
        withContext(Dispatchers.Default) {
            val boom = IllegalStateException("boom")
            val log = TestLog()
            val laterCommandRan = CompletableDeferred<Unit>()
            // The container's own scope, shaped like the composition's: supervised, off the test scheduler.
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val host = TestCommands(
                    leave = { throw boom },
                    requestAccess = { laterCommandRan.complete(Unit) },
                ).let { commands ->
                    testHost(
                        testQueries(
                            FakeSharingProgress(),
                            FakePermissionSource().permission,
                            FakeConfig().config,
                            eventKey = FakeConfig().keys,
                            requests = commands.requests.flows,
                            network = AlwaysOnline,
                            mobileData = AlwaysAllowed,
                        ),
                        scope,
                        commands = commands.door,
                        cutoffFormatter = fixedCutoffFormatter(),
                        joinDetails = unanswered,
                        shareableCount = noQueries,
                        reduction = Dispatchers.Default,
                    )
                }

                host.onLeaveEvent()
                // Let the failure LAND before issuing the next command. Queuing both first would prove
                // nothing: an intent's `Job` is created when `orbit()` is called, so a pair dispatched
                // together survives a cancellation arriving afterwards. The regression only shows up when
                // the later command is issued after the earlier one has already thrown.
                val throwable = withTimeout(LIVENESS_TIMEOUT) { log.awaitError() }.cause
                assertEquals(boom, throwable, "the throwable must be reported, not swallowed")

                host.onIntent(UiIntent.RequestPermission)
                withTimeout(LIVENESS_TIMEOUT) { laterCommandRan.await() }

                assertTrue(scope.isActive, "the composition scope must survive")
            } finally {
                scope.cancel()
            }
        }
    }
}

/**
 * A loaded join phase at [step], as the screen shows it: the event's name, and which step is showing. The facts behind
 * it are the loader's ([startsAt], [endsAt], [deletesAt]), which the screen does not show.
 */
@Suppress("UNUSED_PARAMETER")
private fun phaseAt(
    step: JoinPhase.Detailed.Step,
    name: String,
    startsAt: EventStart,
    endsAt: EventEnd,
    deletesAt: DeletesAt,
) = JoinPhase.Detailed(name, step)

/**
 * The join gate against an event that has CLOSED (capability `join-event`, "A closed or finished event cannot be
 * joined") — its own class beside [StatusContainerHostTest], sharing this file's fixtures, because that class is at its
 * size ceiling.
 */
class ClosedEventJoinTest {

    @Test
    fun `an event whose photos are deleted is refused at load with no commit`() = runTest {
        var commits = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = {
                found(
                    "Anna's Birthday",
                    EventStart(CUTOFF.at),
                    ENDS_AT,
                    DELETES_AT,
                    photos = EventPhotos.DELETED,
                )
            },
            commitJoin = { _ ->
                commits++
                JoinCommit.Committed
            },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(awaitShown(), EVENT_ID, JoinPhase.Closed)
            containerHost.confirmJoinAs() // inert when not Ready
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(0, commits)
    }

    @Test
    fun `an event that closes before the confirm lands on the closed phase`() = runTest {
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = { found("Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { _ -> JoinCommit.EventOver },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            containerHost.confirmJoinAs()
            assertJoining(awaitShown(), EVENT_ID, JoinPhase.Closed)
            cancelAndIgnoreRemainingItems()
        }
    }
}

/**
 * What the joined layer says beside its health (capability `sync-status`): the dates line's timing and the
 * counts line. Its own class so the health tests above stay within the tests tier's size ceiling.
 */
class StatusContainerHostJoinedFactsTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the dates line counts down on the minute tick and settles on ended`() = runTest {
        // The dates line (capability `sync-status`) moves with the wall clock alone: no source changes here,
        // and the countdown still steps from hours to minutes to ended.
        val clock = MovableClock(NOW_CUTOFF.at)
        val running = SAMPLE_CONFIG.copy(endsAt = EventEnd(timestamp("2026-07-09T14:00:00Z")))
        val host = testHost(
            testQueries(
                FakeSharingProgress(snapshot(completed = 3, total = 3)),
                FakePermissionSource(PhotoGrant.FULL).permission,
                FakeConfig(running).config,
                eventKey = FakeConfig(running).keys,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = movableCutoffFormatter(clock),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = StandardTestDispatcher(testScheduler),
        )
        fun settled(timing: EventTiming) =
            joined(SyncHealth.InSync, config = running, counts = counts(3 to 3), timing = timing)
        host.testWithInternalState(this) {
            runOnCreate()
            assertEquals(settled(EventTiming.Running(TimeLeft.Hours(2))), containerHost.screen.value)

            clock.instant = Instant.parse("2026-07-09T13:30:00Z")
            advanceTimeBy(61_000)
            assertEquals(settled(EventTiming.Running(TimeLeft.Minutes(30))), containerHost.screen.value)

            clock.instant = Instant.parse("2026-07-09T14:00:05Z")
            advanceTimeBy(61_000)
            assertEquals(settled(EventTiming.Ended), containerHost.screen.value)

            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the counts line carries both directions while syncing`() = runTest {
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        testHost(
            testQueries(
                source,
                FakePermissionSource(PhotoGrant.FULL).permission,
                FakeConfig().config,
                eventKey = FakeConfig().keys,
                download = MutableStateFlow(DownloadProgress(40, 52, inFlight = 1)),
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            backgroundScope,
            cutoffFormatter = fixedCutoffFormatter(),
            shareableCount = noQueries,
            commands = TestCommands().door,
            joinDetails = unanswered,
            reduction = Dispatchers.Default,
        ).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(completed = 12, total = 15)
            expectShown(
                syncing(
                    up = Arrow.STATIC,
                    down = Arrow.PULSING,
                    counts = counts(12 to 15, received = 40 to 52),
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
    }
}

/**
 * A phone the service refuses as not genuine, as each surface tells it (capabilities `privacy-security`,
 * `create-event`,
 * `join-event`, `sync-status`): its own class beside [StatusContainerHostTest], over the same file-private helpers.
 */
class StatusContainerHostRefusalTest {

    // The create layer, as in [StatusContainerHostTest]: config absent, reduced from the creation status.
    private fun createHost(
        creation: RequestStatus<CreationAnswer>,
        permission: FakePermissionSource = FakePermissionSource(PhotoGrant.FULL),
        creator: SpyCreator = SpyCreator(),
        scope: CoroutineScope,
        foreground: MutableStateFlow<ForegroundReturn> = MutableStateFlow(ForegroundReturn.NONE),
        verification: MutableStateFlow<AttestationState> = MutableStateFlow(verified()),
    ): StatusContainerHost {
        val config = FakeConfig(null)
        val created = MutableStateFlow(creation)
        return TestCommands(
            create = { request ->
                creator.create(request)
                // Answered on the status the screen reads, as the live door's work answers it.
                created.value = RequestStatus.Done(request.id, CreationAnswer.Failed(ServiceFault.UNREACHABLE))
                null
            },
        ).let { commands ->
            testHost(
                testQueries(
                    FakeSharingProgress(),
                    permission.permission,
                    config.config,
                    eventKey = config.keys,
                    creation = created,
                    foreground = foreground,
                    verification = testVerification(verification),
                    requests = commands.requests.flows,
                    network = AlwaysOnline,
                    mobileData = AlwaysAllowed,
                ),
                scope,
                commands = commands.door,
                cutoffFormatter = fixedCutoffFormatter(),
                shareableCount = noQueries,
                joinDetails = unanswered,
                reduction = Dispatchers.Default,
            )
        }
    }

    // ---- a refused phone (capability `create-event`, "The front screen tells a refused phone before it tries") ----

    @Test
    fun `a refused phone is told why on the front screen before it taps anything in place of the scan hint`() = runTest {
        for (reason in DeviceRefusal.entries) {
            val host =
                createHost(Creating.Idle, scope = backgroundScope, verification = MutableStateFlow(refused(reason)))
            val told = createLayerAt(fixedCutoffFormatter(), error = reason.message)
            assertEquals(shownAs(told), host.screen.value)
        }
    }

    @Test
    fun `a refusal the service stops making leaves the scan hint`() = runTest {
        val phone = MutableStateFlow(refused(DeviceRefusal.DEVICE_UNVERIFIABLE))
        createHost(Creating.Idle, scope = backgroundScope, verification = phone).testWithInternalState(this) {
            runOnCreate()
            phone.value = verified()
            expectShown(shownAs(createLayerAt(fixedCutoffFormatter(), error = null)))
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a create refused for this phone says why - and without a verdict that the server could not be reached`() = runTest {
        val unverified = Creating.answered(CreationAnswer.Unverified)
        val told =
            createHost(
                unverified,
                scope = backgroundScope,
                verification = MutableStateFlow(refused(DeviceRefusal.APP_NOT_GENUINE)),
            )
        assertEquals(
            shownAs(createLayerAt(fixedCutoffFormatter(), error = ScreenMessage.APP_NOT_GENUINE)),
            told.screen.value,
        )
        val noVerdict = createHost(unverified, scope = backgroundScope)
        assertEquals(
            shownAs(createLayerAt(fixedCutoffFormatter(), error = ScreenMessage.CREATE_FAILED)),
            noVerdict.screen.value,
        )
    }

    @Test
    fun `a join refused for this phone says why and keeps the retry`() = runTest {
        // Capability `join-event`, "A refused phone is told why it cannot join".
        var joins = 0
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = { found("Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            // Refused, then — the service having stopped refusing — accepted on the Retry.
            commitJoin = { _ -> if (joins++ == 0) JoinCommit.Unverified else JoinCommit.Committed },
            verification = testVerification(MutableStateFlow(refused(DeviceRefusal.DEVICE_MODIFIED))),
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            containerHost.confirmJoinAs()
            val refused = phaseAt(
                JoinPhase.Detailed.Step.DeviceRefused,
                "Anna's Birthday",
                EventStart(CUTOFF.at),
                ENDS_AT,
                DELETES_AT,
            )
                .copy(refusal = ScreenMessage.DEVICE_MODIFIED)
            assertJoining(awaitShown(), EVENT_ID, refused)
            containerHost.onRetryJoin()
            // The Retry re-ran the join, and a committed join drops the pending surface (the config then joins).
            var next = awaitShown()
            while (next.layer is Layer.JoiningEvent) next = awaitShown()
            assertIs<Layer.CreateEvent>(next.layer)
            cancelAndIgnoreRemainingItems()
        }
        assertEquals(2, joins, "Retry re-runs the join, which tries to verify the phone again first")
    }

    @Test
    fun `a join refused for this phone with no verdict is the ordinary retryable failure`() = runTest {
        host(
            FakeSharingProgress(SharingProgressRead.NotYetRead),
            backgroundScope,
            permission = FakePermissionSource(PhotoGrant.FULL),
            configFake = FakeConfig(null),
            loadJoinDetails = { found("Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT) },
            commitJoin = { _ -> JoinCommit.Unverified },
        ).testWithInternalState(this) {
            runOnCreate()
            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(JoinPhase.Detailed.Step.Ready, "Anna's Birthday", EventStart(CUTOFF.at), ENDS_AT, DELETES_AT),
            )
            containerHost.confirmJoinAs()
            assertJoining(
                awaitShown(),
                EVENT_ID,
                phaseAt(
                    JoinPhase.Detailed.Step.CommitFailed,
                    "Anna's Birthday",
                    EventStart(CUTOFF.at),
                    ENDS_AT,
                    DELETES_AT,
                ),
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a joined phone the service refuses is told the cause on the cannot-verify line`() = runTest {
        // Capability `sync-status`: a definite refusal names its cause; the line without a verdict names none.
        val source = FakeSharingProgress(SharingProgressRead.NotYetRead)
        val attested = MutableStateFlow(verified(attested = true))
        host(
            source,
            backgroundScope,
            verification = testVerification(attested),
        ).testWithInternalState(this) {
            runOnCreate()
            source.progress = snapshot(pending = 5, completed = 0, total = 5)
            expectShown(syncing(up = Arrow.PULSING, counts = counts(0 to 5)))
            attested.value = verified(attested = false)
            expectShown(joined(SyncHealth.Unattested()))
            attested.value = refused(DeviceRefusal.DEVICE_MODIFIED, attested = false)
            expectShown(joined(SyncHealth.Unattested(RefusalCause.DEVICE_MODIFIED)))
            cancelAndIgnoreRemainingItems()
        }
    }
}
