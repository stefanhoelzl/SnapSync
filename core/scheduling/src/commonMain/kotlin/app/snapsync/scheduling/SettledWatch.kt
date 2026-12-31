package app.snapsync.scheduling

import app.snapsync.inbound.CompositionOnly
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * State that must last before it is told — a missing network: a **latest-wins** following, each value told once the
 * wait it names has passed. A newer value cancels a pending wait, so a value that did not last is never told. Followed
 * for the life of the process, so there is no start and stop to run out of order: when there is nothing to watch is one
 * more value of the flow.
 */
class SettledWatch(private val runtime: Runtime) {
    /** Follows [values] for the life of the process, telling each that lasted to [into]. */
    @CompositionOnly
    fun <T> follow(values: Flow<T>, into: Settling<T>) {
        runtime.scope.launch {
            values.collectLatest { value ->
                delay(into.waitBefore(value))
                into.settled(value)
            }
        }
    }
}

/** What a [SettledWatch] tells its values to. */
interface Settling<T> {
    /** How long [value] must last before it is told. */
    fun waitBefore(value: T): Duration

    /** [value] lasted. */
    fun settled(value: T)
}
