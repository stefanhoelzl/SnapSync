package app.snapsync.journeys.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SimulatorDriverTest {

    private fun imageIphone(vararg runtimes: Pair<String, String>): String? {
        val devices = runtimes.joinToString(",") { (runtime, device) ->
            """"com.apple.CoreSimulator.SimRuntime.$runtime":[{"name":"$device","udid":"$runtime/$device"}]"""
        }
        return SimulatorDriver(RecordingShell { Answer(0, """{"devices":{$devices}}""", "") }).imageIphone()
    }

    @Test
    fun the_images_iphone_is_the_one_on_the_newest_ios() {
        val found = imageIphone("iOS-26-5" to "iPhone 17", "iOS-27-10" to "iPhone 17", "iOS-27-2" to "iPhone 17")
        assertEquals("iOS-27-10/iPhone 17", found)
    }

    @Test
    fun a_runtime_for_one_device_model_is_read_past() {
        // The xcode-27 image carries runtimes of their own for the iPhone Duo (2026-12-27).
        val found = imageIphone(
            "iOS-27-2-iPhone19-4" to "iPhone Duo",
            "iOS-27-0" to "iPhone 17",
            "iOS-27-2" to "iPhone 17",
        )
        assertEquals("iOS-27-2/iPhone 17", found)
    }

    @Test
    fun an_image_without_the_iphone_answers_none() {
        assertEquals(null, imageIphone("iOS-27-1-iPhone19-4" to "iPhone Duo", "tvOS-27-0" to "Apple TV"))
    }

    /** `simctl spawn <udid> launchctl list`, its columns as the simulator prints them. */
    private fun running(vararg jobs: String): Int? =
        SimulatorDriver(RecordingShell { Answer(0, "PID\tStatus\tLabel\n" + jobs.joinToString("\n"), "") })
            .running("udid", "app.snapsync")

    @Test
    fun a_running_app_is_its_process() {
        val jobs = arrayOf("4846\t0\tcom.apple.email.maild", "17718\t0\tUIKitApplication:app.snapsync[5b1f][rb-legacy]")
        assertEquals(17718, running(*jobs))
    }

    @Test
    fun an_app_without_a_process_is_not_running() {
        assertNull(running("4846\t0\tcom.apple.email.maild"))
        assertNull(running("-\t0\tUIKitApplication:app.snapsync[5b1f][rb-legacy]"))
    }

    @Test
    fun another_app_whose_name_begins_the_same_is_not_it() {
        assertNull(running("300\t0\tUIKitApplication:app.snapsync.other[5b1f][rb-legacy]"))
    }

    @Test
    fun a_simulator_that_cannot_be_asked_is_no_answer() {
        val driver = SimulatorDriver(RecordingShell { Answer(ProcessShell.TIMED_OUT, "", "killed") })
        assertFailsWith<CommandFailed> { driver.running("udid", "app.snapsync") }
    }
}
