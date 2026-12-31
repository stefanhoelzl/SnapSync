@file:OptIn(ExperimentalCoroutinesApi::class, InternalCoroutinesApi::class)

package app.snapsync.presentation

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A container's timers, on a scheduler of their own — not `runTest`'s, which skips time whenever the test waits — so a
 * window passes exactly when [advanceBy] says, never in real time.
 *
 * An intent runs off this scheduler and only its wait is timed by it, so a wait begins some time after the tap that
 * asks for it: a test calls [armed] before it advances, or the window would be measured from a later moment.
 */
internal class TestTimers {
    private val scheduler = TestCoroutineScheduler()
    private val waits = Waits(StandardTestDispatcher(scheduler))

    /** What the container runs on. */
    val scope = CoroutineScope(SupervisorJob() + waits)

    /** Let [time] pass. */
    fun advanceBy(time: Duration) {
        scheduler.advanceTimeBy(time)
        scheduler.runCurrent()
    }

    /** Return once one more wait of [time] has begun than the last call for [time] saw. */
    suspend fun armed(time: Duration) = withContext(Dispatchers.Default) {
        withTimeout(REAL_LIMIT) {
            while (!waits.take(time.inWholeMilliseconds)) {
                scheduler.runCurrent()
                delay(1.milliseconds)
            }
        }
    }

    /** [timers], noting each wait it is asked for. Read and written only where the scheduler runs: by the test. */
    private class Waits(private val timers: TestDispatcher) : CoroutineDispatcher(), Delay by timers {
        private val begun = mutableListOf<Long>()

        fun take(millis: Long): Boolean = begun.remove(millis)

        override fun dispatch(context: CoroutineContext, block: Runnable) = timers.dispatch(context, block)

        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            timers.scheduleResumeAfterDelay(timeMillis, continuation)
            begun += timeMillis
        }
    }

    companion object {
        private val REAL_LIMIT = 30.seconds

        /** Run [body] over a container's timers. */
        fun onTimers(body: suspend (TestTimers) -> Unit) = runTest {
            val timers = TestTimers()
            try {
                body(timers)
            } finally {
                timers.scope.cancel()
            }
        }
    }
}
