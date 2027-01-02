@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.scheduling

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Two runs that must not overlap: a join holds the membership change, and a sweep of a failed leave's yields to it. */
class ExclusionTest {

    @Test
    fun `work yielding to an exclusion is skipped while it is held - and says so - and runs once released`() = runTest {
        val log = RecordingLog().also { it.install() }
        val change = Exclusion("membership change")
        var swept = 0
        val join = change.turn()
        join.release() // a turn never taken releases nothing
        change.unlessHeld("leftovers") { swept++ }

        join.take()
        change.unlessHeld("leftovers") { swept++ }
        assertEquals(1, swept, "a holder keeps what the work would take")
        assertEquals(listOf("skipped: held elsewhere"), log.events())

        join.release()
        change.unlessHeld("leftovers") { swept++ }
        assertEquals(2, swept)
    }

    @Test
    fun `a hold waits for work already running`() = runTest {
        val change = Exclusion("membership change")
        val sweeping = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sweep = launch {
            change.unlessHeld("leftovers") {
                sweeping.complete(Unit)
                release.await()
            }
        }
        sweeping.await()
        val turn = change.turn()
        val join = launch { turn.take() }
        runCurrent()
        assertFalse(join.isCompleted, "the hold waits")
        release.complete(Unit)
        sweep.join()
        join.join()
        turn.release()
    }

    @Test
    fun `work alone waits its turn, and gives back what it held even when it fails`() = runTest {
        val staged = Exclusion("staged files")
        val turn = staged.turn()
        turn.take()
        val alone = async { staged.alone { "swept" } }
        runCurrent()
        assertFalse(alone.isCompleted, "it waits for the holder")

        turn.release()
        assertEquals("swept", alone.await())
        val _ = runCatching { staged.alone { error("the sweep failed") } }
        assertEquals("next", staged.alone { "next" })
    }

    @Test
    fun `failing work releases what it held`() = runTest {
        val change = Exclusion("membership change")
        val _ = runCatching { change.unlessHeld("failing") { error("the sweep failed") } }
        var swept = false
        change.unlessHeld("leftovers") { swept = true }
        assertTrue(swept)
    }

    @Test
    fun `a waiter cancelled before its turn releases nothing - the sweep still yields to the join that holds`() = runTest {
        val change = Exclusion("membership change")
        change.turn().take()
        val waiting = launch {
            val turn = change.turn()
            try {
                turn.take()
            } finally {
                turn.release()
            }
        }
        runCurrent()
        waiting.cancel()
        waiting.join()

        var swept = false
        change.unlessHeld("leftovers") { swept = true }
        assertFalse(swept, "the first join still holds it")
    }
}
