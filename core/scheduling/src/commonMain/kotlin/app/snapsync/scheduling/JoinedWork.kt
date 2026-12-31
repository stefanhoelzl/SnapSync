package app.snapsync.scheduling

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * **A burst of requests answered by one pass** (`docs/patterns.md`, "Runs, steps and expiry"): passes run one at a
 * time, and a caller waiting for its turn is answered by a pass another made meanwhile — one that BEGAN after it asked,
 * so it saw whatever the caller had changed, and that ENDED, so there is an answer to share. A pass that was cancelled
 * or threw answers nobody: the next waiter runs its own.
 */
class JoinedWork<R : Any> {
    private val running = Mutex()

    /** How many passes have begun — written while [running] is held, read by a caller as it asks. */
    @Volatile
    private var begun = 0L

    /** The last pass that ended and what it came to, none at first — read and written while [running] is held. */
    private var ended = 0L
    private var result: R? = null

    /** What the first pass that began after this call and ended came to, or a pass of [work] of its own. */
    suspend fun latest(work: suspend () -> R): R {
        val asked = begun
        return running.withLock { answered(asked) ?: pass(work) }
    }

    /** [work] while no pass runs. */
    suspend fun <T> between(work: suspend () -> T): T = running.withLock { work() }

    /** What the last pass came to, when it began after [asked] passes had. */
    private fun answered(asked: Long): R? = if (ended > asked) result else null

    private suspend fun pass(work: suspend () -> R): R {
        val number = begun + 1
        begun = number
        return work().also {
            result = it
            ended = number
        }
    }
}
