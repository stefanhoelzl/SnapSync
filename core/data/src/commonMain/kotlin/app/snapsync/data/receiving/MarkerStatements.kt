package app.snapsync.data.receiving

import app.snapsync.data.receiving.MarkerStatements.changed
import app.snapsync.data.receiving.RowStatements.valid
import app.snapsync.data.receiving.db.DownloadStoreQueries
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.UnconfirmedImport
import app.snapsync.domain.store.GuardedWrite

// The guarded writes of an import's marker — the suppression handle — each reading whether it applied.

object MarkerStatements {
    /**
     * Settle [row] as imported against the marker it ALREADY holds, never a fresh one; answers whether the guard
     * matched. The `createdLocalId` guard is what makes a late completion safe: a marker cleared and re-imported under
     * a new one matches no row.
     */
    internal fun confirm(q: DownloadStoreQueries, row: UnconfirmedImport): GuardedWrite = changed(q) {
        confirmCreatedLocalId(valid(row.ref.sourceDeviceId), valid(row.ref.sourceAssetId), valid(row.createdLocalId))
    }

    /** Clear [row]'s marker — guarded on the row being unsettled and still carrying it; answers whether it matched. */
    internal fun clear(q: DownloadStoreQueries, row: UnconfirmedImport): GuardedWrite = changed(q) {
        clearCreatedLocalId(valid(row.ref.sourceDeviceId), valid(row.ref.sourceAssetId), valid(row.createdLocalId))
    }

    /** Record [created] as [ref]'s marker, leaving it pending; answers whether a row took it. */
    internal fun recordMarker(q: DownloadStoreQueries, ref: AssetRef, created: AssetId): GuardedWrite = changed(q) {
        recordCreatedLocalId(valid(created), valid(ref.sourceDeviceId), valid(ref.sourceAssetId))
    }

    /**
     * Run [write] and answer whether it changed a row, reading `changes()` inside the SAME transaction — so nothing
     * runs between the write and the question about it.
     */
    internal fun changed(
        q: DownloadStoreQueries,
        write: DownloadStoreQueries.() -> Unit,
    ): GuardedWrite = q.transactionWithResult {
        q.write()
        GuardedWrite.of(q.changedRows().executeAsOne())
    }
}
