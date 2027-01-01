package app.snapsync.buildlogic

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PinnedTest {
    private val abc = "abc".toByteArray()

    @Test
    fun `the pinned bytes pass`() {
        assertContentEquals(abc, Pinned.checked("https://host/a", abc, ABC_SHA256))
    }

    @Test
    fun `changed bytes fail naming the file`() {
        val failure = assertFailsWith<IllegalStateException> {
            Pinned.checked("https://host/a", "abd".toByteArray(), ABC_SHA256)
        }
        assertTrue("https://host/a" in failure.message!! && ABC_SHA256 in failure.message!!, failure.message)
    }

    private companion object {
        /** FIPS 180-2's first example. */
        const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
