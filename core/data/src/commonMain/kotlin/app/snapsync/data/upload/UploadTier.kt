package app.snapsync.data.upload

import app.snapsync.domain.upload.Contributor
import app.snapsync.domain.upload.UploadRow

/**
 * **The mechanism a process creates its upload jobs through** — the app's own session ([SessionTier]) or the OS's
 * queue ([OsQueueTier]); both record a created job's row requested in the same step as the create.
 */
interface UploadTier {
    /** Make [row]'s upload as [contributor] a job sending the bytes [from] holds. */
    suspend fun create(contributor: Contributor, row: UploadRow.Discovered, from: SendFrom): CreateAnswer
}
