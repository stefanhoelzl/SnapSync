package app.snapsync.application.upload

import app.snapsync.application.EntryPointCall
import app.snapsync.data.upload.OwnUploadRows
import app.snapsync.data.upload.RecentWalk
import app.snapsync.data.upload.RowsRead
import app.snapsync.data.upload.SendFrom
import app.snapsync.domain.event.EventId
import app.snapsync.domain.sharing.SelectionPolicy
import app.snapsync.domain.upload.TopUpPlan
import app.snapsync.domain.upload.UploadRow
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log

private val log = Log("PlanTopUp")

/** A row a top-up tries, and the resource the latest walk has [inHand] for it — `null` when its photo is looked up. */
class PlannedUpload(val row: UploadRow.Discovered, val inHand: SendFrom?)

/**
 * **Plan a top-up**: the rows of [EventId] needing a job whose asset [SelectionPolicy] admits now ([TopUpPlan]), each
 * with the resource the walk just read for it ([RecentWalk], taken once).
 */
class PlanTopUp(private val rows: OwnUploadRows, private val recent: RecentWalk) {
    @EntryPointCall
    suspend operator fun invoke(event: EventId, policy: SelectionPolicy): List<PlannedUpload> {
        val inHand = recent.take()
        return planned(event, policy).rows.map { PlannedUpload(it, inHand[it.key]) }
    }

    private suspend fun planned(event: EventId, policy: SelectionPolicy): TopUpPlan =
        when (val read = rows.needingJob(event)) {
            is RowsRead.Read -> admitted(read.rows.filterIsInstance<UploadRow.Discovered>(), policy)
            is RowsRead.Unavailable -> TopUpPlan.of(emptyList(), emptyList()).also {
                log.w("the upload rows could not be read — nothing planned", "detail" of read.detail)
            }
        }

    private suspend fun admitted(needing: List<UploadRow.Discovered>, policy: SelectionPolicy): TopUpPlan {
        val plan = TopUpPlan.of(needing, policy.admitRecorded(needing.map { it.recorded }))
        log.i("top-up planned", "needing" of needing.size, "admitted" of plan.rows.size)
        return plan
    }
}
