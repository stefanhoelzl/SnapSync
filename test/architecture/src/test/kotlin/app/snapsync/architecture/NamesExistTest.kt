package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * **Every name in docs and comments exists** (`docs/architecture.md`, "The gates themselves"): a backticked type name, a
 * KDoc link, a backticked Gradle module. A comment that names a deleted class explains a program that is gone.
 *
 * A type name has two or more capitalised parts (`OwnPhotos`): a single word in backticks is as often an ordinary word.
 * It exists if the code uses it, if it is the whole of a string literal there (a run's label, `"OnArm"`), if it is a
 * file's name, or if it is the platform's ([PlatformNames]).
 *
 * HEURISTIC, and it says so: a sentence that describes old behaviour with names that still exist passes.
 *
 * `DeletionLedgerTest` is exempt, because dead names are its subject; it and the list itself prove no name alive.
 */
class NamesExistTest {

    private val prose: Map<String, Prose> = SourceScan.files(Prose.FLAVOURS.keys)
        .filterNot { it.path.substringAfterLast('/') in EXEMPT }
        .associate { it.path to Prose.of(it) }

    private val alive: Set<String> = buildSet {
        prose.forEach { (path, source) ->
            addAll(words(source.code))
            source.literals.forEach { literal ->
                if (WORD.matches(literal.text)) add(literal.text)
                INTERPOLATED.findAll(literal.text).forEach { addAll(words(it.groupValues[1])) }
            }
            add(fileName(path))
            // The class the JVM makes of a file's top level.
            add(fileName(path) + "Kt")
        }
        SourceScan.files(setOf("xml", "plist", "entitlements", "xcconfig", "yml", "yaml", "py", "sh", "toml")).forEach {
            addAll(words(it.text))
            add(fileName(it.path))
        }
        SourceScan.files(setOf("sq")).forEach { add(fileName(it.path)) }
        EXEMPT.forEach { add(fileName(it)) }
    }

    private fun fileName(path: String) = path.substringAfterLast('/').substringBefore('.')

    private val modules: Set<String> = Regex(
        """include\("(:[^"]+)"\)""",
    ).findAll(SourceScan.text("settings.gradle.kts"))
        .map { it.groupValues[1] }.toSet()

    private class Mention(val at: String, val name: String)

    private val passages: List<Pair<String, Prose.Passage>> =
        prose.flatMap { (path, source) -> source.comments.map { path to it } } +
            Prose.markdown().map { it.path to Prose.Passage(1, Prose.unfenced(it.text)) }

    private val types: List<Mention> = mentions(BACKTICKED) { LEADING_NAME.find(it)?.value.orEmpty().typeNames() }
    private val namedModules: List<Mention> = mentions(BACKTICKED) { listOfNotNull(it.takeIf(MODULE::matches)) }
    private val links: List<Mention> =
        mentions(LINK, passages.filter { (_, passage) -> passage.text.startsWith("/**") }) { listOf(it) }

    private fun mentions(
        form: Regex,
        within: List<Pair<String, Prose.Passage>> = passages,
        names: (String) -> List<String>,
    ): List<Mention> = within.flatMap { (path, passage) ->
        val text = Prose.plain(passage.text)
        form.findAll(text).flatMap { match ->
            val line = passage.line + text.take(match.range.first).count { it == '\n' }
            names(match.groupValues[1]).map { Mention("$path:$line", it) }
        }
    }

    private fun String.typeNames() = split('.').filter { TYPE.matches(it) && !PLACEHOLDER.matches(it) }

    @Test
    fun `the scan reaches docs and comments`() {
        assertTrue(types.size >= 3000, "only ${types.size} type names found — the scan is broken")
        assertTrue(links.size >= 5000, "only ${links.size} KDoc links found — the scan is broken")
        assertTrue(namedModules.size >= 200, "only ${namedModules.size} module names found — the scan is broken")
    }

    @Test
    fun `every type name exists`() {
        report(types.filterNot { it.name in alive || PlatformNames.has(it.name) }) {
            "correct the comment; or, if the name is a platform's or a library's, add it to `PlatformNames`"
        }
    }

    @Test
    fun `every KDoc link names something`() {
        report(links.filterNot { link -> link.name.split('.').all { it in alive } }) {
            "correct the link; a platform's name the code does not use goes in backticks"
        }
    }

    @Test
    fun `every module exists`() {
        report(namedModules.filterNot { isModule(it.name) }) { "correct the module, or the task's name" }
    }

    /** An included module, a directory of them, or a task of one. */
    private fun isModule(name: String): Boolean {
        val owner = name.substringBeforeLast(':')
        val last = name.substringAfterLast(':')
        return name in modules || modules.any { it.startsWith("$name:") } ||
            owner in modules && (last in PLAIN_TASKS || last.any(Char::isUpperCase))
    }

    @Test
    fun `the platform's names are needed, and none is ours`() {
        val named = types.map { it.name }.toSet()
        assertEquals(
            emptyList(),
            PlatformNames.listed.filter { it !in named || it in alive },
            "no comment needs these entries any more: remove them",
        )
        val declared = prose.values.flatMap { DECLARED.findAll(it.code).map { type -> type.groupValues[1] } }
        assertEquals(emptyList(), declared.filter(PlatformNames::isApples), "a type of ours takes an Apple prefix")
    }

    private fun report(dead: List<Mention>, remedy: () -> String) {
        if (dead.isEmpty()) return
        fail(
            "${dead.size} names in docs and comments name nothing:\n" +
                dead.joinToString("\n") { "  ${it.at}  ${it.name}" } + "\nEither ${remedy()}.",
        )
    }

    private companion object {
        val EXEMPT = setOf("DeletionLedgerTest.kt", "PlatformNames.kt")
        val WORD = Regex("""\w+""")
        val INTERPOLATED = Regex("""\$\{([^}]*)}""")
        val BACKTICKED = Regex("""`([^`\n]+)`""")
        val LEADING_NAME = Regex("""(?<=^@|^)\w+(?:\.\w+)*""")
        val TYPE = Regex("""(?=\w*[a-z])(?:[A-Z]+[a-z0-9]+[A-Z]\w*|[A-Z]{2,}[a-z]{2,}\w*)""")

        /** The naming laws' stand-ins: `XResult`, `VerbNoun`. */
        val PLACEHOLDER = Regex("""X[A-Z][a-z]+|VerbNoun""")
        val LINK = Regex("""(?<![\]\w])\[([A-Za-z_]\w*(?:\.\w+)*)](?![(\[])""")
        val MODULE = Regex(""":[a-z][\w-]*(?::[\w-]+)+""")
        val PLAIN_TASKS = setOf("build", "check", "run", "screenshots", "test")
        val DECLARED = Regex("""\b(?:class|object|interface|typealias)\s+([A-Z]\w*)""")

        fun words(text: String): Set<String> = WORD.findAll(text).map { it.value }.toSet()
    }
}
