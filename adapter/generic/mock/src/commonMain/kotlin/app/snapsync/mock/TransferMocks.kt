package app.snapsync.mock

import app.snapsync.entry.BeforeListen
import app.snapsync.entry.HandlerSlot
import app.snapsync.format.DestinationPathText
import app.snapsync.inbound.Completion
import app.snapsync.inbound.CompositionOnly
import app.snapsync.levers.CreatedJob
import app.snapsync.levers.DownloadSessionLevers
import app.snapsync.levers.DownloadSessionView
import app.snapsync.levers.QueueChange
import app.snapsync.levers.StartedDownload
import app.snapsync.levers.TransferEnd
import app.snapsync.levers.UploadQueueLevers
import app.snapsync.levers.UploadQueueView
import app.snapsync.levers.UploadSessionLevers
import app.snapsync.levers.UploadSessionView
import app.snapsync.levers.WorldEvent
import app.snapsync.ports.ChangeOutcome
import app.snapsync.ports.CompletedDownload
import app.snapsync.ports.CreateOutcome
import app.snapsync.ports.Download
import app.snapsync.ports.DownloadHandlers
import app.snapsync.ports.EndedUploadJob
import app.snapsync.ports.FileArea
import app.snapsync.ports.FileResult
import app.snapsync.ports.Files
import app.snapsync.ports.FinishedDownload
import app.snapsync.ports.FinishedTransfer
import app.snapsync.ports.GalleryResourceHandle
import app.snapsync.ports.OfferedUploadJob
import app.snapsync.ports.OsUploadJob
import app.snapsync.ports.OsUploadJobHandle
import app.snapsync.ports.OsUploadQueue
import app.snapsync.ports.SessionDrain
import app.snapsync.ports.SessionRelaunch
import app.snapsync.ports.StartResult
import app.snapsync.ports.Transfer
import app.snapsync.ports.TransferFailure
import app.snapsync.ports.TransferHandle
import app.snapsync.ports.TransferHandlers
import app.snapsync.ports.TransferNetwork
import app.snapsync.ports.TransferOutcome
import app.snapsync.ports.TransferSession
import app.snapsync.ports.TransferSource
import app.snapsync.ports.UploadTarget
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Instant

// The operating system's background transfers (`docs/testing.md`, "Mocks"): what it holds for the app survives the
// app's process — the upload jobs, the download session's transfers — and the operator plays the network by finishing
// them. Each is held to the transfer contract its real adapters satisfy (`OsUploadQueueContract`, `TransferSessionContract`,
// `DownloadContract`).

/**
 * The network an OS transfer crosses: the request's [url] and [headers], answered with an HTTP status — or `null` when
 * no answer came back at all.
 */
fun interface UploadNetwork {
    suspend fun put(url: String, headers: Map<String, String>, bytes: ByteArray): Int?

    /** The same request, its connection dropped once [arrived] bytes of its body had arrived: no answer came back. */
    suspend fun cut(url: String, headers: Map<String, String>, arrived: Long): Unit =
        throw UnsupportedOperationException("this network carries whole requests only")
}

/** Told what a transfer system records: the work the app hands it, and how each transfer ended. */
fun interface TransferWatcher {
    fun told(event: WorldEvent.Transfer)
}

/**
 * One job the queue was asked to create: the [job] it names — what its destination names, `<assetId>/<role>` — and the
 * type it declared.
 */
class CreatedUpload(val job: String, val contentType: String)

/**
 * The OS's name for a job made towards [url]: the asset and role its destination names (`<assetId>/<role>`, the byte
 * route's last two segments) — the request is all a job queue keeps of what the job is for.
 */
internal fun jobNameOf(url: String): String = DestinationPathText.of(url).path.split('/').takeLast(2).joinToString("/")

/**
 * The PhotoKit tier's upload-job queue: jobs the operating system holds between the app's cycles, presented in its two
 * sets. It decides nothing — which ledger row a job belongs to and what its end means are the data layer's.
 *
 * - `create` enqueues a PENDING job and answers `CREATED`, unless the in-flight cap is reached (`LIMIT_EXCEEDED`), the
 *   create is set to fail, or the resource is not this platform's handle (`FAILED`) — the in-memory library's
 *   [InMemoryResource], as a device's is a PhotoKit resource. [acceptsAnyHandle] is the launch-time adapters' queue on
 *   a device whose photo library is REAL: it takes the resource a real library hands over and moves no bytes of it — a
 *   mocked queue's request carries placeholder bytes to the mocked backend.
 * - A job is named by its destination ([jobNameOf]): the OS keeps no tag.
 * - The operator's `completeJob` performs the job's own request over [network]: a `2xx` makes it terminal-succeeded,
 *   any other status fails it with that status, and no answer fails it with [TransferFailure("network")].
 * - `failJob` fails a job with a chosen error. A first failure is offered for its single free retry; a failure after
 *   it is presented as terminal and handed back for re-creation.
 * - While [restricted] — the device on mobile data, a hotspot or under Low Data Mode — the OS performs NO job, whatever
 *   its request's network rule (measured on the SE2, iOS 26.6.2, 2026-10-03: PhotoKit held a job on a hotspot and in
 *   Low Data Mode with no rule set): `completeJob` leaves it pending.
 */
