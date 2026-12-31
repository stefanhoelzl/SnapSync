package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.held
import app.snapsync.data.receiving.RowStatements.refsOf
import app.snapsync.data.receiving.RowStatements.stagedRows
import app.snapsync.data.receiving.RowStatements.valid
import app.snapsync.data.receiving.db.DownloadStoreQueries
import app.snapsync.data.receiving.db.SelectPendingResources
import app.snapsync.data.receiving.db.SelectResourcesForAsset
import app.snapsync.data.store.Stored
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.SenderFilename
import app.snapsync.domain.receiving.StagedPath
import app.snapsync.domain.receiving.StagedResource
import app.snapsync.domain.receiving.StillWaiting
import app.snapsync.domain.receiving.TransferTag
import app.snapsync.format.StagedPathText

// The download store's row statements, as the classes over `DownloadStore` run them inside one `execute`.

/** A photo's staged resource rows, as one import takes them. */
internal sealed interface StagedRows {
    /** Every staged path the rows record. */
    val paths: List<StagedPath>

    /** These rows and the next: [row], staged at [path], with the sender filename parsed from it. */
    fun with(row: SelectResourcesForAsset, path: StagedPath, name: SenderFilename?): StagedRows

    /** Every row names its sender filename. */
    class Named(val resources: List<StagedResource>) : StagedRows {
        override val paths: List<StagedPath> get() = resources.map { it.stagedPath }

        override fun with(row: SelectResourcesForAsset, path: StagedPath, name: SenderFilename?): StagedRows =
            when (name) {
                null -> Unnamed(paths + path)
                is SenderFilename ->
                    Named(resources + StagedResource(row.resourceKey, row.role, row.contentType, name, path))
            }
    }

    /** A row names no sender filename: the photo cannot be imported. */
    class Unnamed(override val paths: List<StagedPath>) : StagedRows {
        override fun with(row: SelectResourcesForAsset, path: StagedPath, name: SenderFilename?): StagedRows =
            Unnamed(paths + path)
    }
}

object RowStatements {
    /** [value] as the id column holds it. */
    internal fun <T : Any> valid(value: T): Stored<T> = Stored.Valid(value)

    /** The ref a row's two id columns spell, or none when either spells no id. */
    internal fun refsOf(ids: Pair<List<DeviceId>, List<AssetId>>): List<AssetRef> =
        ids.first.flatMap { device -> ids.second.map { asset -> AssetRef(device, asset) } }

    /**
     * The refs among [refs] settled here — imported, or judged unimportable. One read of every settled ref, filtered
     * here:
     * the table holds only the unions of the events this device joined, and binding a list of key PAIRS is awkward.
     */
    internal fun settledAmong(
        q: DownloadStoreQueries,
        refs: Collection<AssetRef>,
    ): Set<AssetRef> = refs.toSet().let { wanted ->
        q.selectSettledRefs { device, asset -> device.held() to asset.held() }.executeAsList()
            .flatMap(::refsOf)
            .filterTo(mutableSetOf()) { it in wanted }
    }

    /** Whether anything waits to download or import. */
    internal fun waiting(q: DownloadStoreQueries): StillWaiting = StillWaiting.of(
        toDownload = q.selectPendingResources().executeAsList().size,
        toImport = q.selectImportableAssets().executeAsList().size,
    )

    /**
     * The staged resources of [ref], to hand to one library import — [StagedRows.Unnamed] when one of them names no
     * sender
     * filename. Only a row an earlier build planned from a union that served an empty name could (change
     * `a-received-photo-always-has-a-sender-filename`), and such a photo has no name to arrive under.
     */
    internal fun stagedRows(q: DownloadStoreQueries, ref: AssetRef): StagedRows =
        q.selectResourcesForAsset(valid(ref.sourceDeviceId), valid(ref.sourceAssetId)).executeAsList()
            .mapNotNull { row -> row.stagedPath?.let { row to StagedPath(it) } }
            .fold<_, StagedRows>(StagedRows.Named(emptyList())) { rows, (row, path) ->
                rows.with(row, path, SenderFilename.parse(row.originalFilename))
            }

    /** The staged paths [ref]'s resource rows record. */
    internal fun stagedPaths(q: DownloadStoreQueries, ref: AssetRef): List<StagedPath> = stagedRows(q, ref).paths

    /** Drop [ref]'s resource rows — its bytes released. */
    internal fun dropResources(q: DownloadStoreQueries, ref: AssetRef) {
        q.deleteResourcesForAsset(valid(ref.sourceDeviceId), valid(ref.sourceAssetId))
    }

    /** The not-yet-staged resources of every photo not settled — the download work queue. */
    internal fun pending(q: DownloadStoreQueries): List<PendingResource> =
        q.selectPendingResources().executeAsList().flatMap(::pendingOf)

    private fun pendingOf(row: SelectPendingResources): List<PendingResource> =
        refsOf(row.sourceDeviceId.held() to row.sourceAssetId.held()).map { ref ->
            PendingResource(TransferTag(ref, row.resourceKey, StagedPathText.folderOf(row.eventId)), row.url)
        }

    /** Mark [tag]'s resource as sent to the platform — the in-flight marker the status line's arrow pulses on. */
    internal fun markEnqueued(q: DownloadStoreQueries, tag: TransferTag) {
        q.markResourceEnqueued(valid(tag.ref.sourceDeviceId), valid(tag.ref.sourceAssetId), tag.resourceKey)
    }
}
