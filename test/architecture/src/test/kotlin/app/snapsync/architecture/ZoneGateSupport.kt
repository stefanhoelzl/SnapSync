package app.snapsync.architecture

import java.io.File
import kotlin.test.assertTrue

/**
 * What the gates over the core's layers share (`docs/architecture.md`, "The zone gates"): each layer's production
 * sources, and Kotlin source with its comments blanked. A layer whose directory moved fails every gate that scans it
 * ([SourceScan.tree]).
 */
internal object ZoneGates {

    /** The core's layers, each its own Gradle module under `core/`. */
    private val zoneTokens = listOf(
        "domain", "wire", "inbound", "ports", "scheduling", "entrypoints", "presentation", "data", "application", "format",
        "query", "composition/process", "composition/extension", "composition/app",
    )

    /**
     * A layer's production sources — `core/<layer>/src/commonMain/kotlin/app/snapsync/<zone>`.
     *
     * The zone edges themselves are no longer text-gated: each zone is a Gradle module declaring only
     * the zone dependency its law permits, so a forbidden reference does not resolve (spec
     * `docs/architecture.md`). What remains here serves the two properties the module graph cannot
     * express — feature mutual blindness, and a flow's inability to outlive its run.
     */
    fun zoneFiles(zone: String): List<File> = SourceScan.tree("core/$zone/src/commonMain/kotlin/app/snapsync/$zone")

    /** Every zone's production sources, for the gates that scan the core as a whole. */
    fun domainMainFiles(): List<File> = zoneTokens.flatMap(::zoneFiles)

    /**
     * Kotlin source with comments blanked out, newlines preserved so line numbers survive — for a gate that must read
     * **code only**, as [PlatformIdentifierTest] (whose exemption for prose is its whole design).
     *
     * Written by hand rather than by regex because none of the three cases is regular: Kotlin block
     * comments **nest**, a `//` inside a string literal (`"https://…"`) is not a comment, and a raw
     * `"""…"""` string may contain both. Blanking rather than deleting keeps the offset→line mapping
     * honest, so a violation report points at the line a reader can open.
     *
     * String literals are deliberately **kept**: a literal is code. A log line or a JSON key naming a
     * platform API in the core is exactly the leak the identifier gate is for — the exemption is for
     * prose *about* the code, not for values inside it.
     *
     * build-logic's `CommentBlanker` (the diagrams' scan) blanks comments by the same rules; the builds share no
     * code, so a change to one is a change to both.
     */
    fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var blockDepth = 0
        fun blank(c: Char) = out.append(if (c == '\n') '\n' else ' ')
        while (i < source.length) {
            val c = source[i]
            when {
                blockDepth > 0 -> when {
                    source.startsWith("/*", i) -> {
                        blockDepth++
                        blank(' ')
                        blank(' ')
                        i += 2
                    }
                    source.startsWith("*/", i) -> {
                        blockDepth--
                        blank(' ')
                        blank(' ')
                        i += 2
                    }
                    else -> {
                        blank(c)
                        i++
                    }
                }
                source.startsWith("/*", i) -> {
                    blockDepth = 1
                    blank(' ')
                    blank(' ')
                    i += 2
                }
                source.startsWith("//", i) -> while (i < source.length && source[i] != '\n') {
                    blank(' ')
                    i++
                }
                source.startsWith("\"\"\"", i) -> {
                    out.append("\"\"\"")
                    i += 3
                    while (i < source.length && !source.startsWith("\"\"\"", i)) {
                        out.append(source[i])
                        i++
                    }
                    if (i < source.length) {
                        out.append("\"\"\"")
                        i += 3
                    }
                }
                // A string or a character literal — `'"'` opens no string, which reading it as one would.
                c in "\"'" -> {
                    out.append(c)
                    i++
                    while (i < source.length && source[i] != c) {
                        if (source[i] == '\\' && i + 1 < source.length) {
                            out.append(source[i])
                            i++
                        }
                        out.append(source[i])
                        i++
                    }
                    if (i < source.length) {
                        out.append(c)
                        i++
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    fun assertNoViolations(gate: String, violations: List<String>) {
        assertTrue(
            violations.isEmpty(),
            "$gate gate violations (law: `docs/architecture.md` \"The core and its layers\"):\n  " +
                violations.joinToString("\n  "),
        )
    }
}