class UploadQueueMock(
    internal val network: UploadNetwork,
    private val acceptsAnyHandle: Boolean = false,
    internal val restricted: () -> Boolean,
) {
    /** Where a job stands with the played OS. */
    internal enum class JobState { PENDING, SUCCEEDED, FAILED }

    internal class Job(val contentType: String, val resource: GalleryResourceHandle, var target: UploadTarget) :
        OsUploadJobHandle {
        val name: String get() = jobNameOf(target.url)
        var state: JobState = JobState.PENDING
        var failure: TransferFailure? = null
        var retriedOnce: Boolean = false

        /** Whether the OS presents the job with its destination; PhotoKit has presented one with none. */
        var addressed: Boolean = true
        val destinationUrl: String? get() = target.url.takeIf { addressed }
    }

    // The app creates and settles jobs from its thread while the operator plays the OS from another: the jobs, and
    // each job's state, are only touched under this lock — never across the network.
    private val lock = mockLock()

    internal fun <T> locked(block: () -> T): T = lock.locked(block)

    internal val jobs = mutableListOf<Job>()
    internal val created = mutableListOf<CreatedUpload>()

    @Volatile internal var jobLimit = Int.MAX_VALUE

    @Volatile internal var failCreate = false

    /** How many more changes of each kind the queue refuses ([UploadQueueLevers.refuse]). */
    private val refusals = mutableMapOf<QueueChange, Int>()

    internal fun refuse(change: QueueChange, times: Int) = locked { refusals[change] = times }

    /** The refusal an operator armed for [change], spent — or `null`. */
    private fun refused(change: QueueChange): ChangeOutcome.Refused? = locked {
        val left = refusals[change] ?: return@locked null
        if (left > 1) refusals[change] = left - 1 else refusals -= change
        ChangeOutcome.Refused(null, "refused by an operator's fault")
    }

    /** Who is told each job the app creates — the control channel's event stream, or no one. */
    @Volatile private var watcher: TransferWatcher = TransferWatcher {}

    /** Tells [listener] each job the app creates, as it creates it (`docs/testing.md`, "How a test waits"). */
    fun watch(listener: TransferWatcher) {
        watcher = listener
    }

    private val face: OsUploadQueue = Face()

    /** The port face: one for every process, as the OS holds one queue for the app. */
    internal inner class Face : OsUploadQueue {
        override suspend fun retryOffered(): List<OfferedUploadJob> = locked {
            jobs.filter { it.state == JobState.FAILED && !it.retriedOnce }
                .map { OfferedUploadJob(it, it.destinationUrl, it.contentType) }
        }

        override suspend fun terminals(): List<EndedUploadJob> = locked { jobs.mapNotNull { it.ended() } }

        override suspend fun retry(job: OfferedUploadJob, target: UploadTarget): ChangeOutcome {
            val j = job.handle as? Job ?: return ChangeOutcome.Refused(null, "not this queue's job")
            refused(QueueChange.RETRY)?.let { return it }
            locked {
                j.retriedOnce = true
                j.target = target
                j.state = JobState.PENDING
                j.failure = null
            }
            return ChangeOutcome.Applied
        }

        /** Only a job this queue presented is owed an acknowledgement; another is refused, as PhotoKit refuses it. */
        override suspend fun acknowledge(job: OsUploadJob): ChangeOutcome {
            refused(QueueChange.ACKNOWLEDGE)?.let { return it }
            val ended = locked { (job.handle as? Job)?.takeIf { jobs.remove(it) } }
                ?: return ChangeOutcome.Refused(null, "not this queue's job")
            watcher.told(WorldEvent.UploadJobEnded(ended.name, ended.end()))
            return ChangeOutcome.Applied
        }

        override suspend fun create(resource: GalleryResourceHandle, target: UploadTarget): CreateOutcome {
            if (failCreate) return CreateOutcome.FAILED
            if (resource !is InMemoryResource && !acceptsAnyHandle) return CreateOutcome.FAILED
            val contentType = target.headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
                ?: "application/octet-stream"
            val job = locked {
                if (jobs.size >= jobLimit) return@locked null
                Job(contentType, resource, target).also {
                    jobs.add(it)
                    created.add(CreatedUpload(it.name, contentType))
                }
            } ?: return CreateOutcome.LIMIT_EXCEEDED
            watcher.told(WorldEvent.UploadJobCreated(job.name))
            return CreateOutcome.CREATED
        }
    }

    /** A process's face — the same queue for every process, as the OS holds one for the app. */
    fun port(): OsUploadQueue = face

    val operator: UploadQueueOperator = UploadQueueOperator(this)

    /** The queue as the operating system holds it now — what the operator reads, and the played OS's record. */
    fun view(): UploadQueueView = locked {
        UploadQueueView(
            live = jobs.map { it.name },
            created = created.map { CreatedJob(it.job, it.contentType) },
            jobLimit = jobLimit.takeIf { it != Int.MAX_VALUE },
            failingCreate = failCreate,
        )
    }

    /** How an acknowledged job ended: as it settled, or cancelled when the app let it go before the OS ran it. */
    private fun Job.end(): TransferEnd = when (state) {
        JobState.SUCCEEDED -> TransferEnd.DELIVERED
        JobState.FAILED -> TransferEnd.failed(failure?.detail ?: "failed")
        JobState.PENDING -> TransferEnd.CANCELLED
    }

    /** This job as the OS presents it once it ended, or `null` while it has not: a first failure is offered, not ended. */
    private fun Job.ended(): EndedUploadJob? = when (state) {
        JobState.PENDING -> null
        JobState.SUCCEEDED -> EndedUploadJob.Landed(this, destinationUrl, contentType)
        JobState.FAILED -> EndedUploadJob.NotLanded(this, destinationUrl, contentType, resource).takeIf { retriedOnce }
    }
}

