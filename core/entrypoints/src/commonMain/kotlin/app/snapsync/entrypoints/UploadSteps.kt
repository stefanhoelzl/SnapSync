package app.snapsync.entrypoints

import app.snapsync.application.EntryPointCall
import app.snapsync.application.album.PlaceOwnPhotos
import app.snapsync.application.upload.CreateJob
import app.snapsync.application.upload.JobOutcome
import app.snapsync.application.upload.LocateUpload
import app.snapsync.application.upload.Located
import app.snapsync.application.upload.PlannedUpload
import app.snapsync.application.upload.RecordWalk
import app.snapsync.application.upload.RecordedWalk
import app.snapsync.application.upload.WalkOwnPhotos
import app.snapsync.data.sharing.Contribution
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.upload.UploadPass
import app.snapsync.scheduling.Items
import app.snapsync.scheduling.Next
import app.snapsync.scheduling.Run

// ── The steps the app's upload sequences and the extension's one pass share ────────────────────────────────────────

/**
 * **A top-up's jobs created**, one planned row at a time, until the platform takes no more: each photo found and its
 * row read again, placed in the event album, then its job created. Cancelled when the operating system's time is up,
 * between two creations: a creation and its record are one step the tier makes non-cancellable.
 */
class JobCreation(
    private val locate: LocateUpload,
    private val album: AlbumPlacement,
    private val create: CreateJob,
) {
    suspend fun run(joined: Membership.Active, planned: List<PlannedUpload>, on: Run): UploadPass =
        Items(planned).untilStopped(end = UploadPass.CAUGHT_UP) { upload -> one(joined, upload, on) }

    @OptIn(EntryPointCall::class)
    private suspend fun one(joined: Membership.Active, upload: PlannedUpload, on: Run): Next<UploadPass> = on.steps {
        when (val located = required { locate(joined.event.id, upload) }) {
            is Located.Ready -> required { placedThenCreated(joined, located, on) }
            Located.Skipped -> Next.GoOn
        }
    }

    /**
     * Placed first, a creation that fails or is cut leaves the photo placed; and a photo gone from the library, or past
     * the platform's refusal, is never placed.
     */
    @OptIn(EntryPointCall::class)
    private suspend fun placedThenCreated(
        joined: Membership.Active,
        located: Located.Ready,
        on: Run,
    ): Next<UploadPass> = on.steps {
        required { album.place(joined, setOf(located.row.key.asset), on) }
        when (val outcome = required { create(joined.event.id, located) }) {
            JobOutcome.GoesOn -> Next.GoOn
            is JobOutcome.EndsPass -> Next.Stop(outcome.pass)
        }
    }
}

/**
 * **The member's photos walked and recorded** — the photos whose bare rows the walk dates placed in the event album
 * before they are dated ([AlbumPlacement]). It creates no job: the rows it records are the next top-up's work.
 */
class WalkAndRecord(
    private val walk: WalkOwnPhotos,
    private val album: AlbumPlacement,
    private val record: RecordWalk,
) {
    @OptIn(EntryPointCall::class)
    suspend fun run(joined: Membership.Active, contribution: Contribution, on: Run): RecordedWalk = on.steps {
        val walked = required { walk(joined.event.id, contribution) }
        required { album.place(joined, walked.diff.dated, on) }
        required { record(joined.event.id, walked) }
    }
}

/**
 * **Event-album placement of the member's own photos** — before any job of theirs exists, and before a bare row is
 * dated: creating a job records it requested durably, and once dated a row is no longer bare, so a death between the
 * two would leave the photo unplaced by this path. Placed first, a creation that fails or is cut leaves the row as it
 * was, and the next pass places it again for free: adding an asset already in the collection is a no-op (measured,
 * simulator, iOS 26.5). Whether and where is [PlaceOwnPhotos]' — the one album use case both processes hold;
 * best-effort, never gating a creation.
 */
class AlbumPlacement(private val own: PlaceOwnPhotos) {
    @OptIn(EntryPointCall::class)
    suspend fun place(membership: Membership.Active, assets: Set<AssetId>, on: Run) = on.steps {
        isolated("album") { own(membership, assets.sorted()) }
    }
}
