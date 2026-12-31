package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.downloadDatabase
import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.held
import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.read
import app.snapsync.data.receiving.ReceivedPhotos.Companion.receivedIn
import app.snapsync.data.receiving.ReceivedPhotos.Companion.receivedOf
import app.snapsync.data.receiving.ReceivedPhotos.Companion.recognised
import app.snapsync.data.receiving.ReceivedPhotos.Companion.recognitionOf
import app.snapsync.data.receiving.RowStatements.refsOf
import app.snapsync.data.receiving.db.DownloadDatabase
import app.snapsync.data.receiving.db.DownloadStoreQueries
import app.snapsync.data.store.StoreWrite
import app.snapsync.data.store.Stored
import app.snapsync.domain.event.EventId
import app.snapsync.domain.receiving.MintsRecognised
import app.snapsync.domain.receiving.ReceivedPhotoName
import app.snapsync.domain.receiving.Recognised
import app.snapsync.domain.receiving.RecognitionRecord
import app.snapsync.domain.sharing.Received
import app.snapsync.ports.Databases
import app.snapsync.ports.DbOpen
import app.snapsync.ports.DbResult
import app.snapsync.ports.OpenDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What every process reads of the photos this device RECEIVED through SnapSync — so that none of them is shared back
 * as the member's own: the suppression handles (each received photo's library asset), the mark token of each — which
 * keeps a copy the library holds under a new identity out too — and whether a membership's received photos have been
 * recognised. A read type only: neither implementation offers a write a sharing reader could reach.
 */
interface ReceivedPhotosRead {
    /**
     * Whether this process can read the store now. The upload cycle asks it once, after its admission, before it
     * touches anything: an older schema pauses the cycle, an unreadable store skips it.
     */
    suspend fun readiness(): ReceivedReadiness

    /**
     * Every received photo, by the library asset its import created and by its mark token. Never "none" from a store
     * it could not read.
     */
    suspend fun received(): ReceivedRead

    /** Whether [event]'s received photos have been recognised. Never "yes" from a store it could not read. */
    suspend fun recognition(event: EventId): RecognitionRead
}

/** Whether a process may read the received photos now. */
sealed interface ReceivedReadiness {
    data object Ready : ReceivedReadiness

    /** The store is at an older schema than this build's: the app has not run since the update. */
    data object OldSchema : ReceivedReadiness

    /** The store could not be read. [detail] is diagnostics only. */
    class Unavailable(val detail: String) : ReceivedReadiness
}

/** The received photos, or that the store could not say. */
sealed interface ReceivedRead {
    class Ok(val received: Received) : ReceivedRead

    class Unavailable(val detail: String) : ReceivedRead
}

/** Whether a membership's received photos have been recognised, as the store answered. */
sealed interface RecognitionRead {
    class Recognised(val evidence: app.snapsync.domain.receiving.Recognised) : RecognitionRead

    data object NotRecognised : RecognitionRead

    class Unavailable(val detail: String) : RecognitionRead
}

/**
 * The APP's received photos, over its read-write store: the reads, and the recognition record a recognition pass
 * writes (`changes/archive/2026-10-11-close-share-back-gaps`).
 */
class ReceivedPhotos(private val file: DownloadDatabaseFile) : ReceivedPhotosRead {

    /** Always ready: a read-write open creates and migrates, so this process never finds the store at an old schema. */
    override suspend fun readiness(): ReceivedReadiness = ReceivedReadiness.Ready

    override suspend fun received(): ReceivedRead = recorded()

    /** The received photos, for a delivery that must decide before it returns. */
    fun recorded(): ReceivedRead = receivedOf(file.execute(::receivedIn))

    override suspend fun recognition(event: EventId): RecognitionRead =
        recognitionOf(file.execute { q -> recognised(q, event) }, event)

    /**
     * Record that [event]'s received photos have been recognised: what a pass writes once it has READ the event's union
     * — never after a read that failed. The upload gate of both processes shares nothing before it.
     */
    suspend fun markRecognised(event: EventId): StoreWrite =
        written(file.execute { q -> q.markRecognised(Stored.Valid(event)).let { } })

    /**
     * Withdraw [event]'s recognition: the photos the app can see now include marked ones no pass has recognised, so
     * nothing of the membership may be shared until the next pass has.
     */
    fun withdrawRecognition(event: EventId): StoreWrite =
        written(file.execute { q -> q.unmarkRecognised(Stored.Valid(event)).let { } })

