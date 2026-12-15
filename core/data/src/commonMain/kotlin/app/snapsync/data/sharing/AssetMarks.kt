package app.snapsync.data.sharing

import app.snapsync.data.store.SharedDatabase
import app.snapsync.data.store.Stored
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.receiving.ReceivedMark
import app.snapsync.ports.DbResult

/**
 * **The mark record** — what each photo's primary filename says of the SnapSync mark, kept where reading the name is a
 * resource read (an iPhone's library: ~3.45 ms a photo, measured SE2), so a photo's name is read at most once (decision
 * record `changes/keep-received-copies-out`, D5). A photo's original filename never changes for its id, so a recorded
 * answer stays true; the join clears the record with the event-scoped rows
 * ([app.snapsync.data.upload.UploadRowsReset]). Both processes read and write it.
 */
class AssetMarks(private val db: SharedDatabase) {

    /** The recorded marks among [ids] — an id never recorded is absent — or that the record could not be read. */
    fun of(ids: Set<AssetId>): DbResult<Map<AssetId, ReceivedMark>> = db.execute { database ->
        ids.chunked(MAX_IDS_PER_QUERY).flatMap { chunk ->
            database.assetMarkQueries.selectMarks(chunk.map { Stored.Valid(it) }) { asset, token ->
                listOfNotNull(asset.value).map { it to (token?.let(ReceivedMark::Marked) ?: ReceivedMark.Unmarked) }
            }.executeAsList().flatten()
        }.toMap()
    }

    /** Record the names [marks] read, in one transaction — an unread one is no answer and is left out. */
    fun record(marks: Map<AssetId, ReceivedMark>): DbResult<Unit> = db.execute { database ->
        database.assetMarkQueries.transaction {
            marks.forEach { (asset, mark) ->
                when (mark) {
                    is ReceivedMark.Marked -> database.assetMarkQueries.recordMark(Stored.Valid(asset), mark.token)
                    ReceivedMark.Unmarked -> database.assetMarkQueries.recordMark(Stored.Valid(asset), null)
                    ReceivedMark.Unread -> Unit
                }
            }
        }
    }

    private companion object {
        /** Under SQLite's bound-variable limit on every platform build. */
        const val MAX_IDS_PER_QUERY = 500
    }
}
