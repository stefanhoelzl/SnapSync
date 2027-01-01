package app.snapsync.domain.upload

import kotlin.test.Test
import kotlin.test.assertEquals

/** One hold spans the transfers the process carries, from the first one's start to the last one's end. */
class CarriedTransfersTest {

    @Test
    fun `the first transfer begins the hold and a later one finds it held`() {
        assertEquals(HoldStart.BEGIN, CarriedTransfers().onStart())
        assertEquals(HoldStart.HELD, CarriedTransfers().with("A").onStart())
        assertEquals(HoldStart.BEGIN, CarriedTransfers().with("A").without("A").onStart())
    }

    @Test
    fun `only the last transfer's end ends the hold`() {
        val two = CarriedTransfers().with("A").with("B")
        assertEquals(HoldEnd.NEEDED, two.onEnd("A"))
        assertEquals(HoldEnd.END, two.without("A").onEnd("B"))
        assertEquals(HoldEnd.NEEDED, two.without("A").onEnd("C"), "a transfer these do not carry ends nothing")
        assertEquals(HoldEnd.NEEDED, CarriedTransfers().onEnd("A"))
    }
}