/** The operating system's side of the upload-job queue, played: it performs, fails and caps jobs. */
class UploadQueueOperator internal constructor(private val mock: UploadQueueMock) : UploadQueueLevers {
    override suspend fun jobLimit(limit: Int?) {
        mock.jobLimit = limit?.coerceAtLeast(0) ?: Int.MAX_VALUE
    }

    override suspend fun failCreate(on: Boolean) {
        mock.failCreate = on
    }

    override suspend fun refuse(change: QueueChange, times: Int?) {
        val count = times ?: 1
        require(count > 0) { "times must be positive, was $count" }
        mock.refuse(change, count)
    }

    override suspend fun misaddressed(job: String, url: String?) = mock.locked {
        val held = requireNotNull(mock.jobs.firstOrNull { it.name == job }) { "the queue holds no job '$job'" }
        when (url) {
            null -> held.addressed = false
            else -> held.target = UploadTarget(url, held.target.headers, held.target.network)
        }
    }

    override suspend fun queue(): UploadQueueView = mock.view()

    /**
     * The OS performs a pending job's request over the network, and the job settles on the answer — unless the device is
     * on a restricted network, where the OS holds every job (see [UploadQueueMock]) and this leaves it pending. Every
     * live job's, by their names ([jobNameOf]), when [job] is `null`.
     */
    override suspend fun completeJob(job: String?) {
        (job?.let(::listOf) ?: mock.locked { mock.jobs.map { it.name } }).forEach { complete(it) }
    }

    private suspend fun complete(job: String) {
        val (j, target) = mock.locked {
            mock.jobs.firstOrNull { it.name == job && it.state == UploadQueueMock.JobState.PENDING }?.let { it to it.target }
        } ?: return
        if (mock.restricted()) return
        val status = mock.network.put(target.url, target.headers, TRANSFERRED_BYTES)
        mock.locked { settle(j, status) }
    }

    private fun settle(j: UploadQueueMock.Job, status: Int?) {
        when {
            status == null -> {
                j.state = UploadQueueMock.JobState.FAILED
                j.failure = TransferFailure("network")
            }
            status in SUCCESS -> j.state = UploadQueueMock.JobState.SUCCEEDED
            else -> {
                j.state = UploadQueueMock.JobState.FAILED
                j.failure = TransferFailure("http:$status")
            }
        }
    }

    /** A pending job fails with a chosen [error], driving the real retry chain next cycle. */
    override suspend fun failJob(job: String, error: String) = mock.locked {
        val j = mock.jobs.firstOrNull { it.name == job && it.state == UploadQueueMock.JobState.PENDING } ?: return@locked
        j.state = UploadQueueMock.JobState.FAILED
        j.failure = TransferFailure(error)
    }

    private companion object {
        val SUCCESS = 200..299

        /** A minimal JPEG: the mocked photos carry no bytes, and no backend reads these back. */
        val TRANSFERRED_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
    }
}

