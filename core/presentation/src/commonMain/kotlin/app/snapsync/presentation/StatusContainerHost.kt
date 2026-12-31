package app.snapsync.presentation

import app.snapsync.domain.event.Event
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventName
import app.snapsync.domain.event.EventNameVerdict
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.foreground.InFront
import app.snapsync.domain.invite.InviteLink
import app.snapsync.domain.invite.InviteLinkVerdict
import app.snapsync.domain.membership.RenameAnswer
import app.snapsync.domain.mobiledata.MobileDataChoice
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.domain.request.AppLinkRequest
import app.snapsync.domain.request.RenameRequest
import app.snapsync.domain.sharing.CaptureRange
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.domain.time.Timestamp
import app.snapsync.inbound.Log
import app.snapsync.presentation.JoinedLayer.shown
import app.snapsync.presentation.OverlayMask.maskedFor
import app.snapsync.presentation.RangeResolution.resolve
import app.snapsync.presentation.Reduction.reduceFrom
import app.snapsync.presentation.RenameRequests.answerTo
import app.snapsync.presentation.ScreenInputs.combineFlat
import app.snapsync.presentation.Switches.mobileData
import app.snapsync.query.RequestStatus
import app.snapsync.query.ScreenLookup
import app.snapsync.query.membership.JoinDetails
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.MobileDataState
import app.snapsync.ui.state.Overlays
import app.snapsync.ui.state.ShareCount
import app.snapsync.ui.state.UiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import org.orbitmvi.orbit.OrbitContainer
import org.orbitmvi.orbit.OrbitContainerHost
import org.orbitmvi.orbit.orbitContainer
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

