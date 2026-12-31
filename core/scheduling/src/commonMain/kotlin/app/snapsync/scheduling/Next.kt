package app.snapsync.scheduling

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** [items] a step works through one at a time, until one stops the rest. */
class Items<T>(private val items: List<T>) {
    /**
     * Runs [each] over the items in turn: answers what the one that stopped the rest said, or [end] when none did.
     * Unlike a [Steps.drain]'s, an item's work is the run's own: when the run is cancelled the item in flight is too,
     * and no further one starts.
     */
    suspend fun <R> untilStopped(end: R, each: suspend (T) -> Next<R>): R {
        for (item in items) {
            currentCoroutineContext().ensureActive()
            when (val next = each(item)) {
                Next.GoOn -> Unit
                is Next.Stop -> return next.result
            }
        }
        return end
    }
}

/** What one item of an [Items.untilStopped] step says about the items after it. */
sealed interface Next<out R> {
    /** The next item's turn. */
    data object GoOn : Next<Nothing>

    /** No later item runs: the step answers [result]. */
    class Stop<R>(val result: R) : Next<R>
}