/**
 * The app uploader's background transfer session, as the operating system holds it — a `URLSession`'s shape: it sends a
 * FILE, holds at most [LIVE_CAP] live transfers (`LIMIT_EXCEEDED` beyond), offers no free retry, and reports each
 * transfer's end the moment it happens through its handlers ([TransferHandlers.onFinished]). The transfers are the
 * OS's, so they outlive a process: a relaunched app's handlers hear their ends.
 *
 * The operator plays the OS's network ([UploadSessionOperator.complete]): a transfer lands on [network] as the
 * backend's byte route receives it, and its answer is reported to the process that registered last. A transfer whose
 * request keeps it off the device's current network ([held]) is not performed: it stays live
 * until the network allows it.
 *
 * A transfer sends its file's bytes as they were when it was created, from its first byte on — the session takes its
 * own copy of the file, as `URLSession` does — read through [read]; a file it cannot read sends filler.
 */
class UploadSessionMock(
    internal val network: UploadNetwork,
    /** Whether the device's network holds a transfer created under this rule. */
    internal val held: (TransferNetwork) -> Boolean,
    /** The bytes at a platform path the app hands a transfer — the device's own disk — or `null` where it holds none. */
    private val read: (path: String) -> ByteArray?,
) {
    /**
     * One live transfer — [from] is the first byte of its file it sends (a resumed upload sends the rest), and [bytes]
     * what it sends: the file's rest as it was created, or `null` for filler.
     */
    internal class Live(
        val tag: String,
        val target: UploadTarget,
        val from: Long = 0,
        val bytes: ByteArray? = null,
    ) : TransferHandle

    // The app creates transfers from its thread while the operator lands them from another; never held across the
    // network or a call into the app's handlers.
    private val lock = mockLock()

    internal fun <T> locked(block: () -> T): T = lock.locked(block)

    internal val handlers = HandlerSlot<TransferHandlers>("TransferSession", BeforeListen.Thrown)

    @Volatile internal var handbacks = 0

    /**
     * Whether the session lives in the app's process, as Android's does ([UploadSessionLevers.inProcess]): no transfer
     * outlives the process that started it.
     */
    @Volatile internal var inProcess = false

    /** Whether every transfer fails before `create` has answered ([UploadSessionLevers.failAtOnce]). */
    @Volatile internal var failsAtOnce = false

    /** The live transfers the session holds before `create` answers `LIMIT_EXCEEDED` ([UploadSessionLevers.transferLimit]). */
    @Volatile internal var transferLimit = LIVE_CAP

    /** The drain reports the session has made — the count a relaunch is told it arrived after. */
    @Volatile internal var drains = 0
    internal val live = mutableListOf<Live>()
    internal val created = mutableListOf<String>()

    /** Who is told each transfer the app creates — the control channel's event stream, or no one. */
    @Volatile private var watcher: TransferWatcher = TransferWatcher {}

    /** Tells [listener] each transfer the app creates, and each one's end, as it happens (`docs/testing.md`, "How a test waits"). */
    fun watch(listener: TransferWatcher) {
        watcher = listener
    }

    internal fun ended(key: String, outcome: TransferEnd) = watcher.told(WorldEvent.SessionTransferEnded(key, outcome))

    fun port(): TransferSession = Face()

    /** The port face a process is handed. */
    internal inner class Face : TransferSession {
        /**
         * Android's in-process session — streaming a library item straight from MediaStore — also sends a library
         * resource; a background `URLSession` sends files only. Read as the process composes, as the session it is.
         */
        override val takesResources: Boolean = inProcess

        override val endsWithTheProcess: Boolean get() = inProcess

        /**
         * The process listens. In a session that lives in the process ([inProcess]), a transfer still live was the
         * previous process's, and ended with it: each is reported failed now, as the Android adapter reports its
         * journal's orphans.
         */
        @CompositionOnly
        override fun inbound(handlers: TransferHandlers) {
            this@UploadSessionMock.handlers.set(handlers)
            if (!inProcess) return
            val orphans = locked { live.map { it.tag }.also { live.clear() } }
            orphans.forEach { tag ->
                watcher.told(WorldEvent.SessionTransferEnded(tag, TransferEnd.failed(ENDED_WITH_THE_PROCESS)))
                handlers.onFinished.deliver(FinishedTransfer(tag, TransferFailure(ENDED_WITH_THE_PROCESS)))
            }
        }

        override suspend fun create(source: TransferSource, target: UploadTarget, tag: String): CreateOutcome {
            if (source !is TransferSource.File && !(takesResources && source is TransferSource.Resource)) {
                return CreateOutcome.FAILED
            }
            val accepted = locked {
                (live.size < transferLimit).also { room ->
                    if (room) {
                        val file = source as? TransferSource.File
                        val bytes = file?.let { read(it.path) }?.let { all ->
                            all.copyOfRange(file.from.coerceIn(0L, all.size.toLong()).toInt(), all.size)
                        }
                        live += Live(tag, target, file?.from ?: 0, bytes)
                        created += tag
                    }
                }
            }
            if (!accepted) return CreateOutcome.LIMIT_EXCEEDED
            watcher.told(WorldEvent.SessionTransferCreated(tag))
            if (failsAtOnce) failed(tag)
            return CreateOutcome.CREATED
        }

        /** The end first, then the transfer gone — the Android adapter's order. */
        private fun failed(tag: String) {
            watcher.told(WorldEvent.SessionTransferEnded(tag, TransferEnd.failed(NO_NETWORK)))
            handlers.require("a transfer's end").onFinished.deliver(FinishedTransfer(tag, TransferFailure(NO_NETWORK)))
            locked { live.removeAll { it.tag == tag } }
        }

        override suspend fun live(): List<Transfer> =
            locked { live.map { Transfer(it, it.tag) } }

        /** A cancelled transfer ends, and its end is reported like any other — as the platform's delegate does. */
        override suspend fun cancel(transfer: Transfer) {
            val live = transfer.handle as? Live ?: return
            if (locked { this@UploadSessionMock.live.remove(live) }) {
                watcher.told(WorldEvent.SessionTransferEnded(live.tag, TransferEnd.CANCELLED))
                handlers.orNull("a cancelled transfer's end", BeforeListen.Dropped)
                    ?.onFinished?.deliver(FinishedTransfer(live.tag, TransferFailure(CANCELLED)))
            }
        }
    }

    /** Transfers a force-quit cancelled, whose ends iOS reports only when a process next brings the session up. */
    internal val cancelledByForceQuit = mutableListOf<String>()

    /**
     * The member force-quit the app: iOS cancels the session's transfers, and is never relaunched for them. Their ends
     * are reported late — as `NSURLErrorCancelled` (`-999`), when the app next brings the session up ([adopted]) —
     * measured on the SE2 (decision record `2026-09-16-scope-stranded-repair`, "Force-quit mid-transfer").
     */
    fun forceQuit() {
        locked {
            cancelledByForceQuit += live.map { it.tag }
            live.clear()
        }
    }

    /**
     * The app opened after a force-quit brings the session up: each transfer the force-quit cancelled is reported ended,
     * cancelled, to the process now listening — which uploads its photo again.
     */
    fun adopted() {
        val registered = handlers.orNull("a force-quit's cancelled transfers", BeforeListen.Dropped) ?: return
        val ended = locked { cancelledByForceQuit.toList().also { cancelledByForceQuit.clear() } }
        ended.forEach { tag -> registered.onFinished.deliver(FinishedTransfer(tag, TransferFailure(CANCELLED))) }
    }

    val operator: UploadSessionOperator = UploadSessionOperator(this)

    /** The session as the operating system holds it now — what the operator reads, and the played OS's record. */
    fun view(): UploadSessionView = locked { UploadSessionView(live.map { it.tag }, created.toList(), handbacks) }

    /**
     * The live transfer tagged [tag] put back as an earlier build started it — its target as [rewritten] by that build —
     * since the operating system holds a transfer across an update. The inspector's hand, told to no one. Answers
     * whether such a transfer was live.
     */
    fun startedEarlier(tag: String, rewritten: (UploadTarget) -> UploadTarget): Boolean = locked {
        val i = live.indexOfFirst { it.tag == tag }
        if (i >= 0) live[i] = Live(tag, rewritten(live[i].target), live[i].from, live[i].bytes)
        i >= 0
    }

    /**
     * The operating system relaunches the app for this session's events, handing [completion] — the played OS's
     * delivery (the `os` service), never an operator's: a live completion does not cross the channel. The ends of transfers that
     * landed while no process ran were reported as they happened, so the drain report follows at once.
     */
    fun handBack(completion: Completion) {
        val registered = handlers.require("a hand-back")
        registered.onBackgroundEvents.handle(SessionRelaunch(drains), completion)
        handbacks++
        registered.onEventsDrained.deliver(SessionDrain(++drains))
    }

    internal companion object {
        /** The live transfers a session holds before `create` answers `LIMIT_EXCEEDED` — the iOS adapter's cap. */
        const val LIVE_CAP = 4

        /** The failure an in-process transfer ends with when its process does — the Android adapter's. */
        const val ENDED_WITH_THE_PROCESS = "cancelled"

        /** The failure a transfer ends with on a device without a network. */
        const val NO_NETWORK = "network"
    }
}

