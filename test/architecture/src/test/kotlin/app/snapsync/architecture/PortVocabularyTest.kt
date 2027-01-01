package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * **A port speaks its own words** (`docs/architecture.md`, "Ports"): what it takes and answers is declared beside it,
 * and the data layer translates it into the domain's. So a change of a rule's vocabulary never reaches an adapter.
 *
 * The exceptions are named, exactly: a file that stops importing the domain is removed here.
 */
class PortVocabularyTest {
    private val named = mapOf(
        "CrashReporter.kt" to
            "its events, crumbs and shaping ARE the report the app sends: a copy here would mirror the whole format, and " +
            "the shaping runs inside the SDK's own hooks",
    )

    @Test
    fun `no port names a domain type but the named ones`() {
        val files = SourceScan.kotlinFiles().filter { it.path.startsWith("/core/ports/src/commonMain/") }
        assertTrue(files.size >= 40, "scanned only ${files.size} port files — the ports moved")
        val found = files.filter { "app.snapsync.domain." in LayerGates.stripComments(it.text) }
            .map { it.path.substringAfterLast('/') }.toSet()
        assertEquals(named.keys, found, "a port takes and answers its own types; the data layer translates them")
    }
}
