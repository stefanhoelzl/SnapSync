package app.snapsync.application.wake

import app.snapsync.application.EntryPointCall
import app.snapsync.data.gallery.GrantRead
import app.snapsync.data.membership.MembershipRepository
import app.snapsync.data.wake.WakeArming
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.sharing.PhotoAccess
import app.snapsync.domain.wake.LibraryWatch

/**
 * The library-change wake a wake asks for **before it looks at the library**, and whether one now stands. The request
 * is one-shot and tells only of changes made after it: asked for once the wake's work was done, it missed a photo taken
 * after the walk had read the library and before the wake ended, and nothing else named that photo until the next one.
 *
 * Asked for a member who shares and gives photo access. A membership that could not be read is no answer, never "not
 * joined", so it is asked for too. A wake this finds nothing to do for costs one look.
 */
class WatchLibrary(
    private val arming: WakeArming,
    private val membership: MembershipRepository,
    private val grant: GrantRead,
) {
    @EntryPointCall
    suspend operator fun invoke(): LibraryWatch = when (val read = membership.state.value) {
        is MembershipRead.Joined -> joined(read.membership)
        is MembershipRead.Unreadable -> accessible()
        is MembershipRead.NotJoined -> LibraryWatch.NONE
    }

    private suspend fun joined(held: Membership): LibraryWatch = when (held) {
        is Membership.Active -> sharing(held.share.direction.includesUpload)
        is Membership.Deleted -> LibraryWatch.NONE
    }

    private suspend fun sharing(shares: Boolean): LibraryWatch = when (shares) {
        true -> accessible()
        false -> LibraryWatch.NONE
    }

    private suspend fun accessible(): LibraryWatch = when (grant.access()) {
        PhotoAccess.FULL, PhotoAccess.LIMITED -> arming.watchLibrary()
        PhotoAccess.NONE -> LibraryWatch.NONE
    }
}
