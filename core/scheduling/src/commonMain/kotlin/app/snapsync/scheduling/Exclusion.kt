@file:OptIn(ExperimentalAtomicApi::class)

package app.snapsync.scheduling

import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * **Two runs that must not overlap where one of them says so** (`docs/patterns.md`, "Runs, steps and expiry"): a run
 * takes its own [turn] and keeps it until it releases it — in an `ensure` step, so however the run ends — waiting first
 * for a holder already in it; and work another run does [unlessHeld] is skipped meanwhile. When work runs, never what
 * the work is: the entry points name what each holds or yields to.
 *
 * The membership change: a join keeps what it adopts from its key on, and a sweep of what a failed leave left behind
 * never takes it. The staged files and the making of a transfer: a sweep that must see both a file and its transfer, or
 * neither, waits [alone].
 */
class Exclusion(private val name: String) {
    private val log = Log("Exclusion")
    private val held = Mutex()

    /** One run's turn, not taken yet: made before the `ensure` step that releases it. */
    fun turn(): Turn = Turn(held)

    /** [work] once no other holds this — for work that waits its turn rather than skip. */
    suspend fun <T> alone(work: suspend () -> T): T = held.withLock { work() }

    /** [work], unless another run holds this — then nothing, and it says so; a [Turn] waits for it while it runs. */
    suspend fun unlessHeld(what: String, work: suspend () -> Unit) {
        when (held.tryLock()) {
            true -> try {
                work()
            } finally {
                held.unlock()
            }
            false -> log.i("skipped: held elsewhere", "work" of what, "exclusion" of name)
        }
    }
}

/** One run's turn at an [Exclusion]: only the run that took it can end it. */
class Turn internal constructor(private val held: Mutex) {
    private val taken = AtomicBoolean(false)

    /** Hold the exclusion until [release] — waiting for a holder already in it. */
    suspend fun take() {
        held.lock()
        taken.store(true)
    }

    /**
     * End this turn: nothing when it was never taken — a run cancelled while it waited releases nothing, whoever holds
     * the exclusion — so an `ensure` step may release a turn its run never reached.
     */
    fun release() {
        if (taken.exchange(false)) held.unlock()
    }
}
