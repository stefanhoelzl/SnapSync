package app.snapsync.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A device-log line's body: its trigger, level and tag, then its text — and a cause after it, on the same line. */
class DeviceLogTextTest {
    @Test
    fun a_line_carries_its_trigger_level_tag_and_message() {
        assertEquals(
            "[onSilentPush] [Warn/download] reconcile failed",
            DeviceLogText.body("onSilentPush", "Warn", "download", "reconcile failed", null),
        )
        assertEquals("[Info/gallery] enumerated 3", DeviceLogText.body(null, "Info", "gallery", "enumerated 3", null))
    }

    @Test
    fun a_throwable_follows_the_message_on_the_same_line() {
        val line = DeviceLogText.body(null, "Error", "engine", "upload failed", IllegalStateException("boom"))
        assertTrue(line.startsWith("[Error/engine] upload failed | "), "unexpected line: $line")
        assertTrue("boom" in line)
    }

    @Test
    fun a_cut_tail_starts_at_its_first_whole_line() {
        val text = "half a line\nwhole\n".encodeToByteArray()
        assertEquals("whole\n", DeviceLogText.tail(text, cut = true))
        assertEquals("half a line\nwhole\n", DeviceLogText.tail(text, cut = false), "read from the log's first byte")
        assertEquals("one long line", DeviceLogText.tail("one long line".encodeToByteArray(), cut = true))
        assertNull(DeviceLogText.tail(ByteArray(0), cut = true), "it holds nothing")
    }
}
