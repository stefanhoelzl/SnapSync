package app.snapsync.presentation

import app.snapsync.domain.membership.RenameAnswer
import app.snapsync.domain.request.RequestId
import app.snapsync.domain.service.FailureCause
import app.snapsync.presentation.RenameRequests.renameOf
import app.snapsync.query.RequestStatus
import kotlin.test.Test
import kotlin.test.assertEquals

/** The rename dialog reads only the answer to its own request — another request's is none of its business. */
class RenameRequestsTest {

    private val mine = RequestId(2)
    private val other = RequestId(1)

    @Test
    fun `the member's own request reads as it stands`() {
        assertEquals(RenameStatus.InFlight, renameOf(RequestStatus.InFlight(mine), mine))
        assertEquals(RenameStatus.Succeeded, renameOf(RequestStatus.Done(mine, RenameAnswer.Renamed), mine))
        assertEquals(
            RenameStatus.Failed(RenameFailure.InvalidName),
            renameOf(RequestStatus.Done(mine, RenameAnswer.InvalidName), mine),
        )
        assertEquals(
            RenameStatus.Failed(RenameFailure.Unanswered(FailureCause.OnDevice)),
            renameOf(RequestStatus.Done(mine, RenameAnswer.Failed(FailureCause.OnDevice)), mine),
        )
    }

    @Test
    fun `a text that is no name reads as a name the service refused, whatever was answered before`() {
        val refused = RenameStatus.Failed(RenameFailureReason.INVALID_NAME)
        assertEquals(refused, renameOf(RequestStatus.Idle, mine = null, nameRefused = true))
        assertEquals(refused, renameOf(RequestStatus.Done(mine, RenameAnswer.Renamed), mine = null, nameRefused = true))
    }

    @Test
    fun `no request of the member's is idle`() {
        assertEquals(RenameStatus.Idle, renameOf(RequestStatus.Done(other, RenameAnswer.Renamed), null))
    }

    @Test
    fun `the member's request unanswered is in flight, whether or not its run has begun - another's answer is not its`() {
        assertEquals(RenameStatus.InFlight, renameOf(RequestStatus.Idle, mine))
        assertEquals(RenameStatus.InFlight, renameOf(RequestStatus.InFlight(other), mine))
        assertEquals(RenameStatus.InFlight, renameOf(RequestStatus.Done(other, RenameAnswer.Renamed), mine))
    }
}
