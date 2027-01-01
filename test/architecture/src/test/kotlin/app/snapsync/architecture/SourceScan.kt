package app.snapsync.architecture

import java.io.File
import kotlin.test.assertTrue

/**
 * **The gates' one way to the repository's files** (`docs/architecture.md`, "The gates themselves").
 *
 * A gate that reads text reads it here, and only what the `test` task declares as its input (`guardedSources` in this
 * module's build file): a gate whose subject is undeclared stays UP-TO-DATE while that subject changes, which is a gate
 * that fails open. So a path no pattern covers is refused — the gate fails until the build file declares it. The
 * repository's root is private for that reason.
 *
 * It reads files rather than a parsed model. `iosMain` is Kotlin/Native source with no JVM bytecode, unreadable by any
 * classpath-based tool, and it is where `SecItem*` and the main-lane forms live; and a parser embeds a compiler of its
 * own, which lags the one this project builds with.
 */
internal object SourceScan {

    private val repoRoot: File = checkNotNull(
        generateSequence(File(".").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").isFile },
    ) { "could not locate the repository root" }

    private val declared = DeclaredPaths(listed("snapsync.guardedSources"))

    /** The directories the declaration excludes everywhere: other tasks' outputs, and what a package manager installed. */
    private val skipped: Set<String> = listed("snapsync.unguardedDirs").toSet()

    private fun listed(property: String): List<String> = checkNotNull(System.getProperty(property)) {
        "the gates run without `$property`, which the build file hands them — run them through Gradle"
    }.split(File.pathSeparatorChar)

    /** A scanned file, carrying the two things every caller uses. */
    class Source(val file: File) {
        /** Repo-relative, `/`-separated, and always leading-`/` so `endsWith("/Foo.kt")` is anchored. */
        val path: String = "/" + relative(file)
        val text: String by lazy { file.readText() }
    }

    /** [file]'s path in the repository, `/`-separated. */
    fun relative(file: File): String = file.toRelativeString(repoRoot).replace('\\', '/')

    /** The file at [path]. It may be missing: a caller whose message says more than "missing" looks itself. */
    fun file(path: String): File {
        assertTrue(declared.covers(path), undeclared(path))
        return File(repoRoot, path)
    }

    /** The text of the file at [path], which must be there. */
    fun text(path: String): String = file(path).also {
        assertTrue(it.isFile, "guard is scanning nothing — $path is missing: it moved, and this gate must follow it")
    }.readText()

    /** Whether anything declared is at [path]: a file, or a directory (no dot in its name) holding one. */
    fun exists(path: String): Boolean {
        val directory = '.' !in path.substringAfterLast('/')
        assertTrue(declared.covers(path) || directory && declared.reaches(path), undeclared(path))
        return File(repoRoot, path).walkTopDown().onEnter { it.name !in skipped }
            .any { it.isFile && declared.covers(relative(it)) }
    }

    /** Every file under [dir] with one of [extensions]; none is a failure, because the caller would pass on nothing. */
    fun tree(dir: String, vararg extensions: String = arrayOf("kt")): List<File> =
        treeOrEmpty(dir, *extensions).also {
            assertTrue(it.isNotEmpty(), "guard is scanning nothing — no ${extensions.toList()} file under $dir")
        }

    /** As [tree], where a directory with nothing in it is an answer. */
    fun treeOrEmpty(dir: String, vararg extensions: String = arrayOf("kt")): List<File> {
        assertTrue(declared.reaches(dir), undeclared("$dir/…"))
        return walk(File(repoRoot, dir), extensions.toSet())
    }

    /** The names directly under [dir], of the files and the directories holding one — whatever they are. */
    fun names(dir: String): Set<String> {
        assertTrue(declared.covers("$dir/any") && declared.covers("$dir/any/any"), undeclared("$dir/**"))
        return File(repoRoot, dir).walkTopDown().onEnter { it.name !in skipped }.filter { it.isFile }
            .map { relative(it).removePrefix("$dir/").substringBefore('/') }.toSet()
    }

    /** Every hand-written Kotlin file in the repository. */
    fun kotlinFiles(): List<Source> = files(setOf("kt"))

    /** Every file in the repository with one of [extensions] — `kts` for the build scripts. */
    fun files(extensions: Set<String>): List<Source> = walk(repoRoot, extensions).map(::Source).also {
        assertTrue(it.isNotEmpty(), "the source scan matched no $extensions file — the repository's layout moved")
    }

    /** As [files], of those at a repo-relative path [where] names: the others need no declaration. */
    fun files(extensions: Set<String>, where: (String) -> Boolean): List<Source> = repoRoot.walkTopDown()
        .onEnter { it.name !in skipped }
        .filter { it.isFile && it.extension in extensions && where(relative(it)) }
        .onEach { assertTrue(declared.covers(relative(it)), undeclared(relative(it))) }
        .map(::Source).toList()
        .also { assertTrue(it.isNotEmpty(), "the source scan matched no $extensions file — the layout moved") }

    private fun walk(root: File, extensions: Set<String>): List<File> = root.walkTopDown()
        .onEnter { it.name !in skipped }
        .filter { it.isFile && it.extension in extensions }
        .onEach { assertTrue(declared.covers(relative(it)), undeclared(relative(it))) }
        .toList()

    private fun undeclared(path: String): String =
        "a gate reads $path, which `guardedSources` in test/architecture/build.gradle.kts does not declare: the gate " +
            "would stay up to date while that file changes. Declare it there"
}

/** The files a task's Ant-style [patterns] (`**` any directories, `*` within one name) cover, by repo-relative path. */
internal class DeclaredPaths(private val patterns: List<String>) {

    /** Whether the file at [path] is declared. */
    fun covers(path: String): Boolean = patterns.any { matches(it.split('/'), path.split('/'), within = false) }

    /** Whether a file somewhere under the directory [dir] would be declared. */
    fun reaches(dir: String): Boolean = patterns.any { matches(it.split('/'), dir.split('/'), within = true) }

    /** [within]: [path] is a directory, and the rest of [pattern] may match below it. */
    private fun matches(pattern: List<String>, path: List<String>, within: Boolean): Boolean = when {
        path.isEmpty() -> if (within) pattern.isNotEmpty() else pattern.all { it == "**" }
        pattern.isEmpty() -> false
        pattern.first() == "**" ->
            matches(pattern.drop(1), path, within) || matches(pattern, path.drop(1), within)
        else -> name(pattern.first()).matches(path.first()) && matches(pattern.drop(1), path.drop(1), within)
    }

    private fun name(pattern: String): Regex = Regex(
        pattern.split('*').joinToString("[^/]*", transform = Regex::escape),
    )
}
