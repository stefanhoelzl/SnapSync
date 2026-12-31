package app.snapsync.domain.store

import kotlin.test.Test
import kotlin.test.assertEquals

class StoreVerdictsTest {
    @Test
    fun `a guarded write landed when it changed a row`() {
        assertEquals(GuardedWrite.MISSED, GuardedWrite.of(changedRows = 0))
        assertEquals(GuardedWrite.LANDED, GuardedWrite.of(changedRows = 1))
        assertEquals(GuardedWrite.LANDED, GuardedWrite.of(changedRows = 2))
    }

    @Test
    fun `the copy of an older build's records is complete once every source is in`() {
        val sources = listOf("membership", "albums")
        assertEquals(LegacyProgress.PENDING, LegacyProgress.of(sources, emptySet()))
        assertEquals(LegacyProgress.PENDING, LegacyProgress.of(sources, setOf("albums")))
        assertEquals(LegacyProgress.COMPLETE, LegacyProgress.of(sources, setOf("albums", "membership", "retired")))
    }
}
