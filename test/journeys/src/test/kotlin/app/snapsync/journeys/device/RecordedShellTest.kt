package app.snapsync.journeys.device

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RecordedShellTest {
    private val log = File.createTempFile("commands", ".log")

    @AfterTest
    fun remove() {
        log.delete()
    }

    @Test
    fun a_failure_its_caller_tolerates_is_still_recorded() {
        val killed = Answer(ProcessShell.TIMED_OUT, "", "\n(killed: still running after 1m)")
        val shell = RecordedShell(RecordingShell { if ("terminate" in it) killed else Answer(0, "", "") }, log)

        assertEquals(killed, shell.run(listOf("simctl", "terminate", "app.snapsync"), 60.seconds))
        shell.run(listOf("simctl", "launch", "app.snapsync"), 60.seconds)

        val (stopped, launched) = log.readLines()
        assertTrue(
            stopped.endsWith("exit 124: simctl terminate app.snapsync — (killed: still running after 1m)"),
            stopped,
        )
        assertTrue(launched.endsWith("exit 0: simctl launch app.snapsync"), launched)
    }
}
