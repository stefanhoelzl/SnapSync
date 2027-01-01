package app.snapsync.ports

/**
 * The operating system's queue of upload jobs that send a library resource's own bytes — PhotoKit's upload jobs. The
 * OS performs each job, offers a first failure once for its free retry, and presents every job that ended until it is
 * acknowledged. Thin: which ledger row a job belongs to and what its end means are the upload services'.
 */
interface OsUploadQueue : Port {
    /** Make a job sending [resource]'s bytes to [target]. */
    suspend fun create(resource: GalleryResourceHandle, target: UploadTarget): CreateOutcome

    /** The first failures the OS offers for their one free retry. */
    suspend fun retryOffered(): List<OfferedUploadJob>

    /** The jobs that ended, presented until acknowledged: every one is owed an [acknowledge]. */
    suspend fun terminals(): List<EndedUploadJob>

    /** Retry an offered [job] towards [target]. */
    suspend fun retry(job: OfferedUploadJob, target: UploadTarget): ChangeOutcome

    /** Answer a presented [job]. */
    suspend fun acknowledge(job: OsUploadJob): ChangeOutcome
}

/**
 * One job as the OS presents it — facts only. [destinationUrl] is the URL it was made with, the one fact the OS keeps
 * across its whole life; [contentType] the type it was made with, where the OS stored one. [handle] is the OS's job,
 * for [OsUploadQueue.retry] and [OsUploadQueue.acknowledge].
 */
sealed interface OsUploadJob {
    val handle: OsUploadJobHandle
    val destinationUrl: String?
    val contentType: String?
}

/** A job that failed once, offered for its free retry. */
class OfferedUploadJob(
    override val handle: OsUploadJobHandle,
    override val destinationUrl: String?,
    override val contentType: String?,
) : OsUploadJob

/** A job that ended: its bytes landed, or they did not — whatever the OS calls the state it ended in. */
sealed interface EndedUploadJob : OsUploadJob {
    /** The destination took the bytes. */
    class Landed(
        override val handle: OsUploadJobHandle,
        override val destinationUrl: String?,
        override val contentType: String?,
    ) : EndedUploadJob

    /** The bytes did not land. [resource] is the job's own, where the OS still holds it. */
    class NotLanded(
        override val handle: OsUploadJobHandle,
        override val destinationUrl: String?,
        override val contentType: String?,
        val resource: GalleryResourceHandle?,
    ) : EndedUploadJob
}

/** The OS's own job, opaque above the adapter that presented it. */
interface OsUploadJobHandle
