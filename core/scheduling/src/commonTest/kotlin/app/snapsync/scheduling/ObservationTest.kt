@file:OptIn(CompositionOnly::class, ExperimentalCoroutinesApi::class)

package app.snapsync.scheduling

import app.snapsync.inbound.CompositionOnly
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** State whose changes start work: one run at a time, and a change that must be kept delivered before its run. */
class ObservationTest {
    private val seen = mutableListOf<String>()

    private inner class OnArrived(world: World) : InboundEntryPoint<String>(world.runtime) {
        override fun Delivery.run(arg: String) {
            seen += "kept $arg"
        }
    }

    private class OnChanged<T>(world: World, val body: suspend (T) -> Unit) : BackgroundEntryPoint<T>(world.runtime) {
        override suspend fun run(arg: T, on: DeliveryRun) = body(arg)
    }

    @Test
    fun `each change waits for the run of the one before it`() = runTest {
        val world = World(this)
        val changes = MutableSharedFlow<String>(extraBufferCapacity = 2)
        val first = CompletableDeferred<Unit>()
        Observation(world.runtime).follow(
            changes,
            OnChanged<String>(world) { change ->
                seen += change
                if (change == "A") first.await()
            },
        )
        runCurrent()

        changes.tryEmit("A")
        changes.tryEmit("B")
        runCurrent()
        assertEquals(listOf("A"), seen)

        first.complete(Unit)
        runCurrent()
        assertEquals(listOf("A", "B"), seen)
    }

    @Test
    fun `a change that must be kept is delivered before the run it starts, which may expire at once`() = runTest {
        val world = World(this)
        world.backgroundTime.upOnArrival = true
        val changes = MutableSharedFlow<String>(extraBufferCapacity = 1)
        Observation(world.runtime).follow(changes, OnArrived(world), OnChanged<Unit>(world) { awaitCancellation() })
        runCurrent()

        changes.tryEmit("A")
        settle()

        assertEquals(listOf("kept A"), seen, "kept, whatever became of its run")
    }
}
