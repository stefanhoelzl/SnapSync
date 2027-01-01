package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [SourceScan] hands a gate only what the `test` task declares, and is the only way to the repository. */
class SourceScanTest {

    private val paths = DeclaredPaths(listOf("**/*.kt", "config/detekt/*.yml", "scripts/**", "api/src/app.ts"))

    @Test
    fun `a pattern covers what Gradle's file tree takes`() {
        assertTrue(paths.covers("Root.kt") && paths.covers("core/data/src/A.kt"))
        assertTrue(paths.covers("config/detekt/core.yml"))
        assertTrue(paths.covers("scripts/lib/sim.sh"))
        assertFalse(paths.covers("config/detekt/old/core.yml"), "`*` stays within one name")
        assertFalse(paths.covers("core/data/src/A.kts"))
        assertFalse(paths.covers("api/src/config.ts"))
    }

    @Test
    fun `a directory is reached where a pattern could match below it`() {
        assertTrue(paths.reaches("scripts") && paths.reaches("config") && paths.reaches("anything"))
        val narrow = DeclaredPaths(listOf("config/detekt/*.yml"))
        assertFalse(narrow.reaches("scripts"))
        assertFalse(narrow.reaches("config/detekt/core.yml"), "a file is not a directory above one")
    }

    @Test
    fun `a path the task does not declare is refused`() {
        val refused = listOf<() -> Any>(
            { SourceScan.file("sample-qrcode.png") },
            { SourceScan.text("sample-qrcode.png") },
            { SourceScan.exists("sample-qrcode.png") },
            { SourceScan.tree("metadata", "md") },
        )
        refused.forEach { read ->
            assertTrue(
                "does not declare" in assertFailsWith<AssertionError> { read() }.message!!,
            )
        }
    }

    /** Another search for the root, or a walk of its own, would read past the declaration. */
    @Test
    fun `no gate finds the repository by itself`() {
        val finders = SourceScan.tree("test/architecture/src").filter { file ->
            file.name !in setOf("SourceScan.kt", "SourceScanTest.kt") &&
                ("generateSequence(File(" in file.readText() || "\"user.dir\"" in file.readText())
        }
        assertEquals(emptyList(), finders.map(SourceScan::relative), "read the repository through `SourceScan`")
    }
}
