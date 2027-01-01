@file:OptIn(CompositionOnly::class, ExperimentalCoroutinesApi::class)

package app.snapsync.entrypoints

import app.snapsync.application.process.RecordFootprint
import app.snapsync.data.foreground.AppForeground
import app.snapsync.data.process.FootprintReading
import app.snapsync.data.process.FootprintTrail
import app.snapsync.domain.foreground.InFront
import app.snapsync.inbound.Completion
import app.snapsync.inbound.CompositionOnly
import app.snapsync.mock.ClockMock
import app.snapsync.mock.EntryEventsMock
import app.snapsync.mock.ProcessInfoMock
import app.snapsync.mock.ThreadLabelMock
import app.snapsync.mock.inMemoryFiles
import app.snapsync.scheduling.BackgroundEntryPoint
import app.snapsync.scheduling.DeliveryRun
import app.snapsync.scheduling.Runtime
import app.snapsync.scheduling.RuntimePorts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The app leaving the front as soon as it reached it: an arrival's work waits on the lane, and the leaving that came
 * after it is told after it — else the app would be taken for in front all the while it is away.
 */
class OnBackgroundTest {

    /** What an arrival tells first, on the lane like every held run's work. */
    private class Arrival(runtime: Runtime, private val foreground: AppForeground) : BackgroundEntryPoint<Unit>(
        runtime,
    ) {
        override suspend fun run(arg: Unit, on: DeliveryRun) = foreground.entered()
    }

    private fun TestScope.runtime() = Runtime(
        backgroundScope.coroutineContext[Job],
        StandardTestDispatcher(testScheduler),
        RuntimePorts(backgroundTime = null, ThreadLabelMock(), EntryEventsMock().port()),
    )

    @Test
    fun `leaving at once is told after the arrival it followed`() = runTest {
        val runtime = runtime()
        val clock = ClockMock().port()
        val foreground = AppForeground(clock)
        val footprints = RecordFootprint(
            foreground,
            FootprintReading(ProcessInfoMock().port()),
            FootprintTrail(inMemoryFiles(private = mutableMapOf()), clock),
        )

        Arrival(runtime, foreground).handle(Unit, Completion.None)
        OnBackground(runtime, foreground, footprints).deliver(Unit)
        runCurrent()

        assertEquals(1, foreground.returns.value.count, "the arrival was told")
        assertEquals(InFront.AWAY, foreground.inFront.value)
    }
}
