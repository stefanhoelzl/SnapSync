package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * **Platform code lives in an adapter, behind a port** (`docs/architecture.md`, "Ports are the I/O boundary named for
 * the need"): the core (`:core:*`) and the UI (`:ui:*`) hold NO main source set but `commonMain`. A `jvmMain`,
 * `iosMain` or `androidMain` there is a platform's behaviour no port names, which one platform's tests cannot reach and
 * the coverage gates measure for one platform only — what `:ui:components`' `expect fun DateFormats` was, until it became
 * the `DateFormatting` port.
 *
 * Derived, never listed: the modules are the build's own include set (`settings.gradle.kts`, as [ModuleSetTest] reads
 * it), and a module's source sets are the directories under its `src/`. A directory named `…Test` is a test source set,
 * and those are unrestricted — a test may bind to a platform.
 */
class PlatformCodeContainmentTest {

    /** The `:core:*` and `:ui:*` modules the build includes. */
    private val guarded: List<String> = Regex("""include\("([^"]+)"\)""")
        .findAll(SourceScan.file("settings.gradle.kts").readText())
        .map { it.groupValues[1] }
        .filter { it.startsWith(":core:") || it.startsWith(":ui:") }
        .toList()

    @Test
    fun `the core and the UI hold no main source set but commonMain`() {
        val offenders = guarded.flatMap { module ->
            platformSourceSets(sources(module)).map { "  $module: src/$it" }
        }
        assertTrue(
            offenders.isEmpty(),
            "platform code in the core or the UI. Put it in an adapter (`:adapter:*`) behind a port in :core:ports, " +
                "and hand the port in through a root — as `DateFormatting` is.\n" + offenders.joinToString("\n"),
        )
    }

    @Test
    fun `the gate scanned every module (non-vacuity floor)`() {
        assertTrue(guarded.size >= 10, "platform-code gate: found only ${guarded.size} :core:/:ui: modules")
        val unscanned = guarded.filterNot { module -> sources(module).any { it.startsWith("commonMain/") } }
        assertTrue(
            unscanned.isEmpty(),
            "platform-code gate: these modules have no src/commonMain — re-point it: $unscanned",
        )
    }

    @Test
    fun `the scan sees a platform source set and passes tests`() {
        val sources = listOf("commonMain", "commonTest", "jvmTest", "androidDeviceTest", "jvmMain", "iosArm64Main")
            .map { "$it/kotlin/A.kt" }
        assertEquals(listOf("iosArm64Main", "jvmMain"), platformSourceSets(sources))
    }

    /** [module]'s Kotlin files, by their path under its `src/`. */
    private fun sources(module: String): List<String> {
        val src = module.removePrefix(":").replace(':', '/') + "/src"
        return SourceScan.treeOrEmpty(src).map { SourceScan.relative(it).removePrefix("$src/") }
    }

    /** The main source sets other than `commonMain` among [sources], paths under a module's `src/`. */
    private fun platformSourceSets(sources: List<String>): List<String> =
        sources.map { it.substringBefore('/') }.distinct()
            .filter { it != "commonMain" && !it.endsWith("Test") }
            .sorted()
}