class UploadSessionOperator internal constructor(private val mock: UploadSessionMock) : UploadSessionLevers {
    override suspend fun session(): UploadSessionView = mock.view()

    override suspend fun inProcess(on: Boolean) {
        mock.inProcess = on
    }

    override suspend fun failAtOnce(on: Boolean) {
        mock.failsAtOnce = on
    }

    override suspend fun transferLimit(limit: Int?) {
        mock.transferLimit = limit ?: UploadSessionMock.LIVE_CAP
    }

    /**
     * The OS performs the live transfer tagged [key] — every live one when `null` — over the network, and reports its
     * end to the process that registered last — at once, as a running app's session delegate hears it.
     */
    override suspend fun complete(key: String?) {
        (key?.let(::listOf) ?: mock.locked { mock.live.map { it.tag } }).forEach { key ->
            performed(key) { target, bytes -> mock.network.put(target.url, target.headers, bytes) }
        }
    }

    /** Cut after its last byte, a request arrived whole: only its answer is lost. */
    override suspend fun cutOff(key: String, arrived: Long?) = performed(key) { target, bytes ->
        if (arrived == null || arrived >= bytes.size) {
            mock.network.put(target.url, target.headers, bytes)
        } else {
            mock.network.cut(target.url, target.headers, arrived)
        }
        null
    }

