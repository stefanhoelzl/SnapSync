package app.snapsync.data.upload

import app.snapsync.data.mobiledata.MobileDataStore
import app.snapsync.domain.event.EventId
import app.snapsync.domain.upload.TransferEnd
import app.snapsync.domain.upload.UploadKey
import app.snapsync.format.UploadKeyText
import app.snapsync.ports.CreateOutcome
import app.snapsync.ports.GalleryResourceHandle
import app.snapsync.ports.TransferSession
import app.snapsync.ports.TransferSource
import app.snapsync.ports.UploadTarget
import app.snapsync.scheduling.Exclusion
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * **A session transfer made, and its row recorded requested, in one step** a cancellation cannot split: a transfer the
 * session made is recorded before the pass can end, or the next top-up would make it again. It goes over the network
 * the member's mobile-data choice allows, read at each create. A transfer that ended before its row was recorded told
 * its end too early for the row to take it ([EarlyEnds]): a landing is recorded here, right after.
 */
class SessionCreate(
    private val session: TransferSession,
    private val network: MobileDataStore,
    private val record: JobRecord,
    private val early: EarlyEnds,
    private val hold: TransferHold,
) {
    /** Held from a transfer's making until its row is recorded, and by [alone] for what must see both or neither. */
    private val making = Exclusion("transfer making")

    /** [upload] sent from [source] with [headers]. */
    suspend fun made(upload: SessionUpload, source: TransferSource, headers: Map<String, String>): Made =
        withContext(NonCancellable) {
            making.alone { recorded(upload, source, headers) }
        }

    /** [work] while no transfer is being made. */
    suspend fun <T> alone(work: suspend () -> T): T = making.alone { work() }

    private suspend fun recorded(upload: SessionUpload, source: TransferSource, headers: Map<String, String>): Made {
        val target = UploadTarget(upload.request.url, headers, network.transferNetwork())
        early.making(upload.tag)
        hold.starting(upload.tag)
        val outcome = session.create(source, target, upload.tag)
        unmade(upload.tag, outcome)
        val answer = record.created(upload.event, upload.key, outcome, upload.request.destination)
        early(upload)
        return Made(outcome, answer)
    }

    /** A transfer the session did not make has no end to come, so what was held for it is given up now. */
    private fun unmade(tag: String, outcome: CreateOutcome): Unit = when (outcome) {
        CreateOutcome.CREATED -> Unit
        CreateOutcome.LIMIT_EXCEEDED, CreateOutcome.FAILED -> hold.ended(tag)
    }

    /** The end [upload]'s transfer came to before its row was recorded, if any. */
    private fun early(upload: SessionUpload): Unit = when (val end = early.recorded(upload.tag)) {
        null -> Unit
        is TransferEnd -> settled(upload, end)
    }

    /** A landing is recorded; a failure stays held, for whoever returns its row. */
    private fun settled(upload: SessionUpload, end: TransferEnd): Unit = when (end) {
        TransferEnd.LANDED -> record.ended(upload.event, upload.key, end).let { }
        TransferEnd.FAILED -> Unit
    }
}

/** What the session answered a create, and what recording that answer came to. */
class Made(val outcome: CreateOutcome, val answer: CreateAnswer)

/** One row's upload as the session tier makes it: into [event], [key]'s bytes from [handle], as [request] says. */
class SessionUpload(
    val event: EventId,
    val key: UploadKey,
    val handle: GalleryResourceHandle,
    val request: BuiltRequest,
) {
    /** The tag its transfer carries — its key, so the session's report names the row. */
    val tag: String = UploadKeyText.of(key)
}
