package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.read
import app.snapsync.data.receiving.MarkerStatements.changed
import app.snapsync.data.receiving.RowStatements.settledAmong
import app.snapsync.data.receiving.RowStatements.valid
import app.snapsync.data.receiving.db.DownloadStoreQueries
import app.snapsync.data.store.StoreWrite
import app.snapsync.domain.event.EventId
import app.snapsync.domain.receiving.AdoptedPhoto
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.store.GuardedWrite
import app.snapsync.format.TimestampText

/** What a recognition pass writes: the photos an earlier install received, recorded as their refs' imports. */
class RecognitionRecords(private val store: DownloadStore) {

    /** The refs among [refs] that are settled here — imported, or judged unimportable. */
    fun settled(refs: Collection<AssetRef>): DownloadRead<Set<AssetRef>> = store.read { q -> settledAmong(q, refs) }

    /**
     * Record every [adopted] photo as its ref's confirmed import, and as [event]'s, in ONE transaction, and answer the
     * refs recorded. A ref with no row gets one; a ref planned or staged but not yet imported is settled onto the
     * adopted photo instead of being imported again. A ref this process has CLAIMED for an import is never adopted
     * underneath it: that import's own marker settles it.
     */
    suspend fun adopt(event: EventId, adopted: Collection<AdoptedPhoto>): DownloadRead<Set<AssetRef>> = store.locked {
        store.read { q ->
            q.transactionWithResult {
                adopted.filterNot { it.ref in store.claims }.filter { adoptOne(q, event, it) == GuardedWrite.LANDED }
                    .mapTo(mutableSetOf()) { it.ref }
            }
        }
    }

    /**
     * Forget which photos belonged to every event's union but [event]'s, and every other membership's recognition — a
     * join's housekeeping (change `event-scoped-local-state`): every read names its event, so another event's refs
     * count for nothing. The per-photo rows, and with them every import marker, are untouched.
     */
    fun forgetOtherEvents(event: EventId): StoreWrite = written(
        store.read { q ->
            q.transaction {
                q.purgeEventRefsExcept(valid(event))
                q.purgeRecognisedExcept(valid(event))
            }
        },
    )

    /** A recorded adoption is [event]'s photo too. */
    private fun adoptOne(q: DownloadStoreQueries, event: EventId, photo: AdoptedPhoto): GuardedWrite =
        when (val adopted = adopted(q, photo)) {
            GuardedWrite.LANDED -> adopted.also {
                q.insertEventRef(valid(event), valid(photo.ref.sourceDeviceId), valid(photo.ref.sourceAssetId))
            }
            GuardedWrite.MISSED -> adopted
        }

    /** A planned ref is settled only when no fresh one was recorded: the second write waits for the first. */
    private fun adopted(q: DownloadStoreQueries, photo: AdoptedPhoto): GuardedWrite =
        when (val new = adoptedNew(q, photo)) {
            GuardedWrite.LANDED -> new
            GuardedWrite.MISSED -> adoptedPlanned(q, photo)
        }

    /** A ref with no row: recorded as imported onto the adopted photo. */
    private fun adoptedNew(q: DownloadStoreQueries, photo: AdoptedPhoto): GuardedWrite = changed(q) {
        adoptImported(
            valid(photo.ref.sourceDeviceId),
            valid(photo.ref.sourceAssetId),
            TimestampText.captureText(photo.captured),
            valid(photo.localId),
        )
    }

    /** A ref planned or staged but not yet imported — no marker, not settled: settled onto the adopted photo. */
    private fun adoptedPlanned(q: DownloadStoreQueries, photo: AdoptedPhoto): GuardedWrite = changed(q) {
        adoptPending(valid(photo.localId), valid(photo.ref.sourceDeviceId), valid(photo.ref.sourceAssetId))
    }

    private fun written(read: DownloadRead<Unit>): StoreWrite = when (read) {
        is DownloadRead.Ok -> StoreWrite.Written
        is DownloadRead.Unavailable -> StoreWrite.Failed(read.detail)
    }
}
