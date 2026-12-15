package app.snapsync.domain.receiving

import kotlin.test.Test
import kotlin.test.assertEquals

/** The SnapSync mark as an asset's fact: read from a name, or not read at all. */
class ReceivedMarkTest {

    @Test
    fun `a name is read for its mark, and no name is no reading`() {
        assertEquals(ReceivedMark.Marked("q7eqrqa2qe"), ReceivedMark.of("IMG_8201.snapsync-q7eqrqa2qe.HEIC"))
        assertEquals(ReceivedMark.Unmarked, ReceivedMark.of("IMG_8201.HEIC"))
        assertEquals(ReceivedMark.Unread, ReceivedMark.of(null))
        assertEquals(ReceivedMark.Marked("q7eqrqa2qe"), ReceivedMark.ofPrimary(listOf("IMG.snapsync-q7eqrqa2qe.HEIC")))
        assertEquals(ReceivedMark.Unmarked, ReceivedMark.ofPrimary(emptyList()), "no primary, no name, no mark")
    }
}
