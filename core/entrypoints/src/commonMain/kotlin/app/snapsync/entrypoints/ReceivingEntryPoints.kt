package app.snapsync.entrypoints

import app.snapsync.application.EntryPointCall
import app.snapsync.application.album.AlbumForImport
import app.snapsync.application.album.MarkAlbumFilled
import app.snapsync.application.receiving.HoldsEverything
import app.snapsync.application.receiving.ImportNextStaged
import app.snapsync.application.receiving.ImportPass
import app.snapsync.application.receiving.ImportReadiness
import app.snapsync.application.receiving.ImportReady
import app.snapsync.application.receiving.PlanIfDue
import app.snapsync.application.receiving.PlanReceiving
import app.snapsync.application.receiving.ReceivedReportDue
import app.snapsync.application.receiving.ReceivingOf
import app.snapsync.application.receiving.RecognitionNeeded
import app.snapsync.application.receiving.RecognizeReceivedPhotos
import app.snapsync.application.receiving.ReleaseImported
import app.snapsync.application.receiving.ReportHeldPosition
import app.snapsync.application.receiving.ReportReceivingAgain
import app.snapsync.application.receiving.ReportUntoldFacts
import app.snapsync.application.receiving.SettleInterruptedImports
import app.snapsync.application.receiving.SweepUnclaimedStaging
import app.snapsync.application.receiving.WithholdRecognition
import app.snapsync.application.sharing.CountOwnPhotos
import app.snapsync.data.sharing.SelectionSnapshots
import app.snapsync.data.sharing.SelectionState
import app.snapsync.domain.album.EventAlbumId
import app.snapsync.domain.membership.CheckCadence
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.receiving.HeldPosition
import app.snapsync.domain.receiving.ReceivedAsk
import app.snapsync.domain.receiving.ReceivingAgain
import app.snapsync.domain.receiving.ReceivingVerdict
import app.snapsync.domain.receiving.RecognitionAsk
import app.snapsync.domain.receiving.RecognitionNeed
import app.snapsync.domain.receiving.ReportFirst
import app.snapsync.domain.receiving.ReportPlan
import app.snapsync.domain.receiving.ReportScope
import app.snapsync.domain.receiving.UnionTrigger
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.entrypoints.MembershipEntryPoints.membership
import app.snapsync.query.membership.MembershipQuery
import app.snapsync.scheduling.AskedSequence
import app.snapsync.scheduling.BackgroundEntryPoint
import app.snapsync.scheduling.Concurrent
import app.snapsync.scheduling.Delivery
import app.snapsync.scheduling.DeliveryRun
import app.snapsync.scheduling.InboundEntryPoint
import app.snapsync.scheduling.Run
import app.snapsync.scheduling.Runtime

// ── Receiving, as the triggers order it ──────────────────────────────────────────────────────────────────────────────

/**
 * Plan what the joined membership receives, for [trigger] — nothing for one that shares only, or that lost its event's
 * key until its invite gives it back. [announced] is the position a push named.
 */
class PlanJoined(
    private val membership: MembershipBranch,
    private val receivingOf: ReceivingOf,
    private val plan: PlanReceiving,
) {
    @OptIn(EntryPointCall::class)
    suspend fun run(on: Run, trigger: UnionTrigger, announced: Long? = null) = on.steps {
        membership(membership, Freshness.Cached) {
            active { joined ->
                when (val receiving = required { receivingOf(joined) }) {
                    is ReceivingVerdict.Receives -> isolated("plan") { plan(receiving.receiving, trigger, announced) }
                    is ReceivingVerdict.NotReceiving -> Unit
                }
            }
        }
    }
}

/**
 * A background wake's photo check: plan what the joined membership receives unless the union was read within the hour
 * (decision record `changes/timely-background-receiving`, D4).
 */
class PhotoCheck(
    private val membership: MembershipBranch,
    private val receivingOf: ReceivingOf,
    private val due: PlanIfDue,
    private val plan: PlanReceiving,
) {
    @OptIn(EntryPointCall::class)
    suspend fun run(on: Run) = on.steps {
        membership(membership, Freshness.Cached) {
            active { joined ->
                when (val receiving = required { receivingOf(joined) }) {
                    is ReceivingVerdict.Receives -> when (required { due(receiving.receiving) }) {
                        CheckCadence.Due -> isolated("photo check") { plan(receiving.receiving, UnionTrigger.WAKE) }
                        CheckCadence.NotYet -> Unit
                    }
                    is ReceivingVerdict.NotReceiving -> Unit
                }
            }
        }
    }
}

/** One request of a [Recognition]: [trigger] names why the app is reading, [ask] what makes a pass due. */
class RecognitionRequest(val trigger: UnionTrigger, val ask: RecognitionAsk)

