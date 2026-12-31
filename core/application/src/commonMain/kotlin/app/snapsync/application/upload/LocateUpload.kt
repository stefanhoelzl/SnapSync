package app.snapsync.application.upload

import app.snapsync.application.EntryPointCall
import app.snapsync.data.upload.KeyLookup
import app.snapsync.data.upload.OwnPhotoResources
import app.snapsync.data.upload.OwnUploadRows
import app.snapsync.data.upload.RowRead
import app.snapsync.data.upload.SendFrom
import app.snapsync.data.upload.WalkRecord
import app.snapsync.domain.event.EventId
import app.snapsync.domain.upload.UploadRow
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log

private val log = Log("LocateUpload")

/** Whether a planned row can be sent now. */
sealed interface Located {
    /** [row] still needs a job, and its bytes are sent [from] here. */
    class Ready(val row: UploadRow.Discovered, val from: SendFrom) : Located

    /** Nothing to send for it: its photo is gone or cannot be read now, or its row no longer needs a job. */
    data object Skipped : Located
}

/**
 * **Locate one planned upload**: where its bytes are sent from, and that its row still needs a job.
 *
 * A row is sent from the resource the walk just read when that walk handed it over; otherwise its photo is looked up
 * again. A photo that resolves to nothing has left the library — or, under a partial grant, the selection — and its row
 * is withdrawn by key; a library that cannot be read now is evidence of nothing, and the row is kept. The row is read
 * again last, just before its job: both uploaders write the one shared ledger, and the other may have taken it since
 * the plan was read — a second job would send the same bytes twice.
 */
class LocateUpload(
    private val rows: OwnUploadRows,
    private val resources: OwnPhotoResources,
    private val walk: WalkRecord,
) {
    @EntryPointCall
    suspend operator fun invoke(event: EventId, planned: PlannedUpload): Located =
        when (val inHand = planned.inHand) {
            null -> lookedUp(event, planned.row)
            else -> stillNeeded(event, planned.row, inHand)
        }

    private suspend fun lookedUp(event: EventId, row: UploadRow.Discovered): Located =
        when (val lookup = resources.find(row.key)) {
            is KeyLookup.Found -> stillNeeded(event, row, lookup.from)
            KeyLookup.Gone -> gone(event, row)
            KeyLookup.NotReadable -> skipped(row, "the library cannot be read")
        }

    private suspend fun gone(event: EventId, row: UploadRow.Discovered): Located {
        log.i("a planned row's photo is gone — withdrawing its row", "key" of row.key)
        walk.withdraw(event, listOf(row.key))
        return Located.Skipped
    }

    private suspend fun stillNeeded(event: EventId, row: UploadRow.Discovered, from: SendFrom): Located =
        when (val now = rows.row(event, row.key)) {
            is RowRead.Found -> asItIsNow(row, now.row, from)
            RowRead.Absent -> skipped(row, "the row was withdrawn since the plan")
            is RowRead.Unavailable -> skipped(row, "the row cannot be read now")
        }

    private suspend fun asItIsNow(row: UploadRow.Discovered, now: UploadRow, from: SendFrom): Located = when (now) {
        is UploadRow.Discovered -> Located.Ready(row, from)
        is UploadRow.Requested, is UploadRow.Completed -> skipped(row, "another uploader took it since the plan")
    }

    private suspend fun skipped(row: UploadRow.Discovered, why: String): Located =
        Located.Skipped.also { log.i("not creating", "why" of why, "key" of row.key) }
}
