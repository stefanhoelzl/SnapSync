package app.snapsync.scheduling

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The passes a run — or a pass — stopped waiting for as their last waiter, which cancelled them. A cancelled pass still
 * finishes the non-cancellable step it is in, in the process scope, so whoever cancelled it has not unwound before the
 * pass has: it ends only then ([endsAfterThem]), and the operating system is answered no sooner (`docs/patterns.md`,
 * "Runs, steps and expiry"). It waits after its own `ensure`d steps, which a pass slow to unwind must not hold back.
 */
internal class AbandonedPasses : AbstractCoroutineContextElement(AbandonedPasses) {
    private val unwinding = MutableStateFlow<List<Job>>(emptyList())

    /** [passes] were cancelled by the work this belongs to. Called from its concurrent steps too. */
    fun add(passes: List<Job>) = unwinding.update { it + passes }

    /** Runs [work], whose context carries this, and ends once every pass it abandoned has unwound. */
    suspend fun <T> endsAfterThem(work: suspend () -> T): T = try {
        work()
    } finally {
        withContext(NonCancellable) { unwinding.value.joinAll() }
    }

    companion object Key : CoroutineContext.Key<AbandonedPasses>
}
