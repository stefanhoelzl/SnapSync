package app.snapsync.data.upload

import app.snapsync.domain.upload.UploadRow
import app.snapsync.inbound.Running
import app.snapsync.mock.BackgroundTimeMock
import app.snapsync.ports.BackgroundTime
import app.snapsync.ports.BackgroundTimeHold
import app.snapsync.ports.CreateOutcome
import app.snapsync.ports.Transfer
import app.snapsync.ports.TransferFailure
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The background time held while the app's own process carries transfers: one hold from the first transfer's start to
 * the last one's recorded end, whose expiry stops them all — and none where the operating system carries them.
 */
class TransferHoldTest {
    private suspend fun SessionWorld.sent(vararg assets: String) {
        joined()
        assets.forEach { tier.create(contributor, discovered(it), SessionWorld.From) }
    }

    private suspend fun BackgroundTimeMock.holds() = operator.holds()

    @Test
    fun `one hold lasts from the first transfer to the last one's recorded end`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.sent("A1", "A2")
        assertEquals(listOf("uploads"), world.time.holds())

        world.ends.finished(world.event, SessionEnd(world.tag("A1"), null))
        assertEquals(listOf("uploads"), world.time.holds(), "one transfer still runs")

        world.ends.finished(world.event, SessionEnd(world.tag("A2"), TransferFailure("network")))
        assertEquals(emptyList(), world.time.holds())
        assertIs<UploadRow.Completed>(world.row("A1"))

        world.sent("A3")
        assertEquals(listOf("uploads"), world.time.holds(), "a later transfer takes a hold of its own")
    }

    @Test
    fun `nothing is held where the operating system carries the transfers`() = runTest {
        val world = SessionWorld(takesResources = false)
        world.sent("A1")
        assertEquals(emptyList(), world.time.holds())
    }

    @Test
    fun `a transfer the session refused holds nothing`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.session.answer = CreateOutcome.LIMIT_EXCEEDED
        world.sent("A1")
        assertEquals(emptyList(), world.time.holds())
    }

    @Test
    fun `a transfer that ends before it is answered holds nothing after`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.session.beforeAnswering = { world.ends.finished(world.event, SessionEnd(it, TransferFailure("network"))) }
        world.sent("A1")
        assertEquals(emptyList(), world.time.holds())
    }

    @Test
    fun `an end this process did not start ends no hold`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.sent("A1")
        world.ends.finished(world.event, SessionEnd(world.tag("A9"), TransferFailure("cancelled")))
        assertEquals(listOf("uploads"), world.time.holds())
    }

    @Test
    fun `time that is up is told, and stops every live transfer while the hold waits for their ends`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.sent("A1", "A2")
        world.session.live = listOf("A1", "A2").map { Transfer(RecordingSession.Handle, world.tag(it)) }
        assertNull(withTimeoutOrNull(1) { world.hold.timeUp.first() })

        world.time.expireAll()

        assertNotNull(withTimeoutOrNull(1) { world.hold.timeUp.first() })
        world.hold.stopAll()
        assertEquals(listOf(world.tag("A1"), world.tag("A2")), world.session.cancelled.map { it.tag })
        assertEquals(listOf("uploads"), world.time.holds(), "the ends are still to come")
    }

    @Test
    fun `a hold whose one transfer ended while it was begun is ended as soon as it is granted`() = runTest {
        val session = SessionWorld(takesResources = true).session
        var ended = 0
        lateinit var hold: TransferHold
        val time = object : BackgroundTime {
            override fun begin(label: String, expiry: Running): BackgroundTimeHold {
                hold.ended("T1")
                return object : BackgroundTimeHold {
                    override fun end() {
                        ended++
                    }
                }
            }
        }
        hold = TransferHold(session, time)
        hold.starting("T1")
        assertEquals(1, ended)
    }

    @Test
    fun `background time refused at once is told too`() = runTest {
        val world = SessionWorld(takesResources = true)
        world.time.refuseNext()
        world.sent("A1")
        assertNotNull(withTimeoutOrNull(1) { world.hold.timeUp.first() })
    }
}
