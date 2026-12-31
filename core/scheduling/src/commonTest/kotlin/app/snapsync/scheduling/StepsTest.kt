@file:OptIn(ExperimentalCoroutinesApi::class, CompositionOnly::class)

package app.snapsync.scheduling

import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Trigger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class StepsTest {
    private class OnSteps(
        world: World,
        val body: suspend Steps.(DeliveryRun) -> Unit,
    ) : BackgroundEntryPoint<Unit>(world.runtime) {
        override suspend fun run(arg: Unit, on: DeliveryRun) = on.steps { body(on) }
    }

    @Test
    fun `isolated and concurrent steps contain their failures - and the run goes on`() = runTest {
        val world = World(this)
        val done = mutableListOf<String>()
        OnSteps(world) {
            isolated("first") { error("first failed") }
            concurrently {
                child("a") { done += "a" }
                child("b") { error("b failed") }
            }
            done += required { "after" }
        }.handle(Unit, CountingCompletion())
        settle()
        assertEquals(listOf("a", "after"), done)
        assertEquals(
            listOf("first", "b"),
            world.log.lines.filter { it.event == "step failed" }.map { it.fields[0].value },
        )
    }

    /** A sequence answering from [body], for a child of a concurrent step to run. */
    private class Answering<R>(key: String, val body: suspend () -> R) : Sequence<R>(key) {
        override suspend fun pass(on: Run): R = body()
    }

    @Test
    fun `a concurrent child hands its sequence's pass on while its sibling still runs`() = runTest {
        val world = World(this)
        val sibling = CompletableDeferred<Unit>()
        var answered: Pass<Int> = Pass.Cut
        var read: Pass<Int>? = null
        OnSteps(world) {
            concurrently {
                child("held") { run(Answering("held") { sibling.await() }) }
                child("answers") {
                    answered = run(Answering("answers") { 7 })
                    read = answered
                }
            }
        }.handle(Unit, CountingCompletion())
        runCurrent()
        assertEquals(7, assertIs<Pass.Completed<Int>>(read).result, "it does not wait for its sibling")
        sibling.complete(Unit)
        settle()
    }

    @Test
    fun `a failing sequence as a concurrent child stops neither its sibling nor the run - and answers nothing`() =
        runTest {
            val world = World(this)
            var failed: Pass<Int> = Pass.Cut
            var answered: Pass<Int> = Pass.Cut
            val done = mutableListOf<String>()
            OnSteps(world) {
                concurrently {
                    child("fails") { failed = run(Answering<Int>("fails") { error("the pass failed") }) }
                    child("answers") { answered = run(Answering("answers") { 7 }) }
                }
                done += required { "after" }
            }.handle(Unit, CountingCompletion())
            settle()
            assertEquals(Pass.Cut, failed, "the assignment never happened")
            assertEquals(7, assertIs<Pass.Completed<Int>>(answered).result)
            assertEquals(listOf("after"), done)
            assertEquals(
                listOf("fails"),
                world.log.lines.filter { it.event == "step failed" }.map { it.fields[0].value },
            )
        }

    @Test
    fun `expiry cuts a concurrent step - the pass that ended keeps its result for what is ensured`() = runTest {
        val world = World(this)
        var answered: Pass<Int> = Pass.Cut
        var held: Pass<Int> = Pass.Cut
        var ensured: List<Pass<Int>> = emptyList()
        OnSteps(world) {
            ensure("reads both") { ensured = listOf(answered, held) }
            concurrently {
                child("answers") { answered = run(Answering("answers") { 7 }) }
                child("held") { held = run(Answering<Int>("held") { awaitCancellation() }) }
            }
            error("the step was cut: nothing after it runs")
        }.handle(Unit, CountingCompletion())
        runCurrent()
        world.backgroundTime.holds.last().expiry.expire()
        settle()
        assertEquals(7, assertIs<Pass.Completed<Int>>(ensured[0]).result)
        assertEquals(Pass.Cut, ensured[1])
    }

    @Test
    fun `an ensured step runs however the others ended — failed or cut by expiry`() = runTest {
        val world = World(this)
        val ensured = mutableListOf<String>()
        OnSteps(world) {
            ensure("rearm") { ensured += "after failure" }
            required { error("required failed") }
        }.handle(Unit, CountingCompletion())
        OnSteps(world) {
            ensure("rearm") { ensured += "after expiry" }
            ensure("broken") { error("ensured failed") }
            required { awaitCancellation() }
        }.handle(Unit, CountingCompletion())
        runCurrent()
        world.backgroundTime.holds.last().expiry.expire() // the operating system's time is up for the second run
        settle()
        assertEquals(listOf("after failure", "after expiry"), ensured)
        assertTrue("step failed" in world.log.events())
    }

    @Test
    fun `detached work outlives the run - labelled with its trigger - under its own hold`() = runTest {
        val world = World(this)
        val release = CompletableDeferred<Unit>()
        var trigger: String? = null
        var armed: String? = null
        val completion = CountingCompletion()
        OnSteps(world) { on ->
            on.detached {
                release.await()
                trigger = currentCoroutineContext()[Trigger]?.label
            }
            on.detached("OnArm") { armed = currentCoroutineContext()[Trigger]?.label }
        }.handle(Unit, completion)
        runCurrent()
        assertEquals(1, completion.answers, "the run waited for its detached work")
        release.complete(Unit)
        runCurrent()
        assertEquals("OnSteps", trigger)
        assertEquals("OnArm", armed)
        assertEquals(listOf("OnSteps", "OnSteps", "OnArm"), world.backgroundTime.holds.map { it.label })
    }

    @Test
    fun `a sequence runs single-flight from inside the steps`() = runTest {
        val world = World(this)
        val sequence = object : Sequence<String>("s") {
            override suspend fun pass(on: Run) = "ran"
        }
        var result: Pass<String>? = null
        OnSteps(world) { result = run(sequence) }.handle(Unit, CountingCompletion())
        settle()
        assertEquals("ran", (result as Pass.Completed<*>).result)
    }

    @Test
    fun `outliving work runs on when its caller stops waiting`() = runTest {
        val world = World(this)
        var finished: String? = null
        OnSteps(world) {
            drain {
                delay(5.seconds)
                finished = currentCoroutineContext()[Trigger]?.label
                false
            }
        }.handle(Unit, CountingCompletion())
        runCurrent()
        world.backgroundTime.holds.single().expiry.expire() // the operating system's time is up
        settle()
        assertEquals("OnSteps", finished)
    }

    @Test
    fun `a drain calls its step until it answers no more`() = runTest {
        val world = World(this)
        var calls = 0
        OnSteps(world) { drain { ++calls < 3 } }.handle(Unit, CountingCompletion())
        settle()
        assertEquals(3, calls)
    }

    private class OnStaged(world: World, private val release: CompletableDeferred<Unit>, private val done: MutableList<String>) :
        InboundEntryPoint<String>(world.runtime) {
        override fun Delivery.run(arg: String) {
            detachedSteps {
                required { release.await() }
                required { done += arg }
            }
        }
    }

    @Test
    fun `items run in turn until one stops the rest - and answer the end when none does`() = runTest {
        val world = World(this)
        val tried = mutableListOf<Int>()
        val answers = mutableListOf<String>()
        OnSteps(world) {
            answers += Items(listOf(1, 2, 3)).untilStopped(end = "all") { item ->
                tried += item
                if (item == 2) Next.Stop("stopped") else Next.GoOn
            }
            answers += Items(listOf(4, 5)).untilStopped(end = "all") { item ->
                tried += item
                Next.GoOn
            }
        }.handle(Unit, CountingCompletion())
        settle()
        assertEquals(listOf(1, 2, 4, 5), tried)
        assertEquals(listOf("stopped", "all"), answers)
    }

    @Test
    fun `expiry between two items starts no further one`() = runTest {
        val world = World(this)
        val tried = mutableListOf<Int>()
        OnSteps(world) {
            Items(listOf(1, 2)).untilStopped(end = Unit) { item ->
                tried += item
                world.backgroundTime.holds.single().expiry.expire()
                Next.GoOn
            }
        }.handle(Unit, CountingCompletion())
        settle()
        assertEquals(listOf(1), tried)
    }

    @Test
    fun `a run awaits what an inline delivery started and did not await - once`() = runTest {
        val world = World(this)
        val release = CompletableDeferred<Unit>()
        val done = mutableListOf<String>()
        val staged = OnStaged(world, release, done)
        staged.deliver("finished")
        OnStaged(world, CompletableDeferred(Unit), done).deliver("earlier")
        runCurrent()
        staged.deliver("second")
        var awaited: List<String>? = null
        OnSteps(world) {
            awaitDetachedOf(OnStaged::class)
            awaited = done.toList()
        }.handle(Unit, CountingCompletion())
        runCurrent()
        assertEquals(null, awaited, "the run waits for the delivery's work")
        release.complete(Unit)
        settle()
        assertEquals(listOf("earlier", "finished", "second"), awaited)

        var again = false
        OnSteps(world) {
            awaitDetachedOf(OnStaged::class)
            again = true
        }.handle(Unit, CountingCompletion())
        settle()
        assertTrue(again, "what was awaited is forgotten: nothing is left to wait for")
    }

    @Test
    fun `an observed flow hands each emission to its entry point - one run at a time`() = runTest {
        val world = World(this)
        val seen = mutableListOf<String>()
        class OnChange : BackgroundEntryPoint<Int>(world.runtime) {
            override suspend fun run(arg: Int, on: DeliveryRun) {
                seen += "start $arg"
                yield()
                seen += "end $arg"
            }
        }
        Observation(world.runtime).follow(flowOf(1, 2), OnChange())
        settle()
        assertEquals(listOf("start 1", "end 1", "start 2", "end 2"), seen)
    }

    @Test
    fun `work nobody awaits that fails reaches the process scope's handler`() = runTest {
        val world = World(this)
        class OnChange : BackgroundEntryPoint<Int>(world.runtime) {
            override suspend fun run(arg: Int, on: DeliveryRun) = Unit
        }
        Observation(world.runtime).follow(flow<Int> { error("the source failed") }, OnChange())
        settle()
        assertTrue("unawaited work failed" in world.log.events())
    }

    @Test
    fun `a task on the lane carries its run's trigger in the thread's label`() = runTest {
        val world = World(this)
        OnSteps(world) { required { yield() } }.handle(Unit, CountingCompletion())
        settle()
        assertTrue("OnSteps" in world.label.seen)
        assertEquals(null, world.label.label)
    }

    @Test
    fun `a lane that schedules no delays of its own is labelled too`() = runTest {
        val test = StandardTestDispatcher(testScheduler)
        val plain = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = test.dispatch(context, block)
        }
        val label = FakeThreadLabel()
        val runtime =
            Runtime(
                backgroundScope.coroutineContext[kotlinx.coroutines.Job],
                plain,
                RuntimePorts(FakeBackgroundTime(), label, RecordingEntryEvents()),
                1.seconds,
            )
        val completion = CountingCompletion()
        class OnPlain : BackgroundEntryPoint<Unit>(runtime) {
            override suspend fun run(arg: Unit, on: DeliveryRun) = Unit
        }
        OnPlain().handle(Unit, completion)
        runCurrent()
        assertEquals(1, completion.answers)
        assertTrue("OnPlain" in label.seen)
    }
}
