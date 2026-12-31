package app.snapsync.buildlogic

import app.snapsync.buildlogic.CoverageZero.Glue
import org.w3c.dom.Element

/**
 * What code a compiler plugin wrote into the module's own classes ([SerializationGlue.generated]) counts for in a
 * report, for the integration measurement to leave out (`docs/architecture.md`, "Coverage").
 */
object GeneratedCode {

    /** The counts a report's totals lose: covered and missed, of instructions and of branches. */
    data class Removed(
        val coveredInstructions: Long,
        val missedInstructions: Long,
        val coveredBranches: Long,
        val missedBranches: Long,
    ) {
        operator fun plus(o: Removed) = Removed(
            coveredInstructions + o.coveredInstructions,
            missedInstructions + o.missedInstructions,
            coveredBranches + o.coveredBranches,
            missedBranches + o.missedBranches,
        )

        companion object {
            val NONE = Removed(0, 0, 0, 0)
        }
    }

    /**
     * What [generated] counts for in [report], covered and missed ALIKE — so it neither lowers nor pads the measurement
     * it leaves. The report counts by line, and the plugin's code shares the class's header line with the class's own
     * constructor, so its counts are the bytecode's, held to what the line has: its misses are taken first, less
     * those [excused] already took, and the rest from what the line covers.
     */
    fun removed(report: String, generated: List<Glue>, excused: List<Glue> = emptyList()): Removed {
        val at = CoverageZero.sitesByLine(generated)
        val gone = CoverageZero.sitesByLine(excused)
        return parseKoverReport(report).children("package").flatMap { pkg ->
            pkg.children("sourcefile").flatMap { sf ->
                val key = "${pkg.getAttribute("name")}/${sf.getAttribute("name")}"
                sf.children("line").mapNotNull { line ->
                    val place = key to line.int("nr")
                    at[place]?.let { removed(line, it, gone[place]) }
                }
            }
        }.fold(Removed.NONE, Removed::plus)
    }

    private fun removed(line: Element, site: Glue, gone: Glue?): Removed {
        val missedInstructions = minOf(line.int("mi") - (gone?.instructions ?: 0), site.instructions)
        val missedBranches = minOf(line.int("mb") - (gone?.branches ?: 0), site.branches)
        return Removed(
            coveredInstructions = minOf(line.int("ci"), site.instructions - missedInstructions).toLong(),
            missedInstructions = missedInstructions.toLong(),
            coveredBranches = minOf(line.int("cb"), site.branches - missedBranches).toLong(),
            missedBranches = missedBranches.toLong(),
        )
    }
}
