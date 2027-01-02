package app.snapsync.levers

import kotlinx.rpc.annotations.Rpc
import kotlinx.rpc.descriptor.serviceDescriptorOf
import kotlinx.rpc.internal.utils.ExperimentalRpcApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The operating system's background transfers, as an operator plays them (`docs/control-channel.md`, "Typed services"):
// the upload-job queue the OS-driven extension creates jobs on, the app uploader's transfer session, and the download
// session. Nothing lands until the operator lands it, so each is a hold a test releases.

/**
 * **The upload-job queue's operator face** — the operating system's PhotoKit queue, played: it caps, fails and performs
 * the jobs the extension creates. A job is named by what its destination names, `<assetId>/<role>`.
 */
@Rpc
interface UploadQueueLevers {
    /** The in-flight cap: `create` answers `LIMIT_EXCEEDED` at or above [limit]; omitted, there is none. */
    suspend fun jobLimit(limit: Int? = null)

    /** Whether `create` answers `FAILED`, as for an unusable payload. */
    suspend fun failCreate(on: Boolean)

    /**
     * The OS performs [job]'s request over the network — omitted, every live job's — and each settles on the answer:
     * a `2xx` succeeds it, any other status or no answer fails it. On a restricted network the OS performs none.
     */
    suspend fun completeJob(job: String? = null)

    /** A pending [job] fails with [error] — what the OS says of it (`network`, `http:503`); nothing reads it but logs. */
    suspend fun failJob(job: String, error: String)

    /**
     * The next [times] (omitted: one) changes of [change] the app asks of the queue are refused, and change nothing —
     * as PhotoKit answers a `performChanges` that failed, by an error and no exception. Which errors it gives for a job
     * it did present was never measured: the contract holds it only to refusing one it never did.
     */
    suspend fun refuse(change: QueueChange, times: Int? = null)

    /**
     * The OS presents [job], from here on, under the destination [url] — a job no build that runs now created, so one
     * whose address it cannot read as its own — or, omitted, under none at all, as PhotoKit's `destination` can be nil.
     */
    suspend fun misaddressed(job: String, url: String? = null)

    /** The queue as the operating system holds it now. */
    suspend fun queue(): UploadQueueView

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<UploadQueueLevers>(
        UploadQueueLevers::class,
        "upload-queue",
        setOf(LeverNeed.UPLOAD_QUEUE_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** A change the app asks of the upload-job queue for a job it presented ([UploadQueueLevers.refuse]). */
@Serializable
enum class QueueChange {
    /** Re-pointing an offered retry. */
    @SerialName("retry")
    RETRY,

    /** Acknowledging a presented job. */
    @SerialName("acknowledge")
    ACKNOWLEDGE,
}

/** The upload-job queue: its [live] jobs (in flight, or ended and not yet acknowledged), and every one [created]. */
@Serializable
data class UploadQueueView(
    val live: List<String>,
    /** In order; a retried chain shows as a repeated name. */
    val created: List<CreatedJob>,
    /** The in-flight cap, or `null` for none. */
    val jobLimit: Int?,
    val failingCreate: Boolean,
)

/** A job the queue created: the [job] its destination names and the type it declared. */
@Serializable
data class CreatedJob(val job: String, val contentType: String)

/**
 * **The app uploader's transfer session's operator face** — the operating system's background `URLSession`, played: it
 * lands the transfers the app hands it, each end reported to the app as it happens. A transfer is named by its tag, the
 * upload key.
 */
@Rpc
interface UploadSessionLevers {
    /**
     * The OS performs the live transfer tagged [key] — omitted, every live one — and reports each end to the app. A
     * transfer the device's network holds is not performed.
     */
    suspend fun complete(key: String? = null)

    /**
     * The live transfer tagged [key] loses its connection once [arrived] bytes of what it sends have reached the
     * storage — omitted, all of them, and only the answer is lost — and its end, failed, is reported to the app. What
     * the storage keeps of it is the backend's: the mocked one only.
     */
    suspend fun cutOff(key: String, arrived: Long? = null)

    /** The session as the operating system holds it now. */
    suspend fun session(): UploadSessionView

    /**
     * Whether the session lives in the app's own process, as Android's does — there is no transfer daemon to finish an
     * upload for a process that is gone. A durable fact of the platform. Where it is so, a process that ends takes its
     * live transfers with it, and the next process hears each one ended, failed, as it starts listening — the Android
     * adapter's journal of the transfers it started.
     */
    suspend fun inProcess(on: Boolean)

    /**
     * Whether every transfer the app starts from here on fails before the session has even answered that it started, as
     * one does on an Android phone without a network.
     */
    suspend fun failAtOnce(on: Boolean)

    /**
     * How many live transfers the session holds: `create` answers `LIMIT_EXCEEDED` at or above [limit] — `0`, a session
     * that takes none; omitted, the platform's own cap.
     */
    suspend fun transferLimit(limit: Int? = null)

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<UploadSessionLevers>(
        UploadSessionLevers::class,
        "upload-session",
        setOf(LeverNeed.UPLOAD_SESSION_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** The app uploader's session: the keys still [live], every transfer [created], and the relaunches it handed back. */
@Serializable
data class UploadSessionView(
    val live: List<String>,
    /** In order; a re-created failure shows as a repeated key. */
    val created: List<String>,
    val handbacks: Int,
)

/**
 * **The download session's operator face** — the operating system's background download session, played: it finishes
 * the transfers the app started and reports its events drained. A transfer is named by its description, the tag the
 * app started it under.
 */
@Rpc
interface DownloadSessionLevers {
    /**
     * The OS finishes [description]'s transfer — omitted, every in-flight one, and none while this launch has not
     * brought its session up — as the real delegate does: the facts and a temporary file, then the completion.
     *
     * With no [status], [expected] or [received] it is a healthy `200`; otherwise it answered [status] (`null`: none),
     * declaring [expected] bytes (`null`: no length) and bringing [received] (`null`: none) — a rejected answer leaves
     * the resource un-staged. The file holds [base64Bytes], decoded, when given — the operator choosing what the
     * transfer brought, a real motion photo, say — and a minimal JPEG otherwise; in an encrypted event they are what the
     * member sealed. [base64Stored] is instead the very bytes the storage holds, sealed or not, so a stored file that is
     * damaged, or sealed under another key, can be brought. A transfer the device's network holds does not finish.
     */
    suspend fun finish(
        description: String? = null,
        status: Int? = null,
        expected: Long? = null,
        received: Long? = null,
        base64Bytes: String? = null,
        base64Stored: String? = null,
    )

    /** The session reports every event delivered (`urlSessionDidFinishEvents`). */
    suspend fun reportEventsDrained()

    /** The session as the operating system holds it now. */
    suspend fun downloads(): DownloadSessionView

    @OptIn(ExperimentalRpcApi::class)
    companion object : LeverService<DownloadSessionLevers>(
        DownloadSessionLevers::class,
        "download-session",
        setOf(LeverNeed.DOWNLOADS_MOCKED),
        { serviceDescriptorOf() },
    )
}

/** The download session: whether this launch brought it [up], every transfer [started], and those still [inFlight]. */
@Serializable
data class DownloadSessionView(
    val up: Boolean,
    /** Cancelled and finished ones included. */
    val started: List<StartedDownload>,
    /** Awaiting a finish, one per description. */
    val inFlight: List<StartedDownload>,
)

/** A transfer the app started: from [url], under its [description]. */
@Serializable
data class StartedDownload(val url: String, val description: String, val cancelled: Boolean, val finished: Boolean)
