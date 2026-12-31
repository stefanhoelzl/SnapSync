@file:OptIn(CompositionOnly::class)

package app.snapsync.scheduling

import app.snapsync.inbound.CompositionOnly
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A latest-wins watch: each value told once its wait has passed, a newer one cancelling a pending wait. */
class SettledWatchTest {

    private class Told : Settling<String> {
        val values = mutableListOf<String>()
        override fun waitBefore(value: String): Duration = if (value == "slow") 5.seconds else Duration.ZERO

        override fun settled(value: String) {
            values += value
        }
    }

    private fun TestScope.step(by: Duration) {
        testScheduler.advanceTimeBy(by)
        testScheduler.runCurrent()
    }

    @Test
    fun `a value is told once its wait has passed and one that did not last never is`() = runTest {
        val values = MutableStateFlow("a")
        val told = Told()
        SettledWatch(World(this).runtime).follow(values, told)
        step(Duration.ZERO)
        assertEquals(listOf("a"), told.values, "no wait: at once")

        values.value = "slow"
        step(4.seconds)
        values.value = "b"
        step(Duration.ZERO)
        assertEquals(listOf("a", "b"), told.values, "a newer value cancels the pending wait")

        values.value = "slow"
        step(5.seconds)
        assertEquals(listOf("a", "b", "slow"), told.values, "one that lasts is told")
    }
}