    /** The live transfer tagged [key] performed by [request], which answers its status, and its end reported. */
    private suspend fun performed(key: String, request: suspend (UploadTarget, ByteArray) -> Int?) {
        val transfer = mock.locked { mock.live.firstOrNull { it.tag == key } } ?: return
        if (mock.held(transfer.target.network)) return
        val bytes = transfer.bytes
            ?: TRANSFERRED_BYTES.copyOfRange(transfer.from.toInt().coerceIn(0, FILE_SIZE), FILE_SIZE)
        val status = request(transfer.target, bytes)
        mock.locked { mock.live.remove(transfer) }
        val failure = when {
            status == null -> TransferFailure("network")
            status in 200..299 -> null
            else -> TransferFailure("http:$status")
        }
        mock.ended(transfer.tag, failure?.let { TransferEnd.failed(it.detail) } ?: TransferEnd.DELIVERED)
        mock.handlers.require("a transfer's end").onFinished.deliver(FinishedTransfer(transfer.tag, failure))
    }

    private companion object {
        /**
         * Every mocked file's bytes: the mocked photos carry none of their own, and no backend reads these back — a JPEG's
         * markers, then filler, long enough that a transfer from a byte on sends a measurable rest.
         */
        const val FILE_SIZE = 8_192
        val TRANSFERRED_BYTES = ByteArray(FILE_SIZE).also {
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()).copyInto(it)
        }
    }
}

/**
 * Where the operating system leaves a finished transfer's bytes: writes [bytes] as a temporary file at [path] in the
 * app's private area and answers the platform path the finish hands the app, which the app adopts from.
 */
fun interface TemporaryFiles {
    fun leave(path: String, bytes: ByteArray): String

    companion object {
        /** Temporary files on [files]' private area — the device's own disk, real or mocked. */
        fun on(files: Files): TemporaryFiles = TemporaryFiles { path, bytes ->
            files.write(FileArea.PRIVATE, path, bytes)
            (files.locate(FileArea.PRIVATE, path) as? FileResult.Ok)?.value ?: "temp:/$path"
        }
    }
}

/**
 * The app's background download session: the transfers the operating system holds for it survive the process, and
 * their completions reach whichever process registered last. A finished transfer's bytes are left as a temporary file
 * through [temporaryFiles], whose platform path the finish hands the app; with none, the path names nothing.
 *
 * The finish mirrors the real `URLSession` delegate, including the ordering the integrity check depends on: the facts
 * and a temporary file, then the completion, whether or not anything went wrong — which is what frees the window slot.
 */
