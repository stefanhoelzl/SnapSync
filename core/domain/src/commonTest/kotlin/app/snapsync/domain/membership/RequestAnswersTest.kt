package app.snapsync.domain.membership

import app.snapsync.domain.service.FailureCause
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a member can be told about a request: each answer they can act on differently is its own, so a new one is a
 * deliberate change to what the screen must tell apart — the exhaustive readings below stop compiling until it is.
 */
class RequestAnswersTest {

    @Test
    fun `each request's answers are the ones a member acts on differently`() {
        assertEquals(
            listOf("Committed", "EventOver", "Failed", "Unverified", "WrongLink"),
            listOf(
                JoinCommit.Committed,
                JoinCommit.EventOver,
                JoinCommit.Failed(FailureCause.OnDevice),
                JoinCommit.Unverified,
                JoinCommit.WrongLink,
            ).map { it.kind() },
        )
        assertEquals(listOf("Saved", "SaveFailed", "NotCurrent", "Refused"), SettingsAnswer.entries.map { it.name })
        assertEquals(listOf("Restored", "NothingChanged", "Failed"), RestoreAnswer.entries.map { it.name })
        assertEquals(
            listOf("Renamed", "InvalidName", "Failed", "EventOver"),
            listOf(
                RenameAnswer.Renamed,
                RenameAnswer.InvalidName,
                RenameAnswer.Failed(FailureCause.Answered),
                RenameAnswer.EventOver,
            )
                .map { it.kind() },
        )
    }

    private fun JoinCommit.kind(): String = when (this) {
        JoinCommit.Committed -> "Committed"
        JoinCommit.EventOver -> "EventOver"
        is JoinCommit.Failed -> "Failed"
        JoinCommit.Unverified -> "Unverified"
        JoinCommit.WrongLink -> "WrongLink"
    }

    private fun RenameAnswer.kind(): String = when (this) {
        RenameAnswer.Renamed -> "Renamed"
        RenameAnswer.InvalidName -> "InvalidName"
        is RenameAnswer.Failed -> "Failed"
        RenameAnswer.EventOver -> "EventOver"
    }
}
