package app.snapsync.application.upload

import app.snapsync.application.EntryPointCall
import app.snapsync.data.upload.LostTransfers
import app.snapsync.domain.membership.Membership

/**
 * **Return the uploads whose transfer is gone to needing a job** ([LostTransfers]) — a wake's step, before its first
 * top-up creates them again. Never an ended upload's: a failure is tried again once per wake, not in a loop.
 */
class ReturnLostUploads(private val lost: LostTransfers) {
    /** Return those of [joined]'s event — nothing when none is joined. */
    @EntryPointCall
    suspend operator fun invoke(joined: Membership.Active?) = when (joined) {
        null -> Unit
        else -> lost.returned(joined.event.id)
    }
}
