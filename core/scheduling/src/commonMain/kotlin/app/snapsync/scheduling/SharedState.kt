package app.snapsync.scheduling

import app.snapsync.inbound.CompositionOnly
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * A query's flow as the state a screen reads: collected in the process scope, once for everyone, and only while someone
 * follows it. A query says what is read; that its reads run on the process's scope is decided here.
 */
class SharedState(private val runtime: Runtime) {
    /** [flow] as state, [initial] until its first value. */
    @CompositionOnly
    fun <T> of(flow: Flow<T>, initial: T): StateFlow<T> =
        flow.stateIn(runtime.scope, SharingStarted.WhileSubscribed(), initial)
}
