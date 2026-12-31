@file:OptIn(ExperimentalCoroutinesApi::class)

package app.snapsync.scheduling

import app.snapsync.inbound.Running
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** An expired run is answered once the passes it cancelled have unwound, never in the middle of their atomic step. */
class AbandonedPassesTest {
    private val told = mutableListOf<String>()

    /** A pass inside a step that must not be cut, [takes] long. */
    private inner class Atomic(val takes: Duration, yields: Boolean = false) : Sequence<Unit>("atomic", yields) {
        override suspend fun pass(on: Run) {
            withContext(NonCancellable) { delay(takes) }
            told += "atomic step ended"
        }
    }

    private inner class OnWake(world: World, val sequence: Sequence<Unit>) : GrantedEntryPoint<String>(world.runtime) {
        override suspend fun run(arg: String, on: DeliveryRun) = on.steps {
            ensure("re-arm") { told += "re-armed" }
            run(sequence).let { }
        }
    }

    private fun TestScope.woken(world: World, sequence: Sequence<Unit>, completion: CountingCompletion): Running =
        OnWake(world, sequence).handle("x", completion).also { runCurrent() }

    @Test
    fun `an expired run is answered after its pass's atomic step - and re-arms before waiting for it`() = runTest {
        val world = World(this)
        val completion = CountingCompletion()
        val running = woken(world, Atomic(500.milliseconds), completion)
        running.expire()
        runCurrent()
        assertEquals(listOf("re-armed"), told)
        assertEquals(0, completion.answers, "answered inside the pass's atomic step")
        advanceTimeBy(501.milliseconds)
        assertEquals(listOf("re-armed", "atomic step ended"), told)
        assertEquals(1, completion.answers)
    }

    @Test
    fun `a pass slower to unwind than the grace holds the answer no longer than it`() = runTest {
        val world = World(this, grace = 1.seconds)
        val completion = CountingCompletion()
        woken(world, Atomic(10.seconds), completion).expire()
        advanceTimeBy(1001.milliseconds)
        assertEquals(1, completion.answers)
        assertEquals(listOf("re-armed"), told)
    }

    @Test
    fun `a pass's own pass is waited for too`() = runTest {
        val world = World(this)
        val inner = Atomic(500.milliseconds)
        val outer = object : Sequence<Unit>("outer") {
            override suspend fun pass(on: Run) = on.steps { run(inner).let { } }
        }
        val completion = CountingCompletion()
        woken(world, outer, completion).expire()
        runCurrent()
        assertEquals(0, completion.answers, "answered inside the inner pass's atomic step")
        advanceTimeBy(501.milliseconds)
        assertEquals(1, completion.answers)
    }

    @Test
    fun `a pass another run still waits for is not waited for`() = runTest {
        val world = World(this)
        val sequence = object : Sequence<Unit>("shared") {
            override suspend fun pass(on: Run): Unit = awaitCancellation()
        }
        woken(world, sequence, CountingCompletion())
        val expired = CountingCompletion()
        val queued = woken(world, sequence, expired)
        val waiting = CountingCompletion()
        woken(world, sequence, waiting)
        queued.expire()
        runCurrent()
        assertEquals(1, expired.answers)
        assertEquals(0, waiting.answers)
    }

    @Test
    fun `the last waiter of a pass others yielded to waits for the yielded pass too`() = runTest {
        val world = World(this)
        val sequence = Atomic(500.milliseconds, yields = true)
        val first = CountingCompletion()
        val second = CountingCompletion()
        val stalled = woken(world, sequence, first)
        val joiner = woken(world, sequence, second) // the first pass yields, still inside its step
        stalled.expire()
        joiner.expire()
        runCurrent()
        assertEquals(1, first.answers, "the joiner still waited when it withdrew")
        assertEquals(0, second.answers, "answered inside the yielded pass's atomic step")
        advanceTimeBy(501.milliseconds)
        assertEquals(1, second.answers)
    }
}
