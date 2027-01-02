package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * **Every pointer into `docs/` resolves** (`docs/architecture.md`, "The gates themselves"): from a comment, a gate's
 * message, a skill, a spec or another doc.
 *
 * A pointer is a doc's path, and the heading it means, quoted — or several. Only a heading is a target — its exact text,
 * without its backticks. A bold phrase or a law's wording is reworded in the middle of a paragraph by someone who cannot
 * know it is pointed at, so such a pointer names the heading it stands under. A section number is no target either: it
 * shifts when a section is added or moved, and still resolves. So no heading carries one, and no doc refers by one.
 *
 * Frozen migrations are not read: a shipped one is never edited (`MigrationPinTest`).
 */
class DocPointersTest {

    private val headings: Map<String, List<String>> = SourceScan.tree("docs", "md").associate { doc ->
        doc.nameWithoutExtension to HEADING.findAll(Prose.unfenced(doc.readText())).map { it.groupValues[1] }.toList()
    }

    private class Pointer(val at: String, val doc: String, val quoted: List<String>, val numbered: Boolean)

    private fun pointers(path: String, line: Int, raw: String): List<Pointer> {
        val text = Prose.plain(raw)
        return POINTER.findAll(text).map { match ->
            val (doc, number, quotes) = match.destructured
            Pointer(
                at = "$path:${line + text.take(match.range.first).count { it == '\n' }}",
                doc = doc,
                quoted = QUOTED.findAll(quotes).map { normal(it.groupValues[1]) }.toList(),
                numbered = number.isNotEmpty(),
            )
        }.toList()
    }

    private val pointers: List<Pointer> =
        SourceScan.files(Prose.FLAVOURS.keys).flatMap { source ->
            val prose = Prose.of(source)
            (prose.comments + prose.literals).flatMap { pointers(source.path, it.line, it.text) }
        } + (Prose.markdown() + SourceScan.files(CONFIGURATION) + OTHERS.map { SourceScan.Source(SourceScan.file(it)) })
            .flatMap { pointers(it.path, 1, it.text.replace("\\\"", "\"")) }

    @Test
    fun `the scan reaches the pointers`() {
        assertTrue(pointers.size >= 900, "only ${pointers.size} pointers found — the scan is broken")
        assertTrue(pointers.count { it.quoted.isNotEmpty() } >= 500, "the quoted headings are no longer read")
        assertTrue(headings.values.all { it.size >= 2 }, "a doc with no headings: $headings")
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
        // Spelled apart, so this file holds no such pointer itself.
        assertEquals("with-hyphen", pointers("/A.md", 1, "`docs/with${'-'}hyphen.md`").single().doc)
        listOf("${'§'}1–2", "${'§'}6, \"Logging\"", "sec${"tion"} 4").forEach { number ->
            assertTrue(pointers("/A.md", 1, "(`docs/patterns.md` $number)").single().numbered, number)
        }
    }

    @Test
    fun `every pointer resolves`() {
        val dead = pointers.mapNotNull { p -> problem(p)?.let { "  ${p.at}  $it" } }
        if (dead.isEmpty()) return
        fail(
            "${dead.size} pointers into docs/ reach nothing:\n" + dead.joinToString("\n") +
                "\nA pointer quotes a heading exactly. A bold phrase or a section number is no target: name the heading " +
                "it stands under.",
        )
    }

    @Test
    fun `no doc numbers its sections or refers by number`() {
        val numbered = SourceScan.tree("docs", "md").flatMap { doc ->
            val text = Prose.unfenced(doc.readText())
            (NUMBERED_HEADING.findAll(text) + BY_NUMBER.findAll(text)).map { match ->
                "  ${doc.name}:${text.take(match.range.first).count { it == '\n' } + 1}  ${match.value}"
            }
        }
        assertTrue(
            numbered.isEmpty(),
            "a section number shifts when a section is added or moved — quote the heading:\n" +
                numbered.joinToString("\n"),
        )
    }

    private fun problem(p: Pointer): String? {
        val known = headings[p.doc] ?: return "docs/${p.doc}.md does not exist"
        val titles = known.map(::normal)
        val missing = p.quoted.filterNot { it in titles }
        return when {
            missing.isNotEmpty() -> missing.joinToString("; ") { quote ->
                "docs/${p.doc}.md, \"$quote\" — closest: ${closest(quote, titles)}"
            }
            p.numbered -> "docs/${p.doc}.md by a section number"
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
        val NUMBERED_HEADING = Regex("""(?m)^#+ +\d+\. .*$""")

        /** A reference by number, but an RFC's own. */
        val BY_NUMBER = Regex("""(?<!RFC \d{4} )§+\s?\d+|\b[Ss]ections?\s+\d+""")
        val QUOTED = Regex(""""([^"]+)"""")
        val POINTER = Regex(
            """docs/([a-z]+(?:-[a-z]+)*)\.md`?((?:[\s,(]*(?:§+\s?|sections?\s+)\d+)?)""" +
                """((?:[\s,(:]*"[^"]+"(?:(?:,|,? and) *\s*"[^"]+")*)?)""",
        )

        /** What builds, signs and configures the app and the api: text, whole. */
        val CONFIGURATION = setOf("yml", "yaml", "py", "sh", "toml", "properties", "xcconfig", "plist", "xml")

        /** Hand-written files of other kinds that point into `docs/`. */
        val OTHERS = setOf(
            "api/README.md",
            "api/deno.json",
            "core/data/src/commonMain/sqldelight/ledger/app/snapsync/data/store/db/Ledger.sq",
            "metadata/listing/en-US.json",
            "metadata/messaging.md",
            "scripts/journeys-build",
        )

        fun normal(text: String) = text.replace("`", "").replace(Regex("""\s+"""), " ").trim().trimEnd('.', ',')
    }
}