    /** The reads both the app's and the extension's view of the download store share. */
    companion object {
        /** The received photos: their library assets, and the mark token of each ref that holds or held one. */
        internal fun receivedIn(q: DownloadStoreQueries): Received = Received(
            handles = q.suppressedLocalIds().executeAsList().flatMapTo(mutableSetOf()) { it.held() },
            marks = q.receivedRefs { device, asset -> device.held() to asset.held() }.executeAsList()
                .flatMap(::refsOf)
                .mapTo(mutableSetOf(), ReceivedPhotoName::token),
        )

        internal fun recognised(q: DownloadStoreQueries, event: EventId): RecognitionRecord =
            RecognitionRecord.of(recorded = q.isRecognised(Stored.Valid(event)).executeAsOne())

        internal fun receivedOf(read: DbResult<Received>): ReceivedRead = when (read) {
            is DbResult.Ok -> ReceivedRead.Ok(read.value)
            is DbResult.Failed -> ReceivedRead.Unavailable(read.detail)
        }

        @OptIn(MintsRecognised::class)
        internal fun recognitionOf(read: DbResult<RecognitionRecord>, event: EventId): RecognitionRead = when (read) {
            is DbResult.Ok -> when (read.value) {
                RecognitionRecord.RECORDED -> RecognitionRead.Recognised(Recognised(event))
                RecognitionRecord.NOT_RECORDED -> RecognitionRead.NotRecognised
            }
            is DbResult.Failed -> RecognitionRead.Unavailable(read.detail)
        }
    }

    private fun written(result: DbResult<Unit>): StoreWrite = when (result) {
        is DbResult.Ok -> StoreWrite.Written
        is DbResult.Failed -> StoreWrite.Failed(result.detail)
    }
}

/**
 * The upload EXTENSION's received photos: the store opened **read-only** — it never creates, migrates or writes it,
 * because it may run before an updated app has. What it finds decides the cycle: no store is nothing received (the
 * cycle runs); an older schema pauses it — running without suppression would upload received photos back; an
 * unopenable one is "I could not look". Opened on first use and kept only once open; every other answer is asked again
 * next time, so a store the app creates or migrates meanwhile is seen at once.
 */
class ReceivedPhotosReader(private val databases: Databases) : ReceivedPhotosRead {
    private val lock = Mutex()
    private var opened: OpenDatabase? = null

    override suspend fun readiness(): ReceivedReadiness = when (val found = found()) {
        is Found.Open, Found.Missing -> ReceivedReadiness.Ready
        Found.OldSchema -> ReceivedReadiness.OldSchema
        is Found.Failed -> ReceivedReadiness.Unavailable(found.detail)
    }

    override suspend fun received(): ReceivedRead = when (val found = found()) {
        is Found.Open -> receivedOf(found.read(::receivedIn))
        Found.Missing -> ReceivedRead.Ok(Received.NOTHING)
        Found.OldSchema -> ReceivedRead.Unavailable(OLDER_SCHEMA)
        is Found.Failed -> ReceivedRead.Unavailable(found.detail)
    }

    override suspend fun recognition(event: EventId): RecognitionRead = when (val found = found()) {
        is Found.Open -> recognitionOf(found.read { q -> recognised(q, event) }, event)
        // No store: the app has run no recognition on this device.
        Found.Missing -> RecognitionRead.NotRecognised
        Found.OldSchema -> RecognitionRead.Unavailable(OLDER_SCHEMA)
        is Found.Failed -> RecognitionRead.Unavailable(found.detail)
    }

    private suspend fun found(): Found = lock.withLock {
        when (val open = opened) {
            null -> opening()
            is OpenDatabase -> Found.Open(open)
        }
    }

    private fun opening(): Found = when (
        val open = databases.open(
            DOWNLOADS_DB_NAME,
            DownloadDatabase.Schema,
            readOnly = true,
        )
    ) {
        is DbOpen.Opened -> Found.Open(open.database.also { opened = it })
        DbOpen.Missing -> Found.Missing
        DbOpen.OldSchema -> Found.OldSchema
        is DbOpen.Failed -> Found.Failed(open.detail)
    }

    private sealed interface Found {
        class Open(private val database: OpenDatabase) : Found {
            fun <T> read(statements: (DownloadStoreQueries) -> T): DbResult<T> =
                database.execute { statements(downloadDatabase(it).downloadStoreQueries) }
        }

        data object Missing : Found

        data object OldSchema : Found

        class Failed(val detail: String) : Found
    }

    private companion object {
        const val OLDER_SCHEMA = "older schema than this build's"
    }
}
