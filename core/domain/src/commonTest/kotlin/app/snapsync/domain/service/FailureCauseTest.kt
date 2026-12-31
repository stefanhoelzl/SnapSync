package app.snapsync.domain.service

import app.snapsync.domain.trust.BackendAnswer
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every answer of the backend has a cause, and a condition the member is told. */
class FailureCauseTest {
    private data class Told(val cause: FailureCause, val fault: ServiceFault)

    @Test
    fun `every answer says why it failed and what is told of it`() {
        val answered = Told(FailureCause.Answered, ServiceFault.UNREACHABLE)
        val expected = mapOf(
            BackendAnswer.NoAnswer to failed(ServiceFault.UNREACHABLE),
            BackendAnswer.ServerIssue to failed(ServiceFault.TROUBLE),
            BackendAnswer.Updating to failed(ServiceFault.UPDATING),
            BackendAnswer.Served to answered,
            BackendAnswer.Rejected to answered,
            BackendAnswer.Refused to answered,
            BackendAnswer.TooOld(null) to answered,
        )
        assertEquals(expected, expected.mapValues { (it, _) -> Told(FailureCause.of(it), ServiceFault.toldAs(it)) })
    }

    private fun failed(fault: ServiceFault) = Told(FailureCause.Service(fault), fault)
}
