package app.snapsync.format

import app.snapsync.domain.upload.DestinationPath
import kotlin.test.Test
import kotlin.test.assertEquals

/** An upload's destination is its URL's path, whatever host and query the request carried. */
class DestinationPathTextTest {

    @Test
    fun `the host and the query are left out`() {
        assertEquals(
            DestinationPath("/api/v2/files/A1/primary"),
            DestinationPathText.of("https://host.example/api/v2/files/A1/primary?sig=1&t=2"),
        )
    }

    @Test
    fun `a URL of a host alone is its root`() {
        assertEquals(DestinationPath("/"), DestinationPathText.of("https://host.example"))
    }
}
