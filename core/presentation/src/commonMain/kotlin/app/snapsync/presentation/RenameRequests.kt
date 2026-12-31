package app.snapsync.presentation

import app.snapsync.domain.membership.RenameAnswer
import app.snapsync.domain.request.RequestId
import app.snapsync.domain.service.FailureCause
import app.snapsync.presentation.JoinedLayer.shown
import app.snapsync.query.RequestStatus
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/** A rename as the screen tells it: none of the member's, running, done — or refused, and why. */
internal sealed interface RenameStatus {
    data object Idle : RenameStatus

    data object InFlight : RenameStatus

    data object Succeeded : RenameStatus

    data class Failed(val why: RenameFailure) : RenameStatus
}

/**
 * Why a rename failed, so the dialog shows the right copy. There is deliberately no reason for a missing event: a lone
 * "not found" is one witness that the event is gone, and giving it copy would give it a meaning.
 */
internal sealed interface RenameFailure {
    /** The server refused the name: blank once trimmed, or too long. */
    data object InvalidName : RenameFailure

    /** Anything else, for [cause]. */
    data class Unanswered(val cause: FailureCause) : RenameFailure

    /** The service answered that the event's photos were deleted: the event is over. */
    data object EventOver : RenameFailure
}

object RenameRequests {
    /**
     * The member's own rename [mine] as [status] answers it — another request's answer is none of the screen's. A
     * rename asked for and not yet answered is in flight, whether or not its run has begun: the screen fires it, and
     * the entry point marks it begun once it runs. A text that is no name asked for nothing ([nameRefused]), and is
     * told as a name the service refused.
     */
    internal fun renameOf(
        status: RequestStatus<RenameAnswer>,
        mine: RequestId?,
        nameRefused: Boolean = false,
    ): RenameStatus = when {
        nameRefused -> RenameStatus.Failed(RenameFailure.InvalidName)
        mine == null -> RenameStatus.Idle
        status is RequestStatus.Done && status.id == mine -> status.value.shown()
        else -> RenameStatus.InFlight
    }

    private fun RenameAnswer.shown(): RenameStatus = when (this) {
        RenameAnswer.Renamed -> RenameStatus.Succeeded
        RenameAnswer.InvalidName -> RenameStatus.Failed(RenameFailure.InvalidName)
        is RenameAnswer.Failed -> RenameStatus.Failed(RenameFailure.Unanswered(cause))
        RenameAnswer.EventOver -> RenameStatus.Failed(RenameFailure.EventOver)
    }

    /** The answer to the member's own request [mine], once it arrives. */
    internal suspend fun <T> StateFlow<RequestStatus<T>>.answerTo(mine: RequestId): T =
        (first { it is RequestStatus.Done && it.id == mine } as RequestStatus.Done).value
}
