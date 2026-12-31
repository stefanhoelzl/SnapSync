package app.snapsync.application.upload

import app.snapsync.application.EntryPointCall
import app.snapsync.data.backend.EntryPointLabel
import app.snapsync.data.sharing.AdmittedPhotos
import app.snapsync.data.store.StoreWrite
import app.snapsync.data.upload.RecentWalk
import app.snapsync.data.upload.WalkRecord
import app.snapsync.domain.event.EventId
import app.snapsync.domain.sharing.SettlingLook
import app.snapsync.domain.upload.RowsAdded
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log

private val log = Log("RecordWalk")

/**
 * **Record what a walk found** ([WalkOutcome]): the departed rows withdrawn first — a photo that left is never
 * listed by the pass that saw it go — then the bare rows' detail filled and the new resources recorded as needing a
 * job, each in one transaction. It creates no job: the rows it recorded are the next top-up's work, and what the walk
 * read is handed to that top-up ([RecentWalk]), so they are sent from the resources in hand. What it admitted is the
 * status's total ([AdmittedPhotos]): a photo counts from the walk that first sees it — a library-change wake's, a
 * push's — not only from the next opening's count. A walk that read nothing leaves the total as it was.
 */
class RecordWalk(
    private val walk: WalkRecord,
    private val recent: RecentWalk,
    private val admitted: AdmittedPhotos,
) {
    @EntryPointCall
    suspend operator fun invoke(event: EventId, walked: WalkOutcome): RecordedWalk {
        val diff = walked.diff
        logged("withdrawn", diff.departed.size, walk.withdraw(event, diff.departed))
        logged("filled", diff.bare.size, walk.backfill(event, diff.bare))
        logged("recorded", diff.fresh.size, walk.discover(event, diff.fresh, EntryPointLabel.current()))
        val added = RowsAdded.of(diff.fresh)
        when (added) {
            RowsAdded.SOME -> recent.put(walked.handles)
            RowsAdded.NONE -> Unit
        }
        walked.admitted?.let(admitted::counted)
        return RecordedWalk(added, walked.look)
    }

    private suspend fun logged(what: String, count: Int, written: StoreWrite) = when (written) {
        StoreWrite.Written -> log.i("walk rows written", "what" of what, "rows" of count)
        is StoreWrite.Failed -> log.w(
            "walk rows not written",
            "what" of what,
            "rows" of count,
            "detail" of written.detail,
        )
    }
}

/**
 * What a walk recorded: whether it [added] rows — a top-up is due at once when it did — and the [look] it was, which a
 * publish after it settles on.
 */
class RecordedWalk(val added: RowsAdded, val look: SettlingLook)
