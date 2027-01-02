package app.snapsync.architecture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * **The Kotlin shells hold zero unpinned decisions — and the pins are inventoried, exactly**
 * (`docs/architecture.md`, "Composition and shells").
 *
 * The gate itself is `detektAppShell` (`QualityPlugin`): `CyclomaticComplexMethod` at threshold 2 over the production
 * sources of every shell (`APP_SHELL_SOURCES`), `ignoreFailures = false`, wired into `check` — a new branch fails the
 * canonical build. detekt honors `@Suppress`, so a suppression is the pin mechanism — and an ungated suppression
 * would be a silent hole exactly as wide as the gate. This guard closes it: the suppression inventory is pinned by
 * COUNT, per file, exact in both directions (a new pin fails until it is argued into this table with a forcing proof
 * at the site; a removed one fails until the table shrinks), and the non-vacuity floor pins the scanned source set
 * itself, so the gate can never pass by scanning nothing (the `APP_SHELL_SOURCES` list going stale after a module
 * rename would otherwise pass vacuously).
 *
 * No site is pinned: a switch a shell seems to need belongs to an adapter, tested beside it (`:adapter:ios:ui`'s
 * `IosUi` picks the scene).
 *
 * Dev equipment in a shell is no reason for a pin either: it lives in `:test:rig`, which a production build does not
 * contain.
 *
 * The background-`URLSession` routing by session identifier is the adapters' dispatcher's (`BackgroundSessions`),
 * where `BackgroundSessionsTest` covers it.
 */
class KotlinShellGuardTest {

    /**
     * DERIVED from `APP_SHELL_SOURCES` in the detekt convention plugin (`QualityPlugin`) — the same list the
     * `detektAppShell` task scans — rather than a second copy of it.
     *
     * A second hand-kept copy can agree with the first and be wrong with it: a shell's root was once absent from both
     * until the tree was measured. `DetektTierCoverageTest` reads `TIER_OF` out of this same file for the same
     * reason.
     *
     * Parsed from the plugin's source text because a test has no access to the Gradle model.
     *
     * `test/rig/src/hook` lives in `:test:rig`'s tree but is compiled INTO `:app:ios` under
     * `-Psnapsync.rig=true`, so it is shell source and is gated as such rather than exempted
     * (`docs/architecture.md`, "Composition and shells").
     */
    private val shellSourceRoots: List<String> = run {
        val build = SourceScan.text("build-logic/src/main/kotlin/app/snapsync/buildlogic/QualityPlugin.kt")
        // Comments are stripped BEFORE the block is delimited. A `[^)]*` match truncated at the first
        // `)` inside a comment — "(it constructs and forwards, it decides nothing)" — silently dropping
        // every root declared after it. The declaration ends at the first
        // line that is a lone `)`.
        val code = build.lines().joinToString("\n") { it.substringBefore("//") }
        val block = code.substringAfter("val APP_SHELL_SOURCES = listOf(", missingDelimiterValue = "")
            .substringBefore("\n        )")
            .takeIf { it.isNotBlank() }
            ?: fail(
                "QualityPlugin no longer declares `val APP_SHELL_SOURCES = listOf(...)` — the shell " +
                    "gate's scope has moved, and this guard is now deriving from nothing. Re-point it " +
                    "rather than restoring a hand-written copy.",
            )
        val roots = Regex(""""([^"]+)"""").findAll(block).map { it.groupValues[1] }.toList()
        assertTrue(
            roots.isNotEmpty(),
            "parsed zero roots out of `APP_SHELL_SOURCES` — the declaration's shape changed and this " +
                "guard would scan nothing",
        )
        roots
    }

    /** file (relative) → pinned `@Suppress("CyclomaticComplexMethod")` count. Exact, both directions. */
    private val pins: Map<String, Int> = emptyMap()

    private val suppression = Regex("""@Suppress\("CyclomaticComplexMethod"\)""")

    /** Production Kotlin under the shell roots (the same test-source excludes as the detekt task). */
    private fun shellSources(): List<File> = shellSourceRoots.flatMap { root ->
        SourceScan.tree(root).filterNot { file ->
            val p = SourceScan.relative(file)
            listOf(
                "commonTest",
                "iosTest",
                "jvmTest",
                "appleTest",
                "nativeTest",
                "androidDeviceTest",
            ).any { "/$it/" in p }
        }
    }

    /**
     * The floor deriving cannot provide: that `APP_SHELL_SOURCES` COVERS every shell module.
     *
     * Deriving this guard's roots from the build file removes drift between the two lists, but it cannot
     * notice that the one remaining list is incomplete — if a shell module is missing from
     * `APP_SHELL_SOURCES`, the guard agrees with it and both are silently wrong.
     *
     * So the expected set is derived from a THIRD place neither list controls — the build's own include
     * set. Every `:app:ios*` module, `:app:jvm` and `:app:android` SHALL have its source root scanned. `:app:desktop`
     * is excluded deliberately and by name: it is test equipment hosting two harness applications, measured as
     * harness under `docs/build.md`, "Complexity ceilings (fall only)", and has never been in this gate's scope.
     */
    @Test
    fun `every iOS shell module is scanned by the shell gate`() {
        val includes = Regex("""include\("(:[^"]+)"\)""")
            .findAll(SourceScan.file("settings.gradle.kts").readText())
            .map { it.groupValues[1] }
            .toList()
        assertTrue(includes.isNotEmpty(), "settings.gradle.kts parsed to zero includes — the scan is broken")

        // The JVM and Android roots are shells by the same definition — they compose and forward — so they are scanned too.
        val shellModules = includes.filter {
            it == ":app:ios" || it.startsWith(":app:ios:") || it == ":app:jvm" || it == ":app:android"
        }
        assertTrue(shellModules.isNotEmpty(), "no :app:ios* modules found — the shells have moved")

        val unscanned = shellModules.filterNot { module ->
            val path = module.removePrefix(":").replace(':', '/') + "/src"
            shellSourceRoots.any { it == path }
        }
        assertTrue(
            unscanned.isEmpty(),
            "shell modules the shell gate does not scan: $unscanned. Add each one's `src` to " +
                "`APP_SHELL_SOURCES` in QualityPlugin. A shell absent from that list is never " +
                "measured for decisions, and nothing else would tell you \u2014 " +
                "a shell once went unscanned until the tree was measured.",
        )
    }

    @Test
    fun `the shell gate's source roots exist and are non-empty (non-vacuity floor)`() {
        // The detekt gate silently passes on an empty source set; a stale `APP_SHELL_SOURCES` list
        // after a module rename is exactly how the gate would go vacuous. This floor fails first.
        shellSourceRoots.forEach { root ->
            assertTrue(
                SourceScan.exists(root),
                "shell source root $root has moved — update APP_SHELL_SOURCES AND this guard",
            )
        }
        assertTrue(
            shellSources().isNotEmpty(),
            "the shell gate scanned zero production Kotlin files — APP_SHELL_SOURCES is stale and detektAppShell passes vacuously",
        )
    }

    @Test
    fun `every complexity suppression in the shells is pinned, exactly`() {
        val found = shellSources().associate { file ->
            SourceScan.relative(file) to suppression.findAll(file.readText()).count()
        }.filterValues { it > 0 }
        assertEquals(
            pins,
            found,
            "the shell pin inventory drifted. MORE suppressions than pinned: the decision moves to a " +
                "tested layer or an adapter unless a platform contract forces it — " +
                "then pin it HERE with the forcing proof at the suppression site. FEWER: good — " +
                "shrink this table in the same commit so it never overstates the debt.",
        )
    }
}
