package app.snapsync.data.upload

import app.snapsync.domain.upload.UploadRow
import app.snapsync.ports.Transfer
import app.snapsync.ports.TransferFailure
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The uploads whose transfer is gone while their row waits on it (SNAPSYNC-82): a transfer that ended before its row was
 * recorded requested, and one the app's own process lost. Each is sent again after the next wake returned it — never
 * at once, and never while something may still be sending it.
 */
class LostTransfersTest {

    /** [asset]'s upload, whose transfer ends with [failure] before the session has answered that it was made. */
    private suspend fun SessionWorld.endsAtOnce(asset: String = "A1", failure: TransferFailure?): FinishedAnswer {
        joined()
        var told: FinishedAnswer? = null
        session.beforeAnswering = { tag -> told = ends.finished(event, SessionEnd(tag, failure)) }
        tier.create(contributor, discovered(asset), SessionWorld.From)
        session.beforeAnswering = {}
        return told!!
    }

    private suspend fun SessionWorld.sent(asset: String = "A1"): String {
        joined()
        tier.create(contributor, discovered(asset), SessionWorld.From)
        return tag(asset)
    }

    @Test
    fun `a failure told before its row was recorded waits for the next wake, which returns the row`() = runTest {
        for (streams in listOf(true, false)) {
            val world = SessionWorld(takesResources = streams)

            assertEquals(FinishedAnswer.Early, world.endsAtOnce(failure = TransferFailure("network")))
            assertIs<UploadRow.Requested>(world.row(), "not needing a job at once: it would fail again, in a loop")

            world.lost.returned(world.event)
            assertIs<UploadRow.Discovered>(world.row(), "streams=$streams")
        }
    }

    @Test
    fun `a landing told before its row was recorded settles the row at once`() = runTest {
        val world = SessionWorld()

        assertEquals(FinishedAnswer.Early, world.endsAtOnce(failure = null))

        assertIs<UploadRow.Completed>(world.row())
        world.lost.returned(world.event)
        assertIs<UploadRow.Completed>(world.row())
    }

    @Test
    fun `a held failure is returned once - the upload made again is not taken for it`() = runTest {
        val world = SessionWorld()
        world.endsAtOnce(failure = TransferFailure("network"))
        world.lost.returned(world.event)
        world.tier.create(world.contributor, world.row() as UploadRow.Discovered, SessionWorld.From)

        world.lost.returned(world.event)

        assertIs<UploadRow.Requested>(world.row())
    }

    @Test
    fun `where transfers end with the process, a requested row no transfer sends is returned`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.sent("A1")
        val sending = world.sent("A2")
        world.ends.finished(world.event, SessionEnd(world.sent("A3"), null))
        world.session.live = listOf(Transfer(RecordingSession.Handle, sending))

        world.lost.returned(world.event)

        assertIs<UploadRow.Discovered>(world.row("A1"), "its transfer is gone, its end lost")
        assertIs<UploadRow.Requested>(world.row("A2"), "a live transfer sends it")
        assertIs<UploadRow.Completed>(world.row("A3"), "it landed")
    }

    @Test
    fun `where the system runs the transfers, a requested row no transfer sends is left alone`() = runTest {
        val world = SessionWorld()
        world.sent()

        world.lost.returned(world.event)

        assertIs<UploadRow.Requested>(world.row(), "its end may be on its way, or its job be the extension's")
    }

    @Test
    fun `rows that cannot be read are returned by a later wake`() = runTest {
        val world = SessionWorld()
        world.endsAtOnce(failure = TransferFailure("network"))

        world.databases.lock()
        world.lost.returned(world.event)
        world.databases.lock(on = false)
        assertIs<UploadRow.Requested>(world.row())

        world.lost.returned(world.event)
        assertIs<UploadRow.Discovered>(world.row())
    }
}
