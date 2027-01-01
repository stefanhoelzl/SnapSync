package app.snapsync.entrypoints

import app.snapsync.application.EntryPointCall
import app.snapsync.application.sharing.CheckSettleNeed
import app.snapsync.application.sharing.PublishManifest
import app.snapsync.application.upload.DeriveContribution
import app.snapsync.application.upload.PlanTopUp
import app.snapsync.application.upload.ReconcileUploader
import app.snapsync.application.upload.ReturnLostUploads
import app.snapsync.data.gallery.GrantRead
import app.snapsync.data.sharing.Contribution
import app.snapsync.data.upload.UploadGateRead
import app.snapsync.data.wake.WakeArming
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.sharing.PhotoAccess
import app.snapsync.domain.sharing.SettleNeed
import app.snapsync.domain.sharing.SettlingLook
import app.snapsync.domain.sharing.Sharing
import app.snapsync.domain.upload.RowsAdded
import app.snapsync.domain.upload.SecondTopUp
import app.snapsync.domain.upload.UploadGate
import app.snapsync.domain.upload.UploadPass
import app.snapsync.domain.upload.UploaderArming
import app.snapsync.domain.upload.UploaderChange
import app.snapsync.entrypoints.MembershipEntryPoints.membership
import app.snapsync.query.membership.MembershipQuery
import app.snapsync.scheduling.Delivery
import app.snapsync.scheduling.DeliveryRun
import app.snapsync.scheduling.InboundEntryPoint
import app.snapsync.scheduling.Run
import app.snapsync.scheduling.Runtime
import app.snapsync.scheduling.Sequence
import app.snapsync.scheduling.Sequence.Companion.orIfCut

// ── This device's own uploads, as the wake's sequences run them ─────────────────────────────────────────────────────
//
// Each pass reads its gate first: a join, a leave or a switch takes effect on the next pass without a relaunch. The
// top-up is the ONE sequence that creates jobs, so the process never creates twice at once; every other sequence that
// wants rows created runs it.

/**
 * **The top-up**: job creation from the ledger — what a freed upload slot needs, and the first step of every wake, so
 * the photos already known move before a walk the operating system may cut. The rows the policy admits now are created
 * until the platform refuses, each photo placed in the event album before its job exists ([JobCreation]). No walk, no
 * publish.
 */
class TopUp(
    private val gate: UploadGateRead,
    private val contribute: DeriveContribution,
    private val plan: PlanTopUp,
    private val creation: JobCreation,
) : Sequence<UploadPass>("top-up") {
    @OptIn(EntryPointCall::class)
    override suspend fun pass(on: Run) = on.steps {
        when (val gate = required { gate.read() }) {
            is UploadGate.Run -> required { contributing(gate, on) }
            is UploadGate.Stop -> gate.pass
        }
    }

    @OptIn(EntryPointCall::class)
    private suspend fun contributing(run: UploadGate.Run, on: Run) = on.steps {
        val contribution = required { contribute(run.membership) }
        when (contribution.policy.sharing) {
            Sharing.SHARES -> required { created(run.membership, contribution, on) }
            Sharing.SHARES_NOTHING -> UploadPass.SKIPPED
        }
    }

    @OptIn(EntryPointCall::class)
    private suspend fun created(membership: Membership.Active, contribution: Contribution, on: Run) = on.steps {
        val planned = required { plan(membership.event.id, contribution.policy) }
        required { creation.run(membership, planned, on) }
    }
}

/** What a walk → publish pass came to: its [pass], and whether it [added] rows a top-up is due for at once. */
class WalkPass(val pass: UploadPass, val added: RowsAdded)

/**
 * **The walk → manifest publish**: the member's photos walked and recorded — the photos whose bare rows it dates placed
 * in the event album first — and the device manifest published. It creates no job: the rows it recorded are the next
 * top-up's work. Also the own work of a selection change under a partial grant, and the end of a wake's final publish.
 * A membership that shares nothing publishes an EMPTY manifest, its honest statement; a pass its gate stopped
 * publishes nothing.
 */
class WalkAndPublish(
    private val gate: UploadGateRead,
    private val contribute: DeriveContribution,
    private val walk: WalkAndRecord,
    private val publish: PublishManifest,
) : Sequence<WalkPass>("walk-and-publish") {
    @OptIn(EntryPointCall::class)
    override suspend fun pass(on: Run) = on.steps {
        when (val gate = required { gate.read() }) {
            is UploadGate.Run -> required { contributing(gate, on) }
            is UploadGate.Stop -> WalkPass(gate.pass, added = RowsAdded.NONE)
        }
    }

    @OptIn(EntryPointCall::class)
    private suspend fun contributing(run: UploadGate.Run, on: Run) = on.steps {
        val contribution = required { contribute(run.membership) }
        when (contribution.policy.sharing) {
            Sharing.SHARES -> required { walked(run, contribution, on) }
            Sharing.SHARES_NOTHING -> required { declined(run, contribution, on) }
        }
    }

    @OptIn(EntryPointCall::class)
    private suspend fun walked(run: UploadGate.Run, contribution: Contribution, on: Run) = on.steps {
        val recorded = required { walk.run(run.membership, contribution, on) }
        isolated("publish") { publish(run, contribution.policy, recorded.look) }
        WalkPass(UploadPass.CAUGHT_UP, recorded.added)
    }

    @OptIn(EntryPointCall::class)
    private suspend fun declined(run: UploadGate.Run, contribution: Contribution, on: Run) = on.steps {
        isolated("publish") { publish(run, contribution.policy, SettlingLook.NothingToLook) }
        WalkPass(UploadPass.SKIPPED, added = RowsAdded.NONE)
    }
}

