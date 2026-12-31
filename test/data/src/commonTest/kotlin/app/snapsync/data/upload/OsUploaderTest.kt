package app.snapsync.data.upload

import app.snapsync.domain.upload.OsUploaderAdmission
import app.snapsync.domain.upload.OsUploaderStanding
import app.snapsync.mock.osUploaderOver
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.RegistrationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

/** The OS's own uploader as the app asks about it: may it be registered now, and does the OS confirm it is. */
class OsUploaderTest {

    private val grant = MutableStateFlow(LibraryGrant.GRANTED)
    private var state = RegistrationState.REGISTERED
    private var asked = 0

    private fun uploader(supported: Boolean = true) = osUploaderOver(
        supported,
        grant,
        registered = { state.also { asked++ } },
    )

    @Test
    fun `registrable under a full grant on an OS that carries it, read fresh at every ask`() {
        assertEquals(OsUploaderAdmission.REGISTRABLE, uploader().admission())
        grant.value = LibraryGrant.LIMITED
        assertEquals(OsUploaderAdmission.NOT_REGISTRABLE, uploader().admission())
        grant.value = LibraryGrant.GRANTED
        assertEquals(OsUploaderAdmission.NOT_REGISTRABLE, uploader(supported = false).admission())
        assertEquals(0, asked, "whether it may be registered asks the OS nothing")
    }

    @Test
    fun `the OS is asked whether it is registered only while it may be`() {
        assertEquals(OsUploaderStanding.CONFIRMED, uploader().standing())
        state = RegistrationState.NOT_REGISTERED
        assertEquals(OsUploaderStanding.NOT_CONFIRMED, uploader().standing())
        state = RegistrationState.UNSUPPORTED
        assertEquals(OsUploaderStanding.NOT_CONFIRMED, uploader().standing())
        assertEquals(3, asked)

        grant.value = LibraryGrant.DENIED
        state = RegistrationState.REGISTERED
        assertEquals(OsUploaderStanding.NOT_CONFIRMED, uploader().standing())
        assertEquals(3, asked, "not asked under a grant that makes its answer meaningless")
    }
}
