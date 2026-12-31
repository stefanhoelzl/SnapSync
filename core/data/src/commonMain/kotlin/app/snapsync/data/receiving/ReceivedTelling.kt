package app.snapsync.data.receiving

import app.snapsync.data.membership.MembershipRepository
import app.snapsync.domain.event.EventId
import app.snapsync.domain.membership.HeldMembership
import app.snapsync.domain.receiving.DeliveredPhoto
import app.snapsync.domain.receiving.ReceivedReport
import app.snapsync.domain.receiving.ReportDue
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log

/**
 * What this device received, told its event ([ReceivedReport]) — a member is done once it shared everything and holds
 * what it is owed, and the event's photos are deleted as soon as every member is (decision record
 * `changes/back-dated-events`, D4 and D7). A share-only membership says at once that it receives nothing, so a phone
 * that settled early and went off holds up nobody; one that receives tells, once its event's range has ended, up to
 * which union position it holds every photo of the others — or position `0` while it lacks some, which clears a
 * "receives nothing" an earlier share-only phase left. Before the end, one that receives tells only the delivery facts
 * of the photos it added since its last report, under position `0` (`ReportScope.FACTS`), so they reach the service
 * while the event runs.
 *
 * Only what the backend has not recorded in this process is sent. Every doubt sends nothing, and the next wake
 * repeats. A report reads the untold facts, sends them and marks them told only once the backend recorded them: two at
 * once would each send what neither had marked, so every call runs inside the one single-flight
 * `ReceivedPositionReport` (`:core:entrypoints`).
 */
class ReceivedTelling(
    private val reporter: ReceivedReporting,
    private val reported: ReportedReceived,
    /** The received photos' delivery facts the service was not told yet, which the report carries. */
    private val delivered: DeliveredPhotos,
    private val membership: MembershipRepository,
) {
    private val log = Log("ReceivedTelling")

    /** An untold-facts read that fails tells none: the report goes as it would have, and they wait for the next. */
    suspend fun untold(event: EventId): List<DeliveredPhoto> = when (val read = delivered.untold(event)) {
        is DownloadRead.Ok -> read.value
        is DownloadRead.Unavailable -> emptyList<DeliveredPhoto>().also {
            log.w("the received photos' delivery facts were not read", "why" of read.detail)
        }
    }

    /**
     * Tell [event] this [report], if it is worth sending. Judging what is held takes time — it reads a whole union —
     * and a join or a leave can land meanwhile: a report is only ever about the membership this step finds.
     */
    suspend fun tell(event: EventId, report: ReceivedReport) =
        when (HeldMembership.of(membership.state.value, event)) {
            HeldMembership.SAME -> told(event, report, untold(event))
            HeldMembership.NONE, HeldMembership.OTHER, HeldMembership.UNREADABLE -> Unit
        }

    private suspend fun told(event: EventId, report: ReceivedReport, untold: List<DeliveredPhoto>) =
        when (val due = ReportDue.of(report, reported.last(event), untold.isNotEmpty())) {
            is ReportDue.Report ->
                recorded(event, due.report, untold, reporter.report(event, due.report, untold))
            ReportDue.Unchanged -> Unit
        }

    private suspend fun recorded(
        event: EventId,
        report: ReceivedReport,
        untold: List<DeliveredPhoto>,
        reply: ReceivedReply,
    ) = when (reply) {
        ReceivedReply.Recorded -> reported.recorded(event, report).also {
            delivered.told(untold)
            log.i("the event knows what it received", "event" of event, "report" of report.text())
        }
        is ReceivedReply.NotRecorded -> log.w("what this device received was not recorded", "why" of reply.detail)
    }

    /** A report as the log names it. */
    private fun ReceivedReport.text(): String = when (this) {
        is ReceivedReport.Position -> "position $position"
        ReceivedReport.ReceivesNothing -> "receives nothing"
    }
}
