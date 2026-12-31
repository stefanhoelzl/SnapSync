@file:OptIn(CompositionOnly::class, ExperimentalCoroutinesApi::class)

package app.snapsync.scheduling

import app.snapsync.inbound.CompositionOnly
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A flow shared as state: collected once, and only while someone follows it. */
class SharedStateTest {
    @Test
    fun `the flow runs once for every follower and not at all without one`() = runTest {
        var running = 0
        var started = 0
        val source = flow {
            running++
            emit(++started)
            try {
                awaitCancellation()
            } finally {
                running--
            }
        }
        val state = SharedState(World(this).runtime).of(source, 0)
        runCurrent()
        assertEquals(0, state.value)
        assertEquals(0, started, "nobody follows it")

        val followers = List(2) { state.launchIn(backgroundScope) }
        runCurrent()
        assertEquals(1, state.value)
        assertEquals(1, running)

        followers.forEach { it.cancel() }
        runCurrent()
        assertEquals(0, running, "the last follower left")
    }
}
