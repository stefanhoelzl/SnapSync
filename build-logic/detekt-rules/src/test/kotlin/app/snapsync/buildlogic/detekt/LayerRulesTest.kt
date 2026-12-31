package app.snapsync.buildlogic.detekt

import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class LayerRulesTest {

    @Test
    fun `an entry point holds no if, and a when only over a subject with every case named`() {
        val findings = EntryPointShape().lint(
            """
            fun run(due: Boolean, n: Int) {
                if (due) println()
                when { n > 1 -> println() }
                when (n) { 1 -> println(); else -> Unit }
                when (due) { true -> println(); false -> Unit }
            }
            """.trimIndent(),
        )
        assertEquals(4, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a membership block names at least one branch`() {
        val findings = EntryPointShape().lint(
            """
            fun run() {
                membership(branch, Freshness.Cached) { }
                membership(branch, Freshness.Cached) { println() }
                membership(branch, Freshness.Cached) { active { joined -> println(joined) } }
            }
            """.trimIndent(),
        )
        assertEquals(2, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `data translates - its branches are named cases used as expressions`() {
        val findings = DataShape().lint(
            """
            fun run(due: Boolean, n: Int): Int {
                if (due) println()
                when { n > 1 -> println() }
                when (n) { 1 -> println(); else -> Unit }
                val kept = when (due) { true -> 1; false -> 0 }
                listOf(1).map { when (it) { 1 -> 2; else -> 3 } }
                listOf(due).forEach { when (it) { true -> println(); false -> Unit } }
                return when (due) { true -> kept; false -> n }
            }
            fun answer(due: Boolean) = when (due) { true -> 1; false -> 0 }
            """.trimIndent(),
        )
        // The `if`; the subject-less `when` (and it is a statement); the `else` (and it is a statement); the lambda's
        // `else`; and the four over a Boolean. As expressions they pass otherwise.
        assertEquals(10, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a decision in any other form is one too`() {
        val findings = DataShape().lint(
            """
            fun decides(n: Int?, due: Boolean, late: Boolean): Int? {
                n?.let { println(it) }
                val kept = n?.takeIf { it > 1 }
                val dropped = n?.takeUnless { it > 1 }
                val either = due || late
                val both = due && late
                val called = n ?: compute()
                val qualified = n ?: Numbers.compute()
                return n ?: return null
            }
            """.trimIndent(),
        )
        assertEquals(8, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `naming a missing value is no decision`() {
        val findings = DataShape().lint(
            """
            fun names(text: String?, n: Int?): Read {
                val plain = n ?: 0
                val named = n ?: Defaults.NONE
                val sure = n ?: throw InvalidProgramState("a guarantee")
                val mapped = n?.let(::Position)
                listOf(n).map { it?.let(::Position) }
                return text?.let(Read::Ok) ?: Read.Refused("no text")
            }
            """.trimIndent(),
        )
        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `an entry point's step on a value there may be is a branch even when its value is used`() {
        val findings = EntryPointShape().lint("fun run(n: Int?) = n?.let { println(it) }")
        assertEquals(1, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a query reads - a branch is a finding`() {
        val findings = QueryShape().lint(
            """
            fun shown(refused: Boolean, n: Int) = if (refused) 1 else 2
            fun served(n: Int) = when (n) { 1 -> 2; else -> 3 }
            """.trimIndent(),
        )
        assertEquals(2, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `data takes values - a function-typed parameter is a finding but a block runner's`() {
        val rule = NoFunctionParameters(TestConfig("blockRunners" to listOf("locked")))
        val findings = rule.lint(
            """
            fun written(failed: (String) -> Int) = failed("x")
            fun maybe(failed: ((String) -> Int)?) = Unit
            fun locked(work: () -> Unit) = work()
            fun plain(n: Int) = n
            """.trimIndent(),
        )
        assertEquals(2, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a step holds one call`() {
        val findings = OneCallPerStep().lint(
            """
            fun required(block: () -> Unit) = block()
            fun isolated(name: String, block: () -> Unit) = block()
            fun run() {
                required { println() }
                isolated("two") {
                    println()
                    println()
                }
            }
            """.trimIndent(),
        )
        assertEquals(1, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a coroutine started outside the runtime is a finding`() {
        val findings = CoroutinesInScheduling().lint(
            """
            fun launch(block: () -> Unit) = block()
            fun async(block: () -> Unit) = block()
            fun detached(block: () -> Unit) = block()
            fun run() {
                launch { }
                async { }
                detached { }
            }
            """.trimIndent(),
        )
        assertEquals(2, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a flow shared or a lock held outside the runtime is a finding, except a listed class's own lock`() {
        val code = """
            class Mutex(val locked: Boolean = false)
            fun stateIn(scope: String) = scope
            fun shareIn(scope: String) = scope
            fun launchIn(scope: String) = scope
            class Store { val lock = Mutex() }
            class Other { val lock = Mutex() }
            fun run() {
                stateIn("a")
                shareIn("a")
                launchIn("a")
            }
        """.trimIndent()
        assertEquals(5, CoroutinesInScheduling().lint(code).size)
        assertEquals(4, CoroutinesInScheduling(TestConfig("ownLock" to listOf("Store"))).lint(code).size)
    }

    @Test
    fun `behaviour crosses as an interface - never as a function-typed field`() {
        val findings = NoFunctionTypes().lint(
            """
            class Seam(private val call: () -> Unit, private val maybe: (() -> Int)?, private val name: String)
            class Slot { val handler: (String) -> Unit = {} }
            fun interface Callback { fun call() }
            typealias Handler = () -> Unit
            fun steps(block: () -> Unit) = block()
            interface Named { fun call() }
            """.trimIndent(),
        )
        assertEquals(5, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `the domain holds values and verdicts - each impurity is a finding`() {
        val findings = DomainPurity().lint(
            """
            fun topLevel() = Unit
            var counter = 0
            val String.shout: String get() = uppercase()
            class Holder(var changing: Int, val rule: (Int) -> Boolean) {
                val cache = mutableListOf<Int>()
                val names: MutableList<String> = ArrayList()
                val bytes = ByteArray(4)
                suspend fun waits() = Unit
                fun takes(block: (Int) -> Unit) = block(1)
                val later: suspend () -> Unit get() = {}
                fun reads() = Clock.System.now()
                fun rolls() = Random.nextInt()
                fun says() = println("x")
            }
            """.trimIndent(),
        )
        assertEquals(14, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `a pure value passes - a local var, a lazy memo and a list built and returned`() {
        val findings = DomainPurity().lint(
            """
            class Range private constructor(val from: Int, val until: Int) {
                val span by lazy { until - from }
                fun steps(): List<Int> {
                    var at = from
                    return buildList { while (at < until) add(at++) }
                }
                companion object {
                    private val CANONICAL = Regex("[0-9]+")
                    fun of(from: Int, until: Int): Range? = if (from <= until) Range(from, until) else null
                    fun isCanonical(text: String): Boolean = CANONICAL.matches(text)
                }
            }
            """.trimIndent(),
        )
        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }
}
