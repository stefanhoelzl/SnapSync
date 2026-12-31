@file:OptIn(ExperimentalCoroutinesApi::class)

package app.snapsync.scheduling

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A burst answered by one pass: the first that began after a caller asked, and ended. */
class JoinedWorkTest {
    private val work = JoinedWork<Int>()
    private var passes = 0

    /** Each pass waits here before it ends. */
    private var gate = CompletableDeferred<Unit>()

    private suspend fun ask(): Int = work.latest {
        val pass = ++passes
        gate.await()
        pass
    }

    @Test
    fun `those who ask while a pass runs share the one that begins after them`() = runTest {
        val first = async { ask() }
        runCurrent()
        val waiters = List(3) { async { ask() } }
        runCurrent()
        gate.complete(Unit)
        assertEquals(1, first.await())
        assertEquals(listOf(2, 2, 2), waiters.awaitAll(), "the first pass began before they asked")
        assertEquals(3, ask(), "nobody shares a pass that ended before it asked")
    }

    @Test
    fun `a pass cut midway answers nobody`() = runTest {
        val first = launch { ask() }
        runCurrent()
        val second = launch { ask() }
        runCurrent()
        val waiter = async { ask() }
        runCurrent()
        first.cancel()
        runCurrent()
        second.cancel()
        gate.complete(Unit)
        assertEquals(3, waiter.await())
    }

    @Test
    fun `what runs between passes waits for the one running`() = runTest {
        val pass = async { ask() }
        runCurrent()
        val between = async { work.between { passes } }
        runCurrent()
        assertEquals(false, between.isCompleted)
        gate.complete(Unit)
        pass.await()
        assertEquals(1, between.await())
    }
}
