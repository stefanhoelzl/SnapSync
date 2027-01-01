package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * **Every pointer into `docs/` resolves** (`docs/architecture.md`, "The gates themselves"): from a comment, a gate's
 * message, a skill, a spec or another doc.
 *
 * A pointer is a doc's path, and what follows it: a quoted heading, several, or a section number. Only a heading is a
 * target — its exact text, without its number and its backticks. A bold phrase or a law's wording is reworded in the
 * middle of a paragraph by someone who cannot know it is pointed at, so such a pointer names the heading it stands under.
 *
 * Frozen migrations are not read: a shipped one is never edited (`MigrationPinTest`).
 */
class DocPointersTest {

    private val headings: Map<String, List<String>> = SourceScan.tree("docs", "md").associate { doc ->
        doc.nameWithoutExtension to HEADING.findAll(Prose.unfenced(doc.readText())).map { it.groupValues[1] }.toList()
    }

    private class Pointer(val at: String, val doc: String, val quoted: List<String>, val sections: List<Int>)

    private fun pointers(path: String, line: Int, raw: String): List<Pointer> {
        val text = Prose.plain(raw)
        return POINTER.findAll(text).map { match ->
            val (doc, numbers, quotes) = match.destructured
            Pointer(
                at = "$path:${line + text.take(match.range.first).count { it == '\n' }}",
                doc = doc,
                quoted = QUOTED.findAll(quotes).map { normal(it.groupValues[1]) }.toList(),
                sections = Regex("""\d+""").findAll(numbers).map { it.value.toInt() }.toList(),
            )
        }.toList()
    }

    private val pointers: List<Pointer> =
        SourceScan.files(Prose.FLAVOURS.keys).flatMap { source ->
            val prose = Prose.of(source)
            (prose.comments + prose.literals).flatMap { pointers(source.path, it.line, it.text) }
        } + (Prose.markdown() + SourceScan.files(CONFIGURATION)).flatMap { pointers(it.path, 1, it.text) }

    @Test
    fun `the scan reaches the pointers`() {
        assertTrue(pointers.size >= 900, "only ${pointers.size} pointers found — the scan is broken")
        assertTrue(pointers.count { it.quoted.isNotEmpty() } >= 500, "the quoted headings are no longer read")
        assertTrue(headings.values.all { it.size >= 4 }, "a doc with no headings: $headings")
    }

    @Test
    fun `a pointer is read however it is written`() {
        val wrapped = """
            /**
             * See (`docs/testing.md`, "How a test
             * waits" and "Mocks").
             */
        """.trimIndent()
        val read = pointers("/A.kt", 7, wrapped).single()
        assertEquals("/A.kt:8", read.at)
        assertEquals(listOf("How a test waits", "Mocks"), read.quoted)
        assertEquals(listOf(1, 2), pointers("/A.md", 1, "`docs/architecture.md` §1–2").single().sections)
        assertEquals(listOf(6), pointers("/A.md", 1, "(`docs/patterns.md` §6, \"Logging\")").single().sections)
    }

    @Test
    fun `every pointer resolves`() {
        val dead = pointers.mapNotNull { p -> problem(p)?.let { "  ${p.at}  $it" } }
        if (dead.isEmpty()) return
        fail(
            "${dead.size} pointers into docs/ reach nothing:\n" + dead.joinToString("\n") +
                "\nA pointer quotes a heading exactly, without its number. A bold phrase is no target: name the heading " +
                "it stands under.",
        )
    }

    private fun problem(p: Pointer): String? {
        val known = headings[p.doc] ?: return "docs/${p.doc}.md does not exist"
        val titles = known.map { normal(it.replace(NUMBER, "")) }
        val missing = p.quoted.filterNot { it in titles }
        val numbers = known.mapNotNull { NUMBER.find(it)?.groupValues?.get(1)?.toInt() }
        val unnumbered = p.sections.filterNot { it in numbers }
        return when {
            missing.isNotEmpty() -> missing.joinToString("; ") { quote ->
                "docs/${p.doc}.md, \"$quote\" — closest: ${closest(quote, titles)}"
            }
            unnumbered.isNotEmpty() -> "docs/${p.doc}.md has no section $unnumbered"
            else -> null
        }
    }

    private fun closest(quote: String, titles: List<String>): List<String> {
        val words = words(quote)
        return titles.filter {
            words(
                it,
            ).any(words::contains)
        }.sortedByDescending { t -> words(t).count(words::contains) }
            .take(2)
    }

    private fun words(text: String) = text.lowercase().split(Regex("""\W+""")).filter { it.length > 3 }.toSet()

    private companion object {
        val HEADING = Regex("""(?m)^#+ +(.+?) *$""")
        val NUMBER = Regex("""^(\d+)\. +""")
        val QUOTED = Regex(""""([^"]+)"""")
        val POINTER = Regex(
            """docs/([a-z]+)\.md`?((?:[\s,(]*§+ ?\d+(?: ?[–-] ?\d+)?)*)""" +
                """((?:[\s,(:]*"[^"]+"(?:(?:,|,? and) *\s*"[^"]+")*)?)""",
        )

        /** What builds, signs and configures the app and the api: text, whole. */
        val CONFIGURATION = setOf("yml", "yaml", "py", "sh", "toml", "properties", "xcconfig", "plist", "xml")

        fun normal(text: String) = text.replace("`", "").replace(Regex("""\s+"""), " ").trim().trimEnd('.', ',')
    }
}