class DownloadSessionMock(
    private val temporaryFiles: TemporaryFiles? = null,
    /** Whether the queue refuses, as it is asked, a URL it cannot fetch — Android's `DownloadManager` takes http(s) only. */
    private val refusesUnfetchable: Boolean = false,
    /** Whether a URL a parser cannot read — an IPv6 host never closed — is refused as it is asked, as iOS's `NSURL` does. */
    private val refusesMalformed: Boolean = false,
    /** Whether the device's network holds a transfer started under this rule. */
    internal val held: (TransferNetwork) -> Boolean,
    /**
     * What the member who uploaded a transfer's bytes would have stored, given what the transfer brought: sealed under
     * an encrypted event's key, as every member's upload is (the encrypted file format, `docs/architecture.md`), or
     * `null` for the bytes unchanged. The device's world answers it ([EventKeyLedger]), never the app.
     */
    private val stored: (description: String, bytes: ByteArray) -> ByteArray?,
    /** The device's clock, which a transfer's signed link is judged against. */
    private val now: () -> Instant?,
    /**
     * Until when the link a transfer started now is redirected to opens — the backend's signature
     * ([BackendMock.downloadLinkExpiry]), or `null` for a link that never expires.
     */
    private val linkExpiry: () -> Instant?,
) {

    /**
     * A transfer the session holds, until it finishes or is cancelled; [network] is the rule it was started under.
     * [linkExpires] is when the signed link the session followed its URL's redirect to stops opening: the session keeps
     * the redirect's target for the transfer, so a transfer performed after it fails.
     */
    class Started(
        val url: String,
        val description: String,
        val network: TransferNetwork = TransferNetwork.ANY,
        val linkExpires: Instant? = null,
    ) {
        @Volatile var cancelled: Boolean = false

        @Volatile var finished: Boolean = false
    }

    // The app starts and cancels from its thread while the operator finishes from another; never held across a call
    // into the app's handlers.
    private val lock = mockLock()

    internal fun <T> locked(block: () -> T): T = lock.locked(block)

    internal val started = mutableListOf<Started>()
    internal val handlers = HandlerSlot<DownloadHandlers>("Download", BeforeListen.Thrown)

    /** The drain reports the session has made — the count a relaunch is told it arrived after. */
    @Volatile internal var drains = 0

    @Volatile internal var current: Face? = null

    /** Who is told each download the app starts — the control channel's event stream, or no one. */
    @Volatile private var watcher: TransferWatcher = TransferWatcher {}

    /** Tells [listener] each download the app starts, and each one's end, as it happens (`docs/testing.md`, "How a test waits"). */
    fun watch(listener: TransferWatcher) {
        watcher = listener
    }

    internal fun ended(description: String, outcome: TransferEnd) =
        watcher.told(WorldEvent.DownloadEnded(description, outcome))

    internal inner class Face : Download {
        /** Whether this process has brought the session up — by starting, cancelling, or being handed its events. */
        @Volatile var realized: Boolean = false

        @CompositionOnly
        override fun inbound(handlers: DownloadHandlers) {
            this@DownloadSessionMock.handlers.set(handlers)
            current = this
        }

        override fun start(url: String, headers: Map<String, String>, tag: String, network: TransferNetwork): StartResult {
            realized = true
            if (url.isBlank()) return StartResult.NotStarted
            if (refusesUnfetchable && !url.startsWith("http://") && !url.startsWith("https://")) return StartResult.NotStarted
            if (refusesMalformed && '[' in url && ']' !in url) return StartResult.NotStarted
            locked { started += Started(url, tag, network, linkExpiry()) }
            watcher.told(WorldEvent.DownloadStarted(tag))
            return StartResult.Started
        }

        /** Cancels every transfer the session holds — a dead process's included — each completing with an error. */
        override suspend fun cancelAll() {
            realized = true
            val cancelled = locked { started.filterNot { it.cancelled }.onEach { it.cancelled = true } }
            cancelled.forEach {
                watcher.told(WorldEvent.DownloadEnded(it.description, TransferEnd.CANCELLED))
                registered().onCompleted.deliver(CompletedDownload(it.description, "cancelled"))
            }
        }
    }

    /** A process's face: a new process has brought the session up not yet. */
    fun port(): Download = Face()

    val operator: DownloadSessionOperator = DownloadSessionOperator(this)

    /** What a member uploaded as [bytes], as the storage holds it: sealed in an encrypted event. */
    internal fun storedOf(description: String, bytes: ByteArray?): ByteArray =
        (bytes ?: TEMP_BYTES).let { stored(description, it) ?: it }

    internal fun leaveTempFile(description: String, left: ByteArray): String {
        return temporaryFiles?.leave("download-tmp/${description.hashCode().toUInt()}", left) ?: "temp:/$description"
    }

    internal fun registered(): DownloadHandlers = handlers.require("a download session event")

    /** Whether the link [description]'s transfer follows has stopped opening, on the device's clock now. */
    internal fun linkExpired(description: String): Boolean {
        val at = now() ?: return false
        return locked { started.lastOrNull { it.description == description && !it.cancelled } }
            ?.linkExpires?.let { at > it } == true
    }

    /** The session as the operating system holds it now — what the operator reads, and the played OS's record. */
    fun view(): DownloadSessionView = locked {
        DownloadSessionView(
            up = current?.realized == true,
            started = started.map { it.view() },
            inFlight = inFlight().map { it.view() },
        )
    }

    /**
     * The in-flight transfer described [description] put back as an earlier build started it — under the description
     * and URL [rewritten] gives it, as that build did — since the operating system holds a transfer across an update.
     * The inspector's hand, told to no one. Answers whether such a transfer was in flight.
     */
    fun startedEarlier(description: String, rewritten: (Started) -> Started): Boolean = locked {
        val i = started.indexOfFirst { it.description == description && !it.cancelled && !it.finished }
        if (i >= 0) started[i] = rewritten(started[i])
        i >= 0
    }

    /** The transfers still awaiting a finish, de-duplicated by tag; under the lock. */
    internal fun inFlight(): List<Started> = started.filterNot { it.cancelled || it.finished }.distinctBy { it.description }

    private fun Started.view() = StartedDownload(url, description, cancelled, finished)

    /**
     * The operating system relaunches the app for this session's events, handing [completion] — the played OS's
     * delivery (the `os` service), never an operator's: a live completion does not cross the channel.
     */
    fun handBack(completion: Completion) {
        registered().onBackgroundEvents.handle(SessionRelaunch(drains), completion)
        current?.realized = true
    }

    companion object {
        /** An ordinary healthy transfer: `200`, no declared length. */
        val HEALTHY: TransferOutcome = TransferOutcome(statusCode = 200, expectedBytes = -1L, receivedBytes = 1_024L)

        /**
         * What a mocked download's temporary file holds: a 16×16 JPEG — real image bytes, so a launch whose adapters
         * keep the REAL photo library imports a mocked event photo as it imports any other (`docs/control-channel.md`,
         * "Launch-time adapters"). The in-memory library reads only their presence.
         */
        @OptIn(ExperimentalEncodingApi::class)
        private val TEMP_BYTES = Base64.decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABALDA4MChAODQ4SERATGCgaGBYWGDEjJR0oOjM9PDkzODdASFxOQERXRTc4UG1RV19iZ2hn" +
                "Pk1xeXBkeFxlZ2P/2wBDARESEhgVGC8aGi9jQjhCY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2Nj" +
                "Y2NjY2P/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAP/xAAUEAEAAAAAAAAAAAAAAAAAAAAA/8QAFAEB" +
                "AAAAAAAAAAAAAAAAAAAABf/EABQRAQAAAAAAAAAAAAAAAAAAAAD/2gAMAwEAAhEDEQA/AKABiz//2Q==",
        )
    }
}

