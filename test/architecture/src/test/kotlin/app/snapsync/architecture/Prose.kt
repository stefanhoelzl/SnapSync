package app.snapsync.architecture

/**
 * A source file split into what the compiler reads and what a person reads, for the gates over docs and comments:
 * [comments] and [literals] with the line each starts on, and [code] with both blanked out.
 *
 * One scanner for Kotlin, TypeScript and Swift, which quote and comment alike but for two things: a Kotlin and a Swift
 * block comment nests, and a backtick quotes an identifier in Kotlin and a template in TypeScript. A literal that is not
 * closed on its line (a quote inside a TypeScript regular expression) ends there, so a misreading costs one line.
 */
internal class Prose(private val text: String, private val extension: String) {

    class Passage(val line: Int, val text: String)

    /** Block comments, and runs of `//` lines as one passage each. */
    val comments: List<Passage>

    /** String literals, unescaped; literals joined by `+` are one passage. */
    val literals: List<Passage>

    val code: String

    init {
        val found = mutableListOf<Span>()
        val rest = StringBuilder()
        var at = 0
        while (true) {
            val opener = OPENER.find(text, at) ?: break
            val span = Span(opener.range.first, end(opener), opener.value)
            rest.append(text, at, span.start).append(' ')
            if (opener.value == "`" && extension != "ts") rest.append(text, span.start, span.end) else found += span
            at = span.end
        }
        code = rest.append(text, at, text.length).toString()
        comments = passages(found.filter { it.opener.startsWith("/") }, ONE_LINE_APART) { it }
        literals = passages(found.filterNot { it.opener.startsWith("/") }, JOINED) { unquote(it) }
    }

    private class Span(val start: Int, val end: Int, val opener: String)

    private fun end(opener: MatchResult): Int {
        val from = opener.range.last + 1
        return when (val quote = opener.value) {
            "/*" -> blockEnd(from)
            "//" -> text.indexOf('\n', from).orEnd()
            "\"\"\"" -> (text.indexOf(quote, from).takeIf { it >= 0 }?.plus(quote.length)) ?: text.length
            else -> quoteEnd(from, quote.single(), multiline = quote == "`" && extension == "ts")
        }
    }

    private fun blockEnd(from: Int): Int {
        var depth = 1
        BLOCK.findAll(text, from).forEach { mark ->
            if (mark.value == "*/") depth-- else if (extension != "ts") depth++
            if (depth == 0) return mark.range.last + 1
        }
        return text.length
    }

    private fun quoteEnd(from: Int, quote: Char, multiline: Boolean): Int {
        var at = from
        while (at < text.length) {
            val c = text[at]
            if (c == quote) return at + 1
            if (c == '\n' && !multiline) return at
            at += if (c == '\\') 2 else 1
        }
        return text.length
    }

    private fun Int.orEnd() = if (this < 0) text.length else this

    /** [spans] as passages; neighbours with only [between] them are one. */
    private fun passages(spans: List<Span>, between: Regex, read: (String) -> String): List<Passage> {
        val groups = mutableListOf<MutableList<Span>>()
        spans.forEach { span ->
            val last = groups.lastOrNull()?.last()
            val joins = last != null && last.opener == span.opener && last.opener != "/*" &&
                between.matches(text.substring(last.end, span.start))
            if (joins) groups.last() += span else groups += mutableListOf(span)
        }
        return groups.map { group ->
            val joined = group.zipWithNext { a, b -> read(text.substring(a.start, a.end)) to newlines(a.end, b.start) }
                .joinToString("") { (part, gap) -> part + gap } + read(group.last().let { text.substring(it.start, it.end) })
            Passage(line(group.first().start), joined)
        }
    }

    private fun newlines(from: Int, to: Int) = "\n".repeat(text.substring(from, to).count { it == '\n' })

    private fun line(offset: Int) = text.take(offset).count { it == '\n' } + 1

    private fun unquote(literal: String) = literal.trim('"', '\'', '`').replace("\\\"", "\"")

    companion object {
        private val OPENER = Regex("\"\"\"|/\\*|//|[\"'`]")
        private val BLOCK = Regex("""/\*|\*/""")
        private val ONE_LINE_APART = Regex("""\n[ \t]*""")
        private val JOINED = Regex("""\s*\+\s*""")
        private val LEADER = Regex("""(?m)^[ \t]*(?:/\*\*?|\*(?!\*)/?|//+|#+(?= )|--+|>)[ \t]?""")
        private val FENCED = Regex("""(?ms)^[ \t]*```.*?^[ \t]*```[ \t]*$""")

        /** [passage] without comment leaders, its lines kept so an offset still names its line. */
        fun plain(passage: String): String = passage.replace(LEADER, "").replace("*/", "")

        /** [markdown] with its fenced blocks emptied, its lines kept. */
        fun unfenced(markdown: String): String =
            markdown.replace(FENCED) { block -> "\n".repeat(block.value.count { it == '\n' }) }

        /** The file kinds this reads, and the flavour of each. */
        val FLAVOURS =
            mapOf("kt" to "kt", "kts" to "kt", "swift" to "swift", "ts" to "ts", "mjs" to "ts", "astro" to "ts")

        fun of(source: SourceScan.Source) = Prose(source.text, FLAVOURS.getValue(source.file.extension))

        /**
         * The Markdown a person or an agent of this repository reads. Not the generated `openspec-*` skills, which are
         * never edited; `docs/` and the rest are named by where they live.
         */
        fun markdown(): List<SourceScan.Source> = SourceScan.files(setOf("md")) { path ->
            path in setOf("PENDING_CLEANUPS.md") || path.endsWith("AGENTS.md") ||
                Regex("""docs/[^/]+\.md|\.ship/[^/]+\.md|openspec/specs/[^/]+/spec\.md""").matches(path) ||
                Regex("""\.claude/skills/(?!openspec-)[^/]+/SKILL\.md""").matches(path)
        }
    }
}