/**
 * A recognition pass of the joined membership's received photos, when one is due — one at a time, whatever asked for
 * it: a grant, a drain and a selection never read the library twice at once. A pass covers what every request it
 * answers asks. Its union read tells the backend the first request's trigger, which the backend records for the
 * operator: a push wake's read never says it was given access.
 */
class Recognition(
    private val membership: MembershipBranch,
    private val needed: RecognitionNeeded,
    private val recognize: RecognizeReceivedPhotos,
) : AskedSequence<RecognitionRequest, Unit>("recognition") {
    override fun joined(first: RecognitionRequest, then: RecognitionRequest): RecognitionRequest =
        RecognitionRequest(first.trigger, first.ask.with(then.ask))

    @OptIn(EntryPointCall::class)
    override suspend fun pass(asked: RecognitionRequest, on: Run) = on.steps {
        membership(membership, Freshness.Cached) {
            active { joined ->
                when (required { needed(joined, asked.ask) }) {
                    RecognitionNeed.DUE -> isolated("recognise") { recognize(joined, asked.trigger) }
                    RecognitionNeed.NOT_DUE -> Unit
                }
            }
        }
    }
}

/**
 * Import what other members sent and is staged here: once the joined membership's received photos are recognised, one
 * photo at a time, each import outliving the pass — the platform cannot stop one once submitted. Yields to a join: an
 * import can wait on a library transaction that never reports, and a new request must not wait behind it — the stalled
 * import runs on, claimed, and the next pass imports the rest. Each request names why the app is reading, which the
 * recognition's union read tells the backend.
 */
class ImportReceived(
    private val membership: MembershipBranch,
    private val recognition: Recognition,
    private val ready: ImportReady,
    private val albumForImport: AlbumForImport,
    private val markFilled: MarkAlbumFilled,
    private val importNext: ImportNextStaged,
) : AskedSequence<UnionTrigger, Unit>("import-received", yieldsToJoin = true) {
    @OptIn(EntryPointCall::class)
    override suspend fun pass(asked: UnionTrigger, on: Run) = on.steps {
        run(recognition, RecognitionRequest(asked, RecognitionAsk.BEFORE_IMPORTING))
        membership(membership, Freshness.Cached) {
            active { joined ->
                when (val readiness = required { ready(joined) }) {
                    is ImportReadiness.Ready -> required { drained(joined, readiness, on) }
                    ImportReadiness.NotReady -> Unit
                }
            }
        }
    }

    @OptIn(EntryPointCall::class)
    private suspend fun drained(joined: Membership.Active, readiness: ImportReadiness.Ready, on: Run) = on.steps {
        // The album is read once, before the drain, so the platform's change block does no lookup of its own.
        val pass =
            required { ImportPass(albumForImport(joined)) }
        drain { importNext(readiness.recognised, pass) }
        // How a folder album learns it has held a photo — what later tells an emptied one from a fresh one.
        when (val album = pass.landedIn) {
            null -> Unit
            is EventAlbumId -> isolated("album filled") { markFilled(joined.event.id, album) }
        }
    }
}

/**
 * How far a joined membership holds the others' photos, as a switch to another event asks: whether leaving it now
 * loses nothing. A union that cannot be read holds nothing.
 */
class HeldCheck(
    private val receivingOf: ReceivingOf,
    private val holdsEverything: HoldsEverything,
) {
    @OptIn(EntryPointCall::class)
    suspend fun run(joined: Membership.Active, on: Run): HeldPosition = on.steps {
        val receiving = required { receivingOf(joined) }
        required { holdsEverything(joined, receiving, UnionTrigger.LEAVE_CHECK) }
    }
}

/**
 * Receiving's share of the foreground's work: a whole read of the union — the member is looking, and it heals
 * anything a delta missed — and the device's staged backlog reclaimed, which is the device's, not a membership's, so it
 * runs unjoined and under a share-only membership too. Its steps are children of the foreground's own concurrent step,
 * not a nested one: the union read starts with the foreground's other reads, so its transfers are under way as early
 * as the opening allows.
 */
class ForegroundReceiving(
    private val receive: PlanJoined,
    private val sweepUnclaimed: SweepUnclaimedStaging,
    private val releaseImported: ReleaseImported,
) {
    @OptIn(EntryPointCall::class)
    fun children(of: Concurrent, on: Run) = with(of) {
        child("receive") { receive.run(on, UnionTrigger.FOREGROUND) }
        child("unclaimed staging") { sweepUnclaimed() }
        child("reclaim") { releaseImported() }
    }
}