/**
 * **This device's share settled at the end of a wake**: once the member's own range has ended and no settled share
 * was sent, the walk → publish runs — its look, taken now, is what settles it. It makes sure every device eventually
 * says it has settled, one whose uploads were cut or that gives no photo access included; a selection not read yet is
 * no look, and the next wake tries again. Nothing while not joined, or once the event's photos are deleted.
 */
class SettleShare(
    private val membership: MembershipBranch,
    private val need: CheckSettleNeed,
    private val walkAndPublish: WalkAndPublish,
) {
    @OptIn(EntryPointCall::class)
    suspend fun run(on: Run) = on.steps {
        membership(membership, Freshness.Cached) {
            active { joined ->
                when (required { need(joined) }) {
                    SettleNeed.DUE -> run(walkAndPublish).let { }
                    SettleNeed.NOT_DUE -> Unit
                }
            }
        }
    }
}

/**
 * **This device's own photos, as a wake uploads them**: the uploads whose transfer is gone returned to needing a job,
 * so they are sent again with the rest; then top up, so the photos already known move before a walk the operating
 * system may cut; then walk and publish, unless there is no access at all; then top up again for what the walk
 * recorded. Under a partial grant the walk reads the selection in hand: a selection change walks it as its own work,
 * and a wake walks it again, so a photo that change could not record — a store unreadable just then — is not left
 * behind until the next one.
 */
class UploadOwn(
    private val membership: MembershipQuery,
    private val returnLost: ReturnLostUploads,
    private val topUp: TopUp,
    private val walkAndPublish: WalkAndPublish,
    private val grant: GrantRead,
) : Sequence<UploadPass>("upload-own") {
    @OptIn(EntryPointCall::class)
    override suspend fun pass(on: Run) = on.steps {
        isolated("lost uploads") { returnLost(membership.active()) }
        // A cut pass says nothing about whether work remains, so it does.
        val first = run(topUp).orIfCut(UploadPass.WORK_LEFT)
        val walked = when (grant.access()) {
            PhotoAccess.FULL, PhotoAccess.LIMITED ->
                run(walkAndPublish).orIfCut(WalkPass(UploadPass.WORK_LEFT, added = RowsAdded.NONE))
            PhotoAccess.NONE -> null
        }
        val again = when (SecondTopUp.of(walked?.added)) {
            SecondTopUp.DUE -> run(topUp).orIfCut(UploadPass.WORK_LEFT)
            SecondTopUp.NOT_DUE -> null
        }
        UploadPass.of(first, walked?.pass, again)
    }
}

/**
 * **What a membership transition arms the app's own uploader with** ([UploaderArming]): armed, its first wake
 * requested, on its own run; disarmed, its scheduled wakes cancelled — nothing else: in-flight transfers finish and
 * record. Nothing, when the transition left it as it was ([UploaderArming.UNCHANGED]).
 */
class UploaderArm(private val wake: WakeWork, private val arming: WakeArming) {
    suspend fun apply(armed: UploaderArming, on: DeliveryRun) = when (armed) {
        UploaderArming.ARM -> on.detached("OnArm") { run -> wake.full(WakeKind.ARM, run) }
        UploaderArming.DISARM -> arming.cancelAll()
        UploaderArming.UNCHANGED -> Unit
    }
}

/**
 * **The app launched with its UI, or the photo grant really changed**: what that does to the two uploaders — the
 * launch reconciles by comparison, and only a join forces a repair. Never the grant's replayed value: the value the
 * launch reconciled against is not a change, and riding it would force the extension's re-registration — wiping its
 * in-flight jobs — on every launch.
 */
class OnUploaderChange(
    runtime: Runtime,
    private val reconcile: ReconcileUploader,
    private val arm: UploaderArm,
) : InboundEntryPoint<UploaderChange>(runtime) {
    @OptIn(EntryPointCall::class)
    override fun Delivery.run(arg: UploaderChange) {
        detachedSteps { on ->
            val armed = required { reconcile(arg) }
            isolated("arm") { arm.apply(armed, on) }
        }
    }
}
