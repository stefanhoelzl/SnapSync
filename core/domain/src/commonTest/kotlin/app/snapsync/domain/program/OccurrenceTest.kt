package app.snapsync.domain.program

import kotlin.test.Test
import kotlin.test.assertEquals

class OccurrenceTest {
    @Test
    fun `what was seen before is met again`() {
        assertEquals(Occurrence.FIRST, Occurrence.of(seenBefore = false))
        assertEquals(Occurrence.AGAIN, Occurrence.of(seenBefore = true))
    }
}
