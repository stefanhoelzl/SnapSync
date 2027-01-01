package app.snapsync.buildlogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JavaLiteralTest {
    @Test
    fun `a quote and a backslash are escaped`() {
        assertEquals("\"a\\\\b\\\"c\"", JavaLiteral.of("a\\b\"c"))
        assertEquals("\"\"", JavaLiteral.of(""))
    }

    @Test
    fun `a control character is refused`() {
        assertFailsWith<IllegalArgumentException> { JavaLiteral.of("https://key@host/1\n") }
    }
}
