package app.snapsync.domain.sharing

import kotlin.test.Test
import kotlin.test.assertEquals

/** What a membership shares, and when a walk of the library is answered from the last one. */
class PolicyNowTest {
    @Test
    fun `a membership shares unless it only receives`() {
        assertEquals(Sharing.SHARES, policy(Direction.Both).sharing)
        assertEquals(Sharing.SHARES, policy(Direction.UploadOnly).sharing)
        assertEquals(Sharing.SHARES_NOTHING, policy(Direction.DownloadOnly).sharing)
    }

    @Test
    fun `inputs read as of now keep all but what was received`() {
        val inputs = SelectionInputs(Direction.Both, RANGE, Received(emptySet(), emptySet()), setOf(id("DENIED")))
        val now = Received(setOf(id("R")), setOf("mark"))
        val asOfNow = inputs.asOf(now)
        assertEquals(now, asOfNow.received)
        assertEquals(inputs.direction, asOfNow.direction)
        assertEquals(inputs.range, asOfNow.range)
        assertEquals(inputs.inDeniedAlbums, asOfNow.inDeniedAlbums)
    }

    @Test
    fun `a walk is served from the last one of the same bounds while the library stands`() {
        val held = WalkBounds.Within(RANGE)
        val other = WalkBounds.Within(range("2026-06-02T00:00:00Z", "2026-06-07T00:00:00Z"))
        assertEquals(WalkMemoVerdict.SERVE, WalkMemoVerdict.of(sameLibrary = true, held, asked = held))
        assertEquals(WalkMemoVerdict.WALK_AGAIN, WalkMemoVerdict.of(sameLibrary = false, held, asked = held))
        assertEquals(WalkMemoVerdict.WALK_AGAIN, WalkMemoVerdict.of(sameLibrary = true, held, asked = other))
    }

    @Test
    fun `a read is judged by a policy, or not at all when what was received cannot be read`() {
        val policy = policy(Direction.Both)
        val answers = listOf(PolicyNow.Judges(policy), PolicyNow.CannotJudge)
        assertEquals(listOf(policy), answers.filterIsInstance<PolicyNow.Judges>().map { it.policy })
    }
}
