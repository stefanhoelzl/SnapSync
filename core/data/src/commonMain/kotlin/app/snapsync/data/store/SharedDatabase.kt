package app.snapsync.data.store

import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.snapsync.data.store.SharedDatabase.Companion.sharedDatabaseOver
import app.snapsync.data.store.db.AssetMark
import app.snapsync.data.store.db.EventAlbum
import app.snapsync.data.store.db.EventCheck
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.data.store.db.LedgerRow
import app.snapsync.data.store.db.Membership
import app.snapsync.data.store.db.PendingLeave
import app.snapsync.data.store.db.UploadedManifest
import app.snapsync.domain.store.LegacyProgress
import app.snapsync.ports.Databases
import app.snapsync.ports.DbResult

/**
 * The shared database's file — runtime identity (`docs/architecture.md`, "On-device layout (iOS)"): a device holds it.
 */
const val LEDGER_DB_NAME: String = "ledger.db"

/** One record's legacy home, as `legacyImport` names it once its rows are in the shared database. */
enum class LegacySource(val key: String) {
    MEMBERSHIP("membership"),
    MANIFEST("manifest"),
    PENDING_LEAVES("pendingLeaves"),
    ALBUM("album"),
    CHECKS("checks"),
}

/**
 * The app's one-time copy of the shared records' legacy homes into the open database — a shim (`LegacyRecords`,
 * `PENDING_CLEANUPS.md`): the store runs it once per process, right after the app's open. A failure it answers fails
 * the open; a source that fails alone stays pending.
 */
interface LegacyCopy {
    fun copyInto(db: OwnedDatabase.Opened<LedgerDatabase>): DbResult<Unit>
}

/** The extension's, which never copies a legacy home: it only asks the database whether the app has. */
object NoLegacyCopy : LegacyCopy {
    override fun copyInto(db: OwnedDatabase.Opened<LedgerDatabase>): DbResult<Unit> = DbResult.Ok(Unit)
}

/** Whether the shared database's records can be read now. */
sealed interface SharedRecordsReadiness {
    /** Every record lives in the database. */
    data object Ready : SharedRecordsReadiness

    /** Some record is still in its legacy file or key: the app copies it on its next run. */
    data object LegacyPending : SharedRecordsReadiness

    /** The database cannot be opened or read now (a locked device). [detail] is diagnostics only. */
    data class Unavailable(val detail: String) : SharedRecordsReadiness
}

/**
 * **`ledger.db` for this process** (`docs/architecture.md`, "Data and cross-process") — the one database
 * both processes open read-write, holding the upload rows AND the small records they share: the membership, the
 * uploaded manifest, the pending leaves, the event albums and the event checks. One owner per process, so every class
 * over it shares one open, and one consistency domain — SQLite's transactions — covers them all.
 *
 * Opened on first use and kept only once open ([OwnedDatabase]). [legacy] is the app's one-time copy of the records'
 * older homes (files and Preferences keys), run once per process right after the open; the extension passes
 * [NoLegacyCopy] and only asks [readiness] — it never reads a legacy file.
 */
class SharedDatabase(databases: Databases, legacy: LegacyCopy) {
    private val owned = object : OwnedDatabase<LedgerDatabase>(databases, LEDGER_DB_NAME, LedgerDatabase.Schema) {
        override fun over(driver: SqlDriver) = sharedDatabaseOver(driver)

        override fun prepared(database: Opened<LedgerDatabase>): DbResult<Unit> =
            legacy.copyInto(database)
    }

    /** Runs [statements] on the database: a failed open or a failed statement is [DbResult.Failed]. */
    fun <T> execute(statements: (LedgerDatabase) -> T): DbResult<T> = owned.execute(statements)

    /** That the shared database changed, in this process or the other. */
    val changes: StoreChanges get() = owned.changes

    /**
     * Whether the records can be read here: [SharedRecordsReadiness.LegacyPending]
     * until the app has copied every legacy source — the extension then pauses rather than read a table that is not
     * authoritative yet — and [SharedRecordsReadiness.Unavailable] when the database cannot be read.
     */
    fun readiness(): SharedRecordsReadiness =
        when (val imported = execute { it.legacyImportQueries.selectImported().executeAsList().toSet() }) {
            is DbResult.Ok -> readinessOf(imported.value)
            is DbResult.Failed -> SharedRecordsReadiness.Unavailable(imported.detail)
        }

    private fun readinessOf(imported: Set<String>): SharedRecordsReadiness =
        when (LegacyProgress.of(LegacySource.entries.map { it.key }, imported)) {
            LegacyProgress.COMPLETE -> SharedRecordsReadiness.Ready
            LegacyProgress.PENDING -> SharedRecordsReadiness.LegacyPending
        }

    companion object {
        /**
         * The generated database over [driver] with its column adapters wired — the one place that knows each encoding.
         */
        fun sharedDatabaseOver(driver: SqlDriver): LedgerDatabase = LedgerDatabase(
            driver,
            assetMarkAdapter = AssetMark.Adapter(assetIdAdapter = AssetIdColumnAdapter),
            eventAlbumAdapter = EventAlbum.Adapter(
                eventIdAdapter = EventIdColumnAdapter,
                albumLocalIdAdapter = EventAlbumIdColumnAdapter,
                filledAdapter = AlbumFillColumnAdapter,
            ),
            eventCheckAdapter = EventCheck.Adapter(eventIdAdapter = EventIdColumnAdapter),
            ledgerRowAdapter = LedgerRow.Adapter(
                assetIdAdapter = AssetIdColumnAdapter,
                stateAdapter = EnumColumnAdapter(),
            ),
            membershipAdapter = Membership.Adapter(
                eventIdAdapter = EventIdColumnAdapter,
                minPhotoDateAdapter = CaptureCutoffColumnAdapter,
                startsAtAdapter = EventStartColumnAdapter,
                endsAtAdapter = EventEndColumnAdapter,
                maxPhotoDateAdapter = CaptureCeilingColumnAdapter,
                deletesAtAdapter = DeletesAtColumnAdapter,
                directionAdapter = EnumColumnAdapter(),
                saveToAlbumAdapter = AlbumChoiceColumnAdapter,
                openUntilAdapter = OpenUntilColumnAdapter,
            ),
            pendingLeaveAdapter = PendingLeave.Adapter(eventIdAdapter = EventIdColumnAdapter),
            uploadedManifestAdapter = UploadedManifest.Adapter(
                eventIdAdapter = EventIdColumnAdapter,
                declarationAdapter = EnumColumnAdapter(),
            ),
        )
    }
}
