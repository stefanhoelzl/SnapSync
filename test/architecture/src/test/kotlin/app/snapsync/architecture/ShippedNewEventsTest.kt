package app.snapsync.architecture

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * **Every shipped build creates plain events** until the api stops admitting 0.4, which cannot open an encrypted event's
 * invite (`PENDING_CLEANUPS.md`, "Shipped builds create encrypted events again"). How a build creates events is its
 * adapter set's to say (`BuildInfo.newEvents`), and a production set is compiled only without the rig switch — so what
 * it says is read off its source here.
 */
class ShippedNewEventsTest {

    @Test
    fun `every production adapter set creates plain events`() {
        val sets = SourceScan.kotlinFiles().filter { it.path in PRODUCTION_SETS }
        assertEquals(
            PRODUCTION_SETS,
            sets.map { it.path }.toSet(),
            "a production adapter set moved — re-point this gate",
        )
        sets.forEach { set ->
            assertTrue("NewEvents.PLAIN" in set.text, "${set.path} does not say how a shipped build creates events")
            assertTrue("NewEvents.ENCRYPTED" !in set.text, "${set.path} creates events that 0.4 cannot open")
        }
    }

    private companion object {
        val PRODUCTION_SETS = setOf(
            "/app/ios/src/prod/kotlin/app/snapsync/ios/ProdPlatformAdapters.kt",
            "/app/ios/extension/src/entries/kotlin/app/snapsync/ios/upload/ExtensionAdapters.kt",
            "/app/android/src/prod/kotlin/app/snapsync/android/ProdPlatformAdapters.kt",
        )
    }
}