/**
 * What this device received, told its event ([ReceivedReport]) — single-flight, every ask of it: a pass reads
 * the untold delivery facts, sends them and marks them told, so two passes at once would each send what neither has
 * marked yet. A burst of staged downloads, a wake's end and a leave that ask together make one more pass, told what
 * they all asked ([joined], [ReportPlan]); it finds told what the running pass told. A wake's end in it reads the
 * union once, however many wakes ended.
 */
@OptIn(EntryPointCall::class)
class ReceivedPositionReport(
    private val membership: MembershipBranch,
    private val receivingOf: ReceivingOf,
    private val holds: HoldsEverything,
    private val due: ReceivedReportDue,
    private val position: ReportHeldPosition,
    private val facts: ReportUntoldFacts,
    private val receivesAgain: ReportReceivingAgain,
) : AskedSequence<Set<ReceivedAsk>, Unit>("received-report") {
    override fun joined(first: Set<ReceivedAsk>, then: Set<ReceivedAsk>): Set<ReceivedAsk> = first + then

    override suspend fun pass(asked: Set<ReceivedAsk>, on: Run) = on.steps {
        membership(membership, Freshness.Cached) {
            active { joined ->
                val receiving = required { receivingOf(joined) }
                val plan = ReportPlan.of(asked, receiving)
                required { first(joined, receiving, plan.first, on) }
                required { again(joined, plan.again) }
            }
        }
    }

    private suspend fun first(joined: Membership.Active, receiving: ReceivingVerdict, first: ReportFirst, on: Run) =
        when (first) {
            ReportFirst.WAKE_END -> wakeEnd(joined, receiving, on)
            ReportFirst.FACTS -> facts(joined, receiving)
            ReportFirst.NONE -> Unit
        }

    private suspend fun again(joined: Membership.Active, again: ReceivingAgain) = when (again) {
        ReceivingAgain.TOLD -> receivesAgain(joined)
        ReceivingAgain.NOT_ASKED -> Unit
    }

    private suspend fun wakeEnd(joined: Membership.Active, receiving: ReceivingVerdict, on: Run) = on.steps {
        when (required { due(joined, receiving) }) {
            ReportScope.HELD -> {
                val held = required { holds(joined, receiving, UnionTrigger.RECEIVED_CHECK) }
                required { position(joined, held) }
            }
            ReportScope.FACTS -> required { facts(joined, receiving) }
            ReportScope.NONE -> Unit
        }
    }
}

/**
 * The gallery read a selection: when it holds marked photos the store does not record, the membership's recognition is
 * withheld BEFORE any reader sees it ([WithholdRecognition]) — published first, a received photo could be shared back.
 * Both on the delivering thread, so no run's expiry can come between them or lose the selection; what the change asks
 * for next is [OnSelectionChanged]'s.
 */
class OnSelectionRead(
    runtime: Runtime,
    private val membership: MembershipQuery,
    private val withhold: WithholdRecognition,
    private val selection: SelectionSnapshots,
) : InboundEntryPoint<SelectionState.Read>(runtime) {
    @OptIn(EntryPointCall::class)
    override fun Delivery.run(arg: SelectionState.Read) {
        withhold(membership.state.value, arg)
        selection.publish(arg)
    }
}

/**
 * The photo grant changed after the launch — the uploads follow it on their own ([OnUploaderChange]): the received
 * photos an earlier install left are recognised now, and then the total of what the member shares is counted, which
 * waited on that recognition: without it, a grant given while the app is open would leave the status line on its
 * neutral line until the next opening.
 */
class OnGrantChanged(
    runtime: Runtime,
    private val recognition: Recognition,
    private val count: CountOwnPhotos,
) : BackgroundEntryPoint<PhotoGrant>(runtime) {
    @OptIn(EntryPointCall::class)
    override suspend fun run(arg: PhotoGrant, on: DeliveryRun) = on.steps {
        run(recognition, RecognitionRequest(UnionTrigger.GRANT, RecognitionAsk.BEFORE_IMPORTING))
        isolated("total") { count() }
    }
}

/**
 * The process's one recovery pass, once its grant can be read: settle what a dead process's imports left
 * ([SettleInterruptedImports]), then drain — a cleared marker returns its row to importable work, and a clear nothing
 * imports moves the stall to some later trigger.
 */
class OnSelectionAnswerable(
    runtime: Runtime,
    private val settle: SettleInterruptedImports,
    private val importReceived: ImportReceived,
) : BackgroundEntryPoint<Unit>(runtime) {
    @OptIn(EntryPointCall::class)
    override suspend fun run(arg: Unit, on: DeliveryRun) {
        on.steps {
            isolated("settle") { settle() }
            run(importReceived, UnionTrigger.GRANT) // the grant became readable: the photo access it gives
        }
    }
}
