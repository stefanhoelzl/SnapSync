package app.snapsync.application.receiving

import app.snapsync.application.EntryPointCall
import app.snapsync.data.identity.AppDeviceIdentity
import app.snapsync.data.identity.DeviceIdRead
import app.snapsync.data.receiving.DownloadRead
import app.snapsync.data.receiving.EventUnion
import app.snapsync.data.receiving.HeldFacts
import app.snapsync.data.receiving.HeldRead
import app.snapsync.data.receiving.ReceivedTelling
import app.snapsync.data.receiving.ReceivingCounts
import app.snapsync.data.time.WallClock
import app.snapsync.domain.event.EventPhase
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.receiving.HeldPosition
import app.snapsync.domain.receiving.HeldUnion
import app.snapsync.domain.receiving.ReceivedReport
import app.snapsync.domain.receiving.ReceivingVerdict
import app.snapsync.domain.receiving.ReportScope
import app.snapsync.domain.receiving.UnionTrigger
import app.snapsync.inbound.Field.Companion.of

/**
 * How far this device holds the others' photos of [Membership.Active]'s event. A membership that receives nothing is
 * owed nothing, and reads nothing to say so. One that receives holds the position a WHOLE read of its union covers
 * (decision record `changes/incremental-union`, D6 — the answer must cover the whole union up to the position it names)
 * once every foreign photo the read served is settled here — imported, deleted by the member, or judged unimportable —
 * and nothing waits to download or import. A doubt holds nothing: a member who lacks photos must never be reported as
 * having everything.
 */
class HoldsEverything(
    private val counts: ReceivingCounts,
    private val union: EventUnion,
    private val identity: AppDeviceIdentity,
) {

    @EntryPointCall
    suspend operator fun invoke(
        active: Membership.Active,
        receiving: ReceivingVerdict,
        trigger: UnionTrigger,
    ): HeldPosition = when (receiving) {
        ReceivingVerdict.SharesOnly -> HeldPosition.ReceivesNothing
        is ReceivingVerdict.Receives, ReceivingVerdict.KeyLost -> read(active, trigger)
    }

    /** The whole union, counted by ref alone: what is held needs no photo's name, so a lost key reads it too. */
    private suspend fun read(active: Membership.Active, trigger: UnionTrigger): HeldPosition =
        when (val read = union.held(active.event.id, trigger)) {
            is HeldRead.Counted -> received(read.union)
            is HeldRead.Unavailable -> HeldPosition.Lacks
        }

    private suspend fun received(union: HeldUnion): HeldPosition = when (val me = identity.id()) {
        is DeviceIdRead.Ok -> facts(union, counts.held(union.foreignTo(me.value)))
        is DeviceIdRead.Unavailable -> HeldPosition.Lacks
    }

    private fun facts(union: HeldUnion, held: DownloadRead<HeldFacts>): HeldPosition = when (held) {
        is DownloadRead.Ok ->
            HeldPosition.of(union.position, held.value.foreign, held.value.settled, held.value.waiting)
        is DownloadRead.Unavailable -> HeldPosition.Lacks
    }
}

/** What a report of what this device received is worth telling its event at a wake's end ([ReceivedReport.dueFor]). */
class ReceivedReportDue(private val telling: ReceivedTelling, private val clock: WallClock) {
    @EntryPointCall
    suspend operator fun invoke(active: Membership.Active, receiving: ReceivingVerdict): ReportScope =
        ReceivedReport.dueFor(
            receiving,
            ended = active.event.range.phaseAt(clock.now()) == EventPhase.Ended,
            untold = telling.untold(active.event.id).isNotEmpty(),
        )
}

/** Tell the joined event how far this device holds the others' photos. */
class ReportHeldPosition(private val telling: ReceivedTelling) {
    @EntryPointCall
    suspend operator fun invoke(active: Membership.Active, held: HeldPosition) =
        telling.tell(active.event.id, held.report)
}

/**
 * Tell the joined event only its untold delivery facts: at a wake's end before the event's range has ended
 * ([ReportScope.FACTS]), after a photo was added outside a wake, and before a leave ends the membership they are told
 * under. None untold sends nothing. The report claims nothing a wake's end would not
 * ([ReceivedReport.claimingNothing]), so it is sent whatever the event's phase.
 */
class ReportUntoldFacts(private val telling: ReceivedTelling) {
    @EntryPointCall
    suspend operator fun invoke(active: Membership.Active, receiving: ReceivingVerdict) =
        if (telling.untold(active.event.id).isEmpty()) {
            Unit
        } else {
            telling.tell(active.event.id, ReceivedReport.claimingNothing(receiving))
        }
}

/**
 * Tell the joined event that this device receives again — a settings change turned receiving on: told at once, as
 * position `0`, so a "receives nothing" its share-only phase left never lets the event finish before this device has
 * the photos it now wants.
 */
class ReportReceivingAgain(private val telling: ReceivedTelling) {
    @EntryPointCall
    suspend operator fun invoke(active: Membership.Active) =
        telling.tell(active.event.id, ReceivedReport.Position(0))
}
