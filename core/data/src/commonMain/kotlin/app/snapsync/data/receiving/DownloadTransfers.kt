package app.snapsync.data.receiving

import app.snapsync.data.backend.BackendExchange
import app.snapsync.data.backend.EntryPointLabel
import app.snapsync.data.mobiledata.MobileDataStore
import app.snapsync.data.receiving.MarkerStatements.clear
import app.snapsync.data.receiving.RowStatements.pending
import app.snapsync.data.time.WallClock
import app.snapsync.domain.receiving.FetchVerdict
import app.snapsync.domain.receiving.TransferSlots
import app.snapsync.domain.receiving.TransferTag
import app.snapsync.format.TimestampText
import app.snapsync.format.TransferTagText
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.Download
import app.snapsync.ports.StartResult
import app.snapsync.wire.api.Routes

/** One not-yet-staged resource to download: what names it, and where to fetch it. */
class PendingResource(val tag: TransferTag, val url: String) {
    /** The tag as the platform keeps it, which the queue and the window are keyed by. */
    val tagText: String = TransferTagText.of(tag)
}

/**
 * The platform's background downloads, as receiving keeps them: a queue drained through a bounded window
 * ([TransferSlots]) into the [Download] port. Not thread-safe on its own — the download store calls it only under its
 * own lock ([DownloadStore]), so the queue moves with the rows that say what is pending.
 *
 * The queue is keyed by tag, like the window: every read hands over its WHOLE pending snapshot, so a key is queued at
 * most once and never both queued and running. An appended queue doubled a backlog on a second read (SE2, S2 bench,
 * 2026-09-24: 136 transfers for 100 resources), and the stale copies held the window.
 */
class DownloadTransfers(
    private val download: Download,
    /** The networks a download started NOW may use — read as each one starts. */
    private val network: MobileDataStore,
    /** The version every request declares — the download redirect's too (`downloadResource`). */
    private val exchange: BackendExchange,
    /** When a download is queued, for the delivery record. */
    private val clock: WallClock,
) {
    private val queued = LinkedHashMap<String, PendingResource>()
    private val queuedBy = Routes.DownloadResource.HEADER_X_SNAPSYNC_QUEUED_BY
    private val running = LinkedHashSet<String>()

    /** Queue [pending], keeping a queued one's place with its fresher address, and start what the window holds. */
    internal suspend fun enqueue(pending: List<PendingResource>) {
        pending.filterNot { it.tagText in running }.forEach { queued[it.tagText] = it }
        pump()
    }

    /** [tag]'s transfer ended — finished, failed or cancelled: its slot is free, and the next queued one starts. */
    internal suspend fun freed(tag: String) {
        running.remove(tag)
        pump()
    }

    /**
     * Drop the queue and cancel EVERY transfer the session holds — this process's and any a relaunched process
     * inherited — and return once each is cancelled. Each still reports its end, which frees a slot already gone.
     */
    internal suspend fun cancelAll() {
        queued.clear()
        running.clear()
        download.cancelAll()
    }

    /**
     * Start what the window holds, in the order queued; one that does not start leaves its slot to the next.
     *
     * Walks a copy of the queued VALUES: each start removes its key, and a copy of the map's `entries` holds the live
     * entries, which Kotlin/Native refuses to read once the map changed (`ConcurrentModificationException`) — so on
     * iOS every pump started one transfer and threw, and a backlog downloaded one photo per wake.
     */
    private suspend fun pump() {
        queued.values.toList().asSequence().takeWhile {
            running.size < TransferSlots.MAX
        }.forEach { startNext(it) }
    }

    private suspend fun startNext(next: PendingResource) {
        queued.remove(next.tagText)
        started(next, FetchVerdict.of(next.url))
    }

    /** An unfetchable address stays pending, not failed: a later read plans it again. */
    private suspend fun started(next: PendingResource, verdict: FetchVerdict) = when (verdict) {
        FetchVerdict.Fetchable -> started(next, start(next))
        FetchVerdict.Unfetchable ->
            log.w("an unfetchable download address is skipped", "resource" of next.tag.resourceKey)
    }

    private suspend fun start(next: PendingResource): StartResult =
        download.start(next.url, exchange.transferHeaders() + queueing(), next.tagText, network.transferNetwork())

    /**
     * The delivery record's facts of a download's start (decision record `changes/delivery-record`, D2): when it is
     * handed to the transfer service and the entry point that did so — the session fixes the headers now.
     */
    private suspend fun queueing(): Map<String, String> =
        mapOf(Routes.DownloadResource.HEADER_X_SNAPSYNC_QUEUED to TimestampText.format(clock.now())) +
            EntryPointLabel.current()?.let { mapOf(queuedBy to it) }.orEmpty()

    private suspend fun started(next: PendingResource, result: StartResult) = when (result) {
        StartResult.Started -> running.add(next.tagText).let { }
        StartResult.NotStarted ->
            log.w("a download was not started; it stays pending", "resource" of next.tag.resourceKey)
    }
}

private val log = Log("DownloadTransfers")
