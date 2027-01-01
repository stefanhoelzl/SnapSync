package app.snapsync.scheduling

import app.snapsync.inbound.Background
import app.snapsync.inbound.Completion
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Inbound
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * State whose changes start work (`docs/patterns.md`, "Entry events"): a grant that changed, a selection the member
 * edited, a network that came back. Each emission is handed to an entry point, as the platform hands a delivery — so
 * it is labelled, contained and timed like one — and the next emission waits for that run to end.
 */
class Observation(private val runtime: Runtime) {
    /** Follows [flow] for the life of the process, handing each emission to [entry]. */
    @CompositionOnly
    fun <T> follow(flow: Flow<T>, entry: Background<T>) {
        runtime.scope.launch {
            flow.collect { value ->
                val done = Done()
                entry.handle(value, done)
                done.ended.await()
            }
        }
    }

    /**
     * As [follow], for a change that must be kept whatever happens to the run it starts: each emission is delivered to
     * [arrived] first, which persists what it means on the collecting thread, before the run that [entry] starts for it
     * could be expired.
     */
    @CompositionOnly
    fun <T> follow(flow: Flow<T>, arrived: Inbound<T, Unit>, entry: Background<Unit>) =
        follow(flow.map(arrived::deliver), entry)

    private class Done : Completion {
        val ended = CompletableDeferred<Unit>()

        override fun complete() {
            ended.complete(Unit)
        }
    }
}
