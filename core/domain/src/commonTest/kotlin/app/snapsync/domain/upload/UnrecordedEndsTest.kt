package app.snapsync.domain.upload

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Ends told before their transfer's row was recorded, and the uploads whose transfer is gone. */
class UnrecordedEndsTest {
    @Test
    fun `an end is held only while its row is not recorded`() {
        val making = UnrecordedEnds().making("A")
        assertEquals(UploadRowRecord.NOT_YET, making.rowOf("A"))
        assertEquals(UploadRowRecord.MADE, making.rowOf("B"))
        assertEquals(TransferEnd.LANDED, making.told("A", TransferEnd.LANDED).of("A"))
        assertNull(making.told("B", TransferEnd.LANDED).of("B"), "its row can be told")
        assertNull(making.of("A"), "nothing ended yet")
    }

    @Test
    fun `a landing is handed over with its row, a failure to whoever returns it`() {
        val ends = UnrecordedEnds().making("A").making("B")
            .told("A", TransferEnd.LANDED).told("B", TransferEnd.FAILED)
        assertEquals(setOf("B"), ends.failed, "a landing held is no failure")
        val recorded = ends.recorded("A").recorded("B")
        assertNull(recorded.of("A"))
        assertEquals(TransferEnd.FAILED, recorded.of("B"))
        assertEquals(setOf("B"), recorded.failed)
        assertEquals(UploadRowRecord.MADE, recorded.rowOf("B"))
        assertEquals(emptySet(), recorded.handedOver().failed)
    }

    @Test
    fun `a transfer made again forgets how the last one ended`() {
        val again = UnrecordedEnds().making("A").told("A", TransferEnd.FAILED).making("A")
        assertNull(again.of("A"))
    }

    @Test
    fun `an upload is lost when its transfer failed, or a session that would know holds none`() {
        val requested = setOf("FAILED", "GONE", "LIVE")
        assertEquals(setOf("FAILED", "GONE"), LostUploads.of(requested, setOf("FAILED"), setOf("LIVE")).tags)
        assertEquals(setOf("FAILED"), LostUploads.of(requested, setOf("FAILED", "OTHER"), live = null).tags)
    }

    @Test
    fun `a session says whether its transfers outlive the process, and what it sends a plain resource from`() {
        assertEquals(TransferLifetime.THE_PROCESS, TransferLifetime.of(endsWithTheProcess = true))
        assertEquals(TransferLifetime.THE_SYSTEM, TransferLifetime.of(endsWithTheProcess = false))
        assertEquals(PlainSend.STREAMED, PlainSend.of(takesResources = true))
        assertEquals(PlainSend.FROM_A_FILE, PlainSend.of(takesResources = false))
    }
}