class StatusContainerHost(
    // Everything this container reduces over (see [ScreenQueries]): values observed and folded into `UiState`, while
    // what the container INVOKES — its lookups and its commands — and the build's constants stay apart.
    queries: ScreenQueries,
    // The screen's lookups (`docs/patterns.md`, "Lookups"): reads this container asks and reduces on, each read on the
    // composition lane, never on the thread that asked. How many of the member's photos a range would share, `null`
    // when no count can be stated…
    private val shareableCount: ScreenLookup<CaptureRange, Int?>,
    // …and the join gate's read of an invite's event.
    private val joinDetails: ScreenLookup<InviteLink, JoinDetails>,
    // The user-tap **command door** (`docs/architecture.md`, "Commands cross one door"): every command an entry point,
    // fired and never awaited. Required: a host states every command it wires, so a forgotten one is a compile error
    // rather than an inert tap.
    //
    // NB the share-range rule is applied on the far side of the join command, by the join's use case — this container
    // passes the chosen range through raw, so no entry path can reach a membership by forgetting it here.
    private val commands: UserCommands,
    // The build's constants the screen states ([BuildFacts]).
    facts: BuildFacts,
    // Supplies "now" as a cutoff string and converts a local pick. Injected — with NO default: a default would have to
    // read the system clock here, which the through-ports law forbids. Production wires the `Clock` port (now, and the
    // zone read once); tests pass a fixed instant and zone.
    private val cutoffFormatter: CutoffFormatter,
    scope: CoroutineScope,
    // The lane presentation reduces on — the CPU lane (`docs/architecture.md`, "Concurrency and failure"): Orbit's
    // event
    // loop, kept off the composition lane so a blocked platform call there never freezes the screen. Named by the
    // composition, never left to Orbit's default, so a host that must see every task (the control channel's JVM host)
    // can hand its own.
    private val reduction: CoroutineDispatcher,
) : OrbitContainerHost<ScreenModel, ScreenModel, Nothing> {

    // The bundles are unpacked into the names the body already uses. Grouping happens at the boundary,
    // where a caller has to read it; inside, each source keeps the name that says what it is.
    private val syncSource = queries.sharing
    private val permission = queries.grant
    private val membership = queries.membership
    private val creationStatus = queries.creation
    private val invites = queries.invites
    private val downloadSource = queries.receiving
    private val attestation = queries.verification.attestation
    private val serviceFault = queries.verification.service

    // What the credential came to and the service's condition travel as one input, so the reduction below keeps its
    // arity.
    private val trust: Flow<Trust> = combine(attestation, serviceFault, ::Trust)

    /** The join in progress: the gate's own cell — set by an opened invite, cleared by a commit or a cancel. */
    private val pending = MutableStateFlow<PendingJoin?>(null)
    private val versionRefusal = queries.versionRefusal
    private val network = queries.network
    private val mobileDataQuery = queries.mobileData

    /** The choice the menu's switch shows: read as the screen is built, then moved only by a change's answer. */
    private val mobileData = MutableStateFlow(mobileDataQuery.current() == MobileDataChoice.ALLOWED)
    private val requests = queries.requests

    /** The ids of this screen's requests. */
    private val ids = RequestIds()
    private val renameFlow: StateFlow<RequestStatus<RenameAnswer>> = requests.rename
    private val store = facts.store
    private val reportDestination = facts.reportDestination
    private val build = facts.label
    private val albumContents = facts.albumContents
    private val foreground = queries.foreground
    private val inFront = queries.inFront
    private val keyPresence = queries.key.presence
    private val inviteRead = queries.key.invite
    private val log = Log("StatusContainerHost")

    /** Resolves a form against an event window, and seeds a fresh one ([RangeResolver]). */
    private val ranges = RangeResolver(cutoffFormatter, albumContents)

    // Declared here rather than beside their use because `container`'s initializer reduces over it:
    // a property initialized later is null at that moment.
    private val local = MutableStateFlow(
        Local(
            form = freshForm,
            create = CreateDraft.fresh(CreateDraftSession(), cutoffFormatter.nowToTheMinute()),
            // The key's presence as it stands, so the first state already says whether it is lost.
            keyPresence = keyPresence.value,
        ),
    )

    /**
     * What an intent's waits are timed by: the container's own scope — a lane, whose timers are the process's. Orbit runs
     * an intent on no lane, where a wait would run on the library's own timer.
     */
    private val clock: CoroutineContext = scope.coroutineContext.minusKey(Job)

    /** How the screen's parts run their work on this container: as intents, or as guarded ones. */
    private val runner = object : IntentRunner {
        override fun intent(block: suspend () -> Unit): Job = this@StatusContainerHost.intent { block() }

        override suspend fun pause(time: Duration) = withContext(clock) { delay(time) }

        override fun guarded(command: Guarded, block: suspend () -> Unit) = guardedIntent(command, block)

        override fun current(): ScreenModel = container.stateFlow.value
    }

    /** The screen's own cells, shared by its parts. */
    private val cells = ScreenCells(local, pending, ids, runner)

    /** The join gate ([JoinGate]): an opened invite, the event it names, a first join or a switch. */
    private val gate = JoinGate(
        cells,
        GateReads(membership, permission, keyPresence, attestation),
        ranges,
        commands,
        requests,
        joinDetails,
    )

    /** The event's settings, applied as they change ([SettingsChanges]). */
    internal val settings: SettingsChanges =
        SettingsChanges(cells, membership, commands, requests, cutoffFormatter, albumContents)

    /** Trying again to read the membership ([MembershipRetry]). */
    internal val retry: MembershipRetry = MembershipRetry(cells, commands, requests)

    /** The member's edits to the participation form ([FormEdits]). */
    internal val form: FormEdits = FormEdits(cells, membership, settings, ranges)

    /** The conversions from the domain into what the screen shows (see [Display]). */
    private val display = Display(cutoffFormatter, ContainerWindow())

    /** The create form's own taps ([CreateFlow]). */
    internal val create: CreateFlow = CreateFlow(cells, display, cutoffFormatter, commands, creationStatus, gate)

    /** The range calendars ([RangePicker]). */
    internal val picker: RangePicker = RangePicker(cells, display, cutoffFormatter, form)

    /** The three photo-access taps ([AccessAsks]). */
    internal val access: AccessAsks = AccessAsks(runner, commands)

    /** The one place a brief word shows, until it clears or is tapped ([NoticeSlot]). */
    private val notices = NoticeSlot(cells)

    /** A bug report and the word on what became of it ([ReportFlow]). */
    private val report = ReportFlow(cells, commands, requests, notices)

    /** A page opened outside the app, and the word when it did not open ([LinkFlow]). */
    private val links = LinkFlow(cells, commands, requests, notices, facts)

    /** What is drawn over — or instead of — the current layer ([SurfaceCommands]). */
    internal val surfaces: SurfaceCommands = SurfaceCommands(
        cells,
        commands,
        mobileDataQuery,
        mobileData,
        settings,
        notices,
        links,
    )

    /** Create a new event ([CreateFlow.onCreateEvent]). */
    internal fun onCreateEvent(
        name: String,
        startsAt: LocalDateTime,
        endsAt: LocalDateTime,
        openUntil: OpenUntil? = null,
    ) =
        create.onCreateEvent(name, startsAt, endsAt, openUntil)

    /** Send the diagnostic dump with the member's note, from the surface named [screen][ReportFlow.send]. */
    internal fun onSendDiagnostics(note: String, screen: String) = report.send(note, screen)

    /** The non-idempotent commands claimed while their intent runs — see [guardedIntent]. */
    private val inFlight = MutableStateFlow<Set<Guarded>>(emptySet())

    /** An untouched surface's choices on this phone: all on, the album included. */
    private val freshForm: RangeForm get() = ranges.freshForm

    /**
     * Resolve a form against an event window, in the DEVICE's zone.
     *
     * The join gate and the settings surface reach a window by different roads — one off the loaded
     * phase, one off the persisted membership — and those roads genuinely differ. From here down the
     * rules are identical, and a range rule that held on one surface and not the other would be a bug
     * nobody would ever see.
     */
    private inner class ContainerWindow : WindowResolution {
        override fun resolve(form: RangeForm, startsAt: EventStart, endsAt: EventEnd): ResolvedRange =
            ranges.resolve(form, startsAt, endsAt, local.value.shareCount)
    }

    /** The container's own state flow, read at each use. */
    private inner class ContainerScreen : ScreenSource {
        override fun models(): StateFlow<ScreenModel> = container.stateFlow
    }

    /**
     * "Now", re-emitted whenever a clock-driven line can next change ([nextClockChange]) — and only while the app is in
     * front: the not-started line, the dates line's countdown, the "guests can join until" line and the device's today
     * are what it moves. Each return to the front starts it afresh, from a fresh "now".
     *
     * `SyncHealth.NotStarted` is the one health that depends on **wall-clock time** rather than the stores, so no
     * snapshot emission would ever retire it — without this, the clock line would sit there past the start until
     * something unrelated happened to re-emit.
     *
     * It waits on the reduction lane ([reduction]), so it keeps the clock the process keeps: a host whose lanes run on
     * a
     * clock of its own (the control channel's JVM host) moves this line when that clock moves.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val nowTick: Flow<Timestamp> =
        combine(membership.map { it.held?.event }, inFront) { event, front -> event to front }
            .distinctUntilChanged()
            .flatMapLatest { (event, front) -> clockOf(event, front) }

    /** "Now", and then at each next change while [front] — none at all without an [event]. */
    private fun clockOf(event: Event?, front: InFront): Flow<Timestamp> =
        if (event == null || front == InFront.AWAY) flowOf(cutoffFormatter.nowCutoff()) else ticking(event)

    /** "Now", and then at each next change of [event]'s clock-driven lines. */
    private fun ticking(event: Event): Flow<Timestamp> = flow {
        emit(cutoffFormatter.nowCutoff())
        while (true) {
            val now = cutoffFormatter.nowCutoff()
            // The wait alone runs on the reduction lane, whose clock is the process's; the line is emitted where it was
            // asked.
            withContext(reduction) { delay(NextClockChange.of(event, now, cutoffFormatter).at - now.at) }
            emit(cutoffFormatter.nowCutoff())
        }
    }

    override val container: OrbitContainer<ScreenModel, ScreenModel, Nothing> =
        scope.orbitContainer(
            // All seams hold their current truth synchronously, so the first state the screen can ever
            // render derives from real values — never a guess or a placeholder.
            initialState = render(
                Observed(
                    membership.value,
                    permission.value,
                    syncSource.value,
                    downloadSource.value,
                    attestation.value,
                    network.access.value,
                    mobileData.value,
                    serviceFault.value,
                    inviteRead.invite(),
                ),
                Interaction(pending.value, creationStatus.value, renameFlow.value, versionRefusal.value),
                local.value,
                cutoffFormatter.nowCutoff(),
            ),
            // The container SURVIVES a throwing intent — and this handler is the
            // whole of what makes it so. It is not a logging convenience: Orbit runs each intent as
            // `runCatchingCancellable { … }.exceptionOrNull()?.let { settings.exceptionHandler?.handleException(…) ?:
            // throw it }`,
            // so with NO handler configured it RE-THROWS, which cancels `RealContainer.intentJob` — a plain
            // `Job(parent)`, not a `SupervisorJob` — after which every later `orbit()` call is a child of a
            // cancelled job and silently never runs. Measured on orbit-core 10.0.0: without a handler a
            // second intent issued after a throwing one never lands; with one, it does.
            //
            // What that costs in the field is every user tap, not just the one that failed: leave, share,
            // settings save, rename, join confirm, cancel, create all cross this container, so the screen
            // keeps rendering its last state, looks alive, and answers nothing until the process restarts.
            //
            // Necessity + expiry (law "Necessity claims carry forcing proofs"): the forcing fact is Orbit's
            // own `?: throw` above, which is library behaviour and could change on a version bump — so
            // `StatusContainerHostTest`'s liveness pin asserts a later intent still lands, and a bump that
            // changes the semantics fails the build rather than quietly restoring the dead container.
            buildSettings = {
                eventLoopDispatcher = { reduction }
                exceptionHandler = CoroutineExceptionHandler { _, throwable ->
                    // Nothing catches an InvalidProgramState: rethrown, it ends the process.
                    when (throwable) {
                        is InvalidProgramState -> throw throwable
                        else -> log.unlabelled.e("intent failed", cause = throwable)
                    }
                }
            },
        ) {
            intent {
                // An invite the app was opened with waits in the core until a screen can open it: from this
                // container's start on, it opens — and is told opened, so it no longer waits.
                invites.filterNotNull().collect { invite ->
                    onInvite(invite)
                    commands.inviteOpened.fire(invite)
                }
            }
            intent {
                // Each new value reduces straight to a UI state. The only clock-driven input is `nowTick`, and
                // it runs ONLY while an event has not ended (see above) — every other re-emission is a real
                // source change or a presentation-owned cell's.
                combineFlat(
                    membership, permission, syncSource, downloadSource, trust, network.access, mobileData,
                    pending, creationStatus, renameFlow, versionRefusal,
                    local, nowTick,
                ) { joined, permission, sync, download, trust, access, mobileData, pending, creation, rename, refusal, local, now ->
                    render(
                        Observed(
                            joined, permission, sync, download, trust.attestation, access, mobileData,
                            trust.serviceFault, inviteRead.invite(),
                        ),
                        Interaction(pending, creation, rename, refusal),
                        local,
                        now,
                    )
                }.collect { model -> reduce { model } }
            }
            // Whether the joined event's key is held: a lost one is the joined screen's status line until a reopened
            // invite
            // gives it back, and a change of it re-reads the invite an encrypted event offers only with its key held.
            intent {
                keyPresence.collect { presence -> local.update { it.copy(keyPresence = presence) } }
            }
            // The create draft follows the app's returns to the foreground.
            intent {
                foreground.collect { back ->
                    val now = cutoffFormatter.nowToTheMinute()
                    local.update { it.copy(create = it.create.afterReturn(back.count, back.awayFor, now)) }
                }
            }
            // The draft belongs to one visit of the create flow: leaving it for anything else —
            // a join, the joined layer — drops it, so a later visit starts afresh.
            intent {
                container.stateFlow
                    .map { it.ui.layer is Layer.CreateEvent || it.ui.layer == Layer.CreatingEvent }
                    .distinctUntilChanged()
                    .collect { inCreateFlow ->
                        if (!inCreateFlow) {
                            val now = cutoffFormatter.nowToTheMinute()
                            local.update { it.copy(create = CreateDraft.fresh(it.create.session, now)) }
                        }
                    }
            }
            // While the create form shows an untouched range, its start follows the clock minute by minute, until the
            // host chooses the range.
            intent {
                container.stateFlow
                    .map { it.ui.layer is Layer.CreateEvent && !local.value.create.rangeTouched }
                    .distinctUntilChanged()
                    .collectLatest { following ->
                        while (following) {
                            val now = cutoffFormatter.nowToTheMinute()
                            local.update { it.copy(create = it.create.followNow(now)) }
                            delay(cutoffFormatter.millisToNextMinute())
                        }
                    }
            }
            // A missing network came back (without a network, the join screen waits for one):
            // a join whose details could not load loads them now, untapped. Only on that return — a load that failed
            // while the network was there (an unreachable server) still waits for the member's Retry.
            intent {
                network.returned.collect {
                    if (pending.value?.phase == JoinProgress.LoadFailed) onRetryLoad()
                }
            }
            // The shareable count follows the range the showing surface resolves, and the grant (a late
            // first-join grant resolves the count). `collectLatest`: a newer range cancels an older count.
            intent {
                combine(container.stateFlow.map { it.shown.countedRange }, permission) { range, grant ->
                    range?.let { CountKey(it.chosen, grant) }
                }
                    .distinctUntilChanged()
                    .filterNotNull()
                    .collectLatest { key ->
                        val count = countFor(key)
                        local.update { it.copy(shareCount = count) }
                    }
            }
        }

    /** What the count is recomputed on — the bounds and the grant, never the count itself. */
    private data class CountKey(val range: CaptureRange?, val grant: PhotoGrant)

    /**
     * The count for [key]. A grant that reads no photos, or bounds that are no range, answer no count at once — no
     * "Counting…" is shown for what cannot be counted — and no count the lookup can state is no row, never a zero.
     */
    private suspend fun countFor(key: CountKey): ShareCount {
        val range = key.range?.takeIf { key.grant.readsPhotos } ?: return ShareCount.Unavailable
        local.update { it.copy(shareCount = ShareCount.Counting) }
        return shareableCount.ask(range)?.let { ShareCount.Ready(it) } ?: ShareCount.Unavailable
    }

    /** What the screen shows: the display half of the container's [ScreenModel]. */
    val screen: StateFlow<UiState> = Displayed(ContainerScreen())

    /**
     * One UI state from the observed inputs, the presentation-owned cells and "now".
     *
     * A refused build outranks everything, config-absent included: it makes no
     * successful metadata call at all, so every other layer would render something untrue — a joined event that is
     * not syncing, a create that cannot succeed, a join that cannot commit. Its layer joins the refusal with this
     * build's store link, a constant, which is why it is assembled here rather than ranked inside [reduceFrom].
     */
    private fun render(observed: Observed, interaction: Interaction, local: Local, now: Timestamp): ScreenModel {
        val refused = interaction.versionRefusal
        val reduced = if (refused != null) {
            Reduced(Layer.UpdateRequired(minimumVersion = refused.minimumVersion, store = store?.name))
        } else {
            reduceFrom(observed, interaction, local, now, display)
        }
        val ui = UiState(
            reduced.layer,
            local.overlays.maskedFor(reduced.layer),
            reportDestination.shown,
            build.shown,
            MobileDataState(on = observed.mobileData, notSaved = local.mobileDataNotSaved),
        )
        // The count row renders only while sharing is on, so no photo-library read is made for a row nobody sees.
        val counted = reduced.range?.takeIf { local.form.shareOn }
        return ScreenModel(
            ui,
            Shown(
                store = store.takeIf { refused != null },
                range = reduced.range,
                countedRange = counted,
                share = reduced.share,
            ),
        )
    }

    /**
     * Leave the configured event (confirmed in the UI before this fires). Delegates to the injected
     * leave action, which disables the producer and clears the persisted config (the extension resets
     * its own private ledger on its next cycle). The config going `null` makes the reduction fall back
     * to the setup gate — no new `UiState` and no reduction branch here.
     */
    internal fun onLeaveEvent() = intent {
        // Every overlay belongs to the membership being left, so none of them survives it. Resetting the
        // CELL (rather than only hiding them) is what stops a later rejoin from reopening a dialog the
        // member dismissed by leaving.
        local.update { it.copy(overlays = Overlays()) } // every overlay belongs to the layer being left
        commands.leave.fire(Unit)
    }

    /**
     * Share the event's invite link (the joined-layer share action). Hands the current invite URL
     * to the injected platform share; fire-and-forget — no result is observed, and `UiState` is
     * unaffected (the system share UI is presented over the screen, not part of it). Inert when no
     * event is configured (no URL) or no real share is bound (the no-op default).
     */
    // The invite is read off what the reduction already derived for the QR code, so the shared link is byte-identical
    // to the one being rendered rather than a second derivation that could drift.
    internal fun onShareInvite() = intent { state.shown.share?.let(commands.platform.share::fire) }

    /**
     * Open the build's store page from the update-required screen.
     *
     * The URL is read from the CURRENT state rather than taken from the caller, exactly as
     * [onShareInvite] reads the invite URL: the screen's contract is that a build carrying no store URL
     * renders no button, and reading it here means the container cannot be asked to open one the state
     * does not hold.
     */
    internal fun onOpenAppStore() = intent {
        state.shown.store?.let { links.open(AppLinkRequest.StorePage(it)) }
    }

    /**
     * Rename the joined event, confirmed on the heading's rename dialog.
     * Delegates to the injected [UserCommands.rename] with [eventId] — the event the dialog was opened
     * for — so a switch that landed mid-edit makes the use-case a no-op rather than renaming a different
     * event. The outcome arrives on the rename status under the request's id and the new name via the config
     * read-model. Unlike [onReconfigure], this writes the SHARED event, but it crosses the same one door. One rename
     * at a time: the guard is held until this one is answered.
     */
    internal fun onRenameEvent(eventId: String, name: String) = guardedIntent(Guarded.Rename) {
        // The screen hands back the id it was shown; one that names no event renames nothing.
        val event = EventId.parse(eventId) ?: return@guardedIntent
        when (val parsed = EventName.of(name)) {
            is EventNameVerdict.Ok -> renameTo(event, parsed.name)
            EventNameVerdict.Blank, EventNameVerdict.TooLong ->
                local.update { it.copy(renameOwner = event, renameRequest = null, renameNameRefused = true) }
        }
    }

    private suspend fun renameTo(event: EventId, name: EventName) {
        val id = ids.next()
        commands.rename.fire(RenameRequest(id, event, name))
        local.update { it.copy(renameOwner = event, renameRequest = id, renameNameRefused = false) }
        renameFlow.answerTo(id)
    }

    /** The screen has consumed the rename's answer: the next rename starts from none. */
    internal fun onRenameStatusConsumed() = intent { local.update { it.withoutRename() } }

    /** An invite the app was opened with, read at the boundary ([JoinGate.onInvite]). */
    internal fun onInvite(read: InviteLinkVerdict): Job = gate.onInvite(read)

    /** Retry the details fetch after a transient load failure. */
    internal fun onRetryLoad(): Job = gate.onRetryLoad()

    /** Confirm a first join ([JoinGate.onConfirmJoin]). */
    internal fun onConfirmJoin(): Job = gate.onConfirmJoin()

    /** Confirm a switch: the leave, and nothing else ([JoinGate.onConfirmSwitch]). */
    internal fun onConfirmSwitch() = gate.onConfirmSwitch()

    /** Retry a failed commit. */
    internal fun onRetryJoin(): Job = gate.onRetryJoin()

    /** Discard the pending join. */
    internal fun onCancelJoin(): Job = gate.onCancelJoin()

    /** Dismiss the switch confirmation before its leave. */
    internal fun onCancelSwitch(): Job = gate.onCancelSwitch()

    /**
     * Run [run] as an intent unless [command] is already in flight — a non-idempotent command is in flight before it
     * first suspends (decision record `harden-seam-bug-classes`, D13). The claim is taken HERE, synchronously in the
     * tapping thread, before any intent is launched — two taps before the screen recomposes launch one command, not
     * two — and released when the intent's body returns.
     */
    private fun guardedIntent(command: Guarded, run: suspend () -> Unit) {
        if (command in inFlight.getAndUpdate { it + command }) return
        intent {
            try {
                run()
            } finally {
                inFlight.update { it - command }
            }
        }
    }
}
