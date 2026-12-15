package app.snapsync.domain.sharing

import app.snapsync.domain.receiving.ReceivedMark
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** What this device received, as echo suppression judges it — and the copies of it a read finds. */
class ReceivedTest {

    private val now = ts("2026-06-03T00:00:00Z")

    @Test
    fun `a copy is a received photo's mark on an asset its import did not create`() {
        val received = Received(setOf(id("ORIGINAL")), setOf(TOKEN))
        val copies = received.copiesAmong(
            listOf(
                asset("COPY", mark = ReceivedMark.Marked(TOKEN)),
                asset("ORIGINAL", mark = ReceivedMark.Marked(TOKEN)),
                asset("ELSEWHERE", mark = ReceivedMark.Marked("abcdefghij")),
                asset("OWN"),
                asset("NAMELESS", mark = ReceivedMark.Unread),
            ),
        )
        assertEquals(mapOf(id("COPY") to TOKEN), assertIs<Copies.Found>(copies).assets)
        assertSame(Copies.None, received.copiesAmong(listOf(asset("OWN"))))
    }

    @Test
    fun `nothing received holds neither a handle nor a mark`() {
        assertEquals(emptySet(), Received.NOTHING.handles)
        assertEquals(emptySet(), Received.NOTHING.marks)
    }

    @Test
    fun `names fill only the candidates they name, and a read of nothing stays as it is`() {
        val selected = CandidateSet.Selected(
            listOf(asset("A", mark = ReceivedMark.Unread), asset("B", mark = ReceivedMark.Unread)),
            now,
        )
        val marked = assertIs<CandidateSet.Selected>(selected.marked(mapOf(id("A") to ReceivedMark.Unmarked)))
        assertEquals(listOf(ReceivedMark.Unmarked, ReceivedMark.Unread), marked.assets.map { it.mark })
        assertEquals(now, marked.takenAt)

        val nothing = CandidateSet.NothingShared(now)
        assertSame(nothing, nothing.marked(mapOf(id("A") to ReceivedMark.Unmarked)))
        assertSame(CandidateSet.NotReadable, CandidateSet.NotReadable.marked(emptyMap()))
        assertEquals(emptyList(), nothing.assets)
        assertEquals(emptyList(), CandidateSet.NotReadable.assets)
    }

    @Test
    fun `a read of nothing needs no name`() {
        val policy = policy(marks = setOf(TOKEN))
        assertEquals(emptySet(), policy.needingMark(CandidateSet.NothingShared(now)))
        assertEquals(emptySet(), policy.needingMark(CandidateSet.NotReadable))
    }

    private companion object {
        const val TOKEN = "q7eqrqa2qe"
    }
}
