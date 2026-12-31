package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.held
import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.read
import app.snapsync.data.receiving.ImportedReleases.Companion.importedAsset
import app.snapsync.data.receiving.MarkerStatements.clear
import app.snapsync.data.receiving.MarkerStatements.confirm
import app.snapsync.data.receiving.RowStatements.refsOf
import app.snapsync.data.receiving.RowStatements.stagedPaths
import app.snapsync.domain.receiving.AssetPresence
import app.snapsync.domain.receiving.ImportHere
import app.snapsync.domain.receiving.ImportedAsset
import app.snapsync.domain.receiving.InterruptedImportVerdict
import app.snapsync.domain.receiving.UnconfirmedImport
import app.snapsync.domain.store.GuardedWrite

/**
 * The imports a dead process left unconfirmed, adjudicated — settled, cleared or left — through a write guarded on the
 * marker each was decided for.
 */
class InterruptedImports(private val store: DownloadStore, private val releases: ImportedReleases) {

    /** Rows whose asset was created but whose import was never confirmed — adjudicated, never imported again. */
    fun unconfirmed(): DownloadRead<List<UnconfirmedImport>> = store.read { q ->
        q.selectUnconfirmedAssets { device, asset, created -> Triple(device.held(), asset.held(), created.held()) }
            .executeAsList()
            .flatMap { (device, asset, created) ->
                refsOf(
                    device to asset,
                ).flatMap { ref -> created.map { UnconfirmedImport(ref, it) } }
            }
    }

    /**
     * Adjudicate [row] against what the library answered ([presence]), under the lock: whether its import runs
     * HERE now, and what its staged bytes say, are read with the decision, and the verdict is applied through a write
     * GUARDED on the marker it was computed for — the completion settles rows from the platform's queue holding no
     * lock, and an unguarded write to a row that moved on would strip or overwrite a live suppression handle.
     */
    suspend fun adjudicate(row: UnconfirmedImport, presence: AssetPresence): DownloadRead<Adjudicated> = store.locked {
        when (val paths = store.read { q -> stagedPaths(q, row.ref) }) {
            is DownloadRead.Ok -> adjudicated(
                row,
                InterruptedImportVerdict.of(
                    presence,
                    ImportHere.of(row.ref, store.claims.refs),
                    store.staging.evidence(paths.value),
                ),
            )
            is DownloadRead.Unavailable -> paths
        }
    }

    private suspend fun adjudicated(
        row: UnconfirmedImport,
        verdict: InterruptedImportVerdict,
    ): DownloadRead<Adjudicated> = when (val write = applied(row, verdict)) {
        is DownloadRead.Ok -> DownloadRead.Ok(Adjudicated(verdict, write.value))
        is DownloadRead.Unavailable -> write
    }

    private suspend fun applied(row: UnconfirmedImport, verdict: InterruptedImportVerdict): DownloadRead<GuardedWrite> =
        when (verdict) {
            InterruptedImportVerdict.Settle -> settled(row, store.read { q -> confirm(q, row) })
            InterruptedImportVerdict.Clear -> store.read { q -> clear(q, row) }
            InterruptedImportVerdict.Leave -> DownloadRead.Ok(GuardedWrite.LANDED)
        }

    /** Only past the guard: releasing the bytes of a row that moved on would delete what a live import reads. */
    private suspend fun settled(
        row: UnconfirmedImport,
        confirmed: DownloadRead<GuardedWrite>,
    ): DownloadRead<GuardedWrite> = when (confirmed) {
        is DownloadRead.Ok -> guarded(row, confirmed)
        is DownloadRead.Unavailable -> confirmed
    }

    private suspend fun guarded(
        row: UnconfirmedImport,
        confirmed: DownloadRead.Ok<GuardedWrite>,
    ): DownloadRead<GuardedWrite> = when (confirmed.value) {
        GuardedWrite.LANDED -> releasedAfter(confirmed, importedAsset(row.ref, row.createdLocalId))
            .also { store.claims.release(row.ref) }
        GuardedWrite.MISSED -> confirmed
    }

    /** The [confirmed] write's answer once [imported]'s bytes are freed, or that they could not be. */
    private suspend fun releasedAfter(
        confirmed: DownloadRead<GuardedWrite>,
        imported: ImportedAsset,
    ): DownloadRead<GuardedWrite> = when (val freed = releases.released(imported)) {
        is DownloadRead.Ok -> confirmed
        is DownloadRead.Unavailable -> freed
    }
}

/** What adjudication did: the [verdict], and what its guarded [write] came to (missed: the row moved on). */
class Adjudicated(val verdict: InterruptedImportVerdict, val write: GuardedWrite)
