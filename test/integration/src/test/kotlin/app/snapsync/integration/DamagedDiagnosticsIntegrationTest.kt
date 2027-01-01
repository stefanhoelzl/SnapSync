package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Seen
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.FileOp
import app.snapsync.levers.FilePlace
import app.snapsync.levers.MetricReportKind
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.UiIntent
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * **Diagnostics the phone cannot read back** — a memory trail that is damaged, a device log the disk fails: the report
 * they would ride with still goes, without them or saying why.
 */
class DamagedDiagnosticsIntegrationTest {

    @Test
    @Verifies(
        spec = "privacy-security",
        requirement = "Automatic failure reports are minimal and anonymous",
        scenario = "An iPhone says an earlier run ended abnormally or froze",
    )
    fun a_damaged_memory_trail_never_stands_in_a_report_s_way() = behaviour {
        given { joinedEvent() }

        val damaged = listOf(
            "[{\"atEpochMillis\":17",
            "{}",
            "[7]",
            "[{}]",
            """[{"atEpochMillis":[]}]""",
            """[{"atEpochMillis":1}]""",
            """[{"atEpochMillis":1,"moment":7}]""",
            """[{"atEpochMillis":1,"moment":{}}]""",
            """[{"atEpochMillis":1,"moment":"launch"}]""",
        )
        for (trail in damaged) {
            lateinit var received: Seen<WorldEvent.EventReceived>
            whenever {
                files.memoryTrail(trail)
                processMetrics.deliver(MetricReportKind.ENDED_ABNORMALLY)
            }
            then { received = event<WorldEvent.EventReceived>() }
            val metrics = received.value.event.contexts["process_metrics"].orEmpty()
            assertTrue(metrics.keys.none { it.startsWith("ownFootprint") }, "$trail gave $metrics")
        }
    }

    @Test
    @Verifies(
        spec = "privacy-security",
        requirement = "A detailed bug report leaves the phone only when the user sends one",
        scenario = "The user sends a report",
    )
    fun a_report_whose_logs_the_disk_fails_goes_and_says_so() = behaviour {
        given { joinedEvent() }

        lateinit var received: Seen<WorldEvent.DumpReceived>
        whenever {
            files.fail(FilePlace.APP_LOG, FileOp.READ)
            files.fail(FilePlace.EXTENSION_LOG, FileOp.READ)
            tap(UiIntent.SendDiagnostics("photos stopped arriving", "Joined"))
        }
        then { received = event<WorldEvent.DumpReceived>() }

        val dump = received.value.dump
        assertTrue("the app log could not be read" in dump.appLog, dump.appLog)
        assertTrue("the extension log could not be read" in dump.extensionLog, dump.extensionLog)
    }
}
