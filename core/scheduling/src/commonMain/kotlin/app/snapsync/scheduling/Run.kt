package app.snapsync.scheduling

import app.snapsync.inbound.Trigger

/**
 * The run a piece of work belongs to (`docs/patterns.md`, "Runs, steps and expiry"): the [Trigger] it runs for and the
 * process's [Runtime]. Only the runtime makes one — for a sequence's pass, and as a [DeliveryRun] for an entry point's
 * run — and hands it to that work's body, so [steps], a member of a run, cannot be written outside one: there is
 * nothing to check at run time.
 */
open class Run internal constructor(internal val runtime: Runtime, internal val trigger: Trigger) {
    /**
     * Runs [block] as a list of steps (`docs/patterns.md`, "Runs, steps and expiry"), under this run. Each step block
     * is written inline and makes exactly one call (`OneCallPerStep`); what a step does is that call's.
     */
    suspend fun <T> steps(block: suspend Steps.() -> T): T {
        val steps = Steps(runtime, trigger)
        try {
            return steps.block()
        } finally {
            steps.ensured()
        }
    }
}

/**
 * A run of an entry point's [work]: the delivery's own, or one it detached. Only such a run starts work it does not
 * await — a sequence's pass, whose requests may be several deliveries', has no one whose `done` would wait for it.
 */
class DeliveryRun internal constructor(runtime: Runtime, trigger: Trigger, private val work: EntryWork) :
    Run(runtime, trigger) {
    /**
     * Work this run starts and does not await: it continues in the process scope, under its own background-time hold,
     * labelled with this run's trigger — and its entry point's `done` waits for it.
     */
    fun detached(block: suspend (DeliveryRun) -> Unit) {
        runtime.detached(trigger, work, block)
    }

    /** [detached] labelled as the entry point [name] — a transition arming its uploads, a staged download's import. */
    fun detached(name: String, block: suspend (DeliveryRun) -> Unit) {
        runtime.detached(Trigger.of(name), work, block)
    }
}
