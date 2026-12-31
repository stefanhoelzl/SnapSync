package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * **Of scheduling, data takes turns and nothing else** (`docs/architecture.md`, "Concurrency and failure"): a store or a
 * transfer that two runs reach waits its turn (`Exclusion`), or joins the work already under way (`JoinedWork`). When
 * work runs, on what lane and for whom is never the data layer's: the runtime, the entry points and the steps stay out
 * of its reach.
 *
 * The compiler cannot hold this — a module edge opens the whole module — so what may be imported is named here.
 */
class DataTakesTurnsTest {
    private val turns = setOf("Exclusion", "JoinedWork")
    private val imported = Regex("""app\.snapsync\.scheduling\.([\w.*]+)""")

    @Test
    fun `data reaches scheduling for its turns only`() {
        val sources = SourceScan.kotlinFiles().filter { "/core/data/src/commonMain/" in it.path }
        assertTrue(sources.isNotEmpty(), "no data source scanned — the module moved")
        val reached = sources.flatMap { source ->
            imported.findAll(source.text).map { source.path to it.groupValues[1] }
        }
        assertEquals(
            turns,
            reached.map { it.second }.toSet() intersect turns,
            "a turn no longer taken: narrow the edge",
        )
        assertEquals(emptyList(), reached.filterNot { it.second in turns }, "data reaches past its turns")
    }
}