/** The operating system's side of the download session, played: it finishes transfers and hands events back. */
class DownloadSessionOperator internal constructor(private val mock: DownloadSessionMock) : DownloadSessionLevers {
    override suspend fun downloads(): DownloadSessionView = mock.view()

    @OptIn(ExperimentalEncodingApi::class)
    override suspend fun finish(
        description: String?,
        status: Int?,
        expected: Long?,
        received: Long?,
        base64Bytes: String?,
        base64Stored: String?,
    ) {
        val outcome = if (status == null && expected == null && received == null) {
            DownloadSessionMock.HEALTHY
        } else {
            TransferOutcome(statusCode = status, expectedBytes = expected ?: -1L, receivedBytes = received ?: 0L)
        }
        val bytes = base64Bytes?.let { Base64.decode(it) }
        val stored = base64Stored?.let { Base64.decode(it) }
        val descriptions = description?.let(::listOf)
            ?: if (mock.current?.realized == true) mock.locked { mock.inFlight().map { it.description } } else emptyList()
        descriptions.forEach { finish(it, outcome, stored ?: mock.storedOf(it, bytes)) }
    }

    /**
     * A finish for [description], as the real delegate delivers one: the facts and a temporary file, then the
     * completion. A rejected [outcome] leaves the resource un-staged. The file holds [stored], what the storage held. A
     * transfer the device's network holds ([DownloadSessionMock.held]) does not finish: the OS would not run it. A
     * transfer whose signed link has stopped opening ([DownloadSessionMock.linkExpired]) is refused by the storage,
     * whatever the network would have brought: `403`.
     */
    internal fun finish(
        description: String,
        delivered: TransferOutcome = DownloadSessionMock.HEALTHY,
        stored: ByteArray = mock.storedOf(description, null),
    ) {
        val outcome = if (mock.linkExpired(description)) EXPIRED_LINK else delivered
        val runs = mock.locked {
            val held = mock.started.any { it.description == description && !it.cancelled && !it.finished && mock.held(it.network) }
            if (!held) mock.started.filter { it.description == description }.forEach { it.finished = true }
            !held
        }
        if (!runs) return
        val status = outcome.statusCode
        mock.ended(
            description,
            if (status == null || status in 200..299) TransferEnd.DELIVERED else TransferEnd.failed("http:$status"),
        )
        mock.registered().onFinished.deliver(
            FinishedDownload(description, outcome, mock.leaveTempFile(description, stored)),
        )
        mock.registered().onCompleted.deliver(CompletedDownload(description, null))
    }

    /** The session reports every event delivered (`urlSessionDidFinishEvents`). */
    override suspend fun reportEventsDrained() = drain()

    internal fun drain() {
        mock.registered().onEventsDrained.deliver(SessionDrain(++mock.drains))
    }

    private companion object {
        /** What the storage answers a transfer whose signed link has expired: `403`, and nothing of the photo. */
        val EXPIRED_LINK = TransferOutcome(statusCode = 403, expectedBytes = -1L, receivedBytes = 0L)
    }
}

/** What the platform says of a transfer it cancelled. */
private const val CANCELLED = "cancelled"
