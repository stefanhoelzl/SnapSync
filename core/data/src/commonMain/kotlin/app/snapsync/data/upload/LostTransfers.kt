package app.snapsync.data.upload

import app.snapsync.domain.event.EventId
import app.snapsync.domain.upload.LostUploads
import app.snapsync.domain.upload.TransferEnd
import app.snapsync.domain.upload.TransferLifetime
import app.snapsync.domain.upload.UploadRow
import app.snapsync.format.UploadKeyText
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.TransferSession

/**
 * **The requested rows whose transfer is gone, returned to needing a job** — nothing else would ever send them again:
 * a top-up creates only what needs a job, and the backend lists only what landed. A row's transfer is gone when
 * - it failed before the row was recorded ([EarlyEnds]), or
 * - the session's transfers end with the app's process ([TransferSession.endsWithTheProcess]) and it holds none for
 *   the row: every end was told by then, so one that left the row requested was lost.
 *
 * Where the operating system runs the transfers (iOS), a requested row with no live transfer proves nothing: its end
 * may still be on its way, or its job be the upload extension's, which this session does not see. There only the first
 * counts.
 */
class LostTransfers(
    private val session: TransferSession,
    private val rows: OwnUploadRows,
    private val create: SessionCreate,
    private val early: EarlyEnds,
    private val record: JobRecord,
) {
    private val log = Log("LostTransfers")

    /**
     * Return [event]'s rows whose transfer is gone — while no transfer is being made, so none is missed between its
     * making and its row's record, and no row returned here has been given a new one meanwhile.
     */
    suspend fun returned(event: EventId) = create.alone {
        when (val read = rows.rows(event)) {
            is RowsRead.Read -> returned(event, read.rows.filterIsInstance<UploadRow.Requested>())
            is RowsRead.Unavailable ->
                log.w("the upload rows could not be read — no lost upload returned", "detail" of read.detail)
        }
    }

    // The session is asked AFTER the rows were read: a transfer that ended in between has moved its row, which the
    // return — applying to a requested row only — then leaves alone.
    private suspend fun returned(event: EventId, requested: List<UploadRow.Requested>) {
        val lost = LostUploads.of(requested.mapTo(LinkedHashSet(), ::tag), early.failed(), live())
        requested.filter { tag(it) in lost.tags }.forEach { row ->
            log.i("an upload's transfer is gone — its row needs a job again", "key" of row.key)
            record.ended(event, row.key, TransferEnd.FAILED)
        }
    }

    /** The tags the session's transfers carry — `null` where a missing one proves nothing. */
    private suspend fun live(): Set<String>? = when (TransferLifetime.of(session.endsWithTheProcess)) {
        TransferLifetime.THE_PROCESS -> session.live().mapNotNullTo(HashSet()) { it.tag }
        TransferLifetime.THE_SYSTEM -> null
    }

    private fun tag(row: UploadRow.Requested): String = UploadKeyText.of(row.key)
}
