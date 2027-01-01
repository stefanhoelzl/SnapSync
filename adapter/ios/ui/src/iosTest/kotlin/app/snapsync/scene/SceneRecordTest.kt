package app.snapsync.scene

import kotlin.test.Test
import kotlin.test.assertEquals

private const val ACTIVE = 0L
private const val BACKGROUND = 2L

/** What [SceneRecord.scene] hands out and counts — the one way to a scene, so the rebuild signal misses none. */
class SceneRecordTest {
    private val record = SceneRecord()

    private fun pull(state: Long, live: String? = "live") = record.scene(state, { live }, { "placeholder" })

    @Test
    fun `a process woken in the background gets a placeholder and its first activation replaces it once`() {
        assertEquals("placeholder", pull(BACKGROUND).scene)
        assertEquals(1, record.generation, "the placeholder is counted, so it is replaced")
        record.markActive()
        assertEquals("live", pull(ACTIVE).scene)
        assertEquals("live", pull(BACKGROUND).scene, "a scene once composed is kept")
        assertEquals(1, record.generation, "a live scene asks for no rebuild")
    }

    @Test
    fun `a live scene handed out first asks for no rebuild`() {
        record.markActive()
        assertEquals(SceneMode.Live, pull(ACTIVE).mode)
        assertEquals(SCENE_GENERATION_INITIAL, record.generation)
    }

    @Test
    fun `a screen that cannot be built yet is a placeholder and is counted as one`() {
        val handedOut = pull(ACTIVE, live = null)
        assertEquals("placeholder", handedOut.scene)
        assertEquals(SceneMode.Deferred, handedOut.mode)
        assertEquals(1, record.generation, "the next activation replaces it")
    }
}
