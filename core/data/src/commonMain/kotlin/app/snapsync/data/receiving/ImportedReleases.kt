package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.held
import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.read
import app.snapsync.data.receiving.ImportedReleases.Companion.importedAsset
import app.snapsync.data.receiving.RowStatements.dropResources
import app.snapsync.data.receiving.RowStatements.refsOf
import app.snapsync.data.receiving.RowStatements.stagedPaths
import app.snapsync.data.receiving.db.SelectImportedHoldingBytes
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.ImportedAsset
import app.snapsync.domain.receiving.MintsImportedAsset
import app.snapsync.domain.receiving.StagedPath

/** What follows an import: an imported photo's staged bytes released. */
class ImportedReleases(private val store: DownloadStore) {

    /** Every imported photo whose staged bytes are still recorded — what a release reclaims. */
    fun holdingBytes(): DownloadRead<List<ImportedAsset>> = store.read { q ->
        q.selectImportedHoldingBytes().executeAsList().flatMap(::importedOf)
    }

    /**
     * Free [imported]'s staged bytes and drop its resource rows, so the store never records a staged path for a file
     * that is gone — which makes a release self-extinguishing. Answers how many files it freed.
     */
    suspend fun release(imported: ImportedAsset): DownloadRead<Int> = store.locked { released(imported) }

    /** [release], for a caller holding the store's lock. */
    internal suspend fun released(imported: ImportedAsset): DownloadRead<Int> =
        when (val paths = store.read { q -> stagedPaths(q, imported.ref) }) {
            is DownloadRead.Ok -> freed(imported, paths.value)
            is DownloadRead.Unavailable -> paths
        }

    private suspend fun freed(imported: ImportedAsset, paths: List<StagedPath>): DownloadRead<Int> {
        store.staging.release(paths)
        return store.read { q ->
            dropResources(q, imported.ref)
            paths.size
        }
    }

    companion object {
        private fun importedOf(row: SelectImportedHoldingBytes): List<ImportedAsset> =
            refsOf(row.sourceDeviceId.held() to row.sourceAssetId.held()).flatMap { ref ->
                row.createdLocalId.held().map { importedAsset(ref, it) }
            }

        /**
         * The one mint of an [ImportedAsset]: a photo the store has recorded as imported onto [created] — by an
         * import's own write, by the read of an imported row, or by an interrupted import's guarded settle.
         */
        @OptIn(MintsImportedAsset::class)
        internal fun importedAsset(ref: AssetRef, created: AssetId): ImportedAsset = ImportedAsset(ref, created)
    }
}
