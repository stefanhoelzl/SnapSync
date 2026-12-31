package app.snapsync.domain.asset

import kotlin.test.Test
import kotlin.test.assertEquals

/** Whether every asset asked for has a name in the library. */
class LibraryNamesTest {
    @Test
    fun one_asset_without_a_name_leaves_the_names_incomplete() {
        assertEquals(LibraryNames.COMPLETE, LibraryNames.of(leftOut = 0))
        assertEquals(LibraryNames.SOME_LEFT_OUT, LibraryNames.of(leftOut = 1))
    }
}
