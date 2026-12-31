package app.snapsync.domain.upload

import app.snapsync.domain.sharing.PhotoAccess
import kotlin.test.Test
import kotlin.test.assertEquals

/** Whether the upload extension may be registered, and whether the OS confirms it is. */
class OsUploaderTest {

    @Test
    fun `never registrable below 26_1 whatever the grant`() {
        for (access in PhotoAccess.entries) {
            assertEquals(
                OsUploaderAdmission.NOT_REGISTRABLE,
                OsUploaderAdmission.of(OsSupport.NOT_CARRIED, access),
                "$access",
            )
        }
    }

    @Test
    fun `registrable exactly under a full grant`() {
        for (access in PhotoAccess.entries) {
            val expected = if (access == PhotoAccess.FULL) OsUploaderAdmission.REGISTRABLE else OsUploaderAdmission.NOT_REGISTRABLE
            assertEquals(expected, OsUploaderAdmission.of(OsSupport.CARRIED, access), "$access")
        }
    }

    @Test
    fun `only a registrable extension the OS reads as registered is confirmed`() {
        assertEquals(
            OsUploaderStanding.CONFIRMED,
            OsUploaderStanding.of(OsUploaderAdmission.REGISTRABLE, OsRegistration.REGISTERED),
        )
        for (answer in listOf(OsRegistration.NOT_REGISTERED, OsRegistration.UNSUPPORTED, OsRegistration.NOT_ASKED)) {
            assertEquals(
                OsUploaderStanding.NOT_CONFIRMED,
                OsUploaderStanding.of(OsUploaderAdmission.REGISTRABLE, answer),
                "$answer",
            )
        }
        assertEquals(
            OsUploaderStanding.NOT_CONFIRMED,
            OsUploaderStanding.of(OsUploaderAdmission.NOT_REGISTRABLE, OsRegistration.REGISTERED),
        )
    }

    @Test
    fun `the OS carries the extension where the platform says so`() {
        assertEquals(OsSupport.CARRIED, OsSupport.of(carried = true))
        assertEquals(OsSupport.NOT_CARRIED, OsSupport.of(carried = false))
    }

    @Test
    fun `a switch is on unless a test build pins it off`() {
        assertEquals(
            listOf(ExtensionSwitch.ON, ExtensionSwitch.ON, ExtensionSwitch.OFF),
            listOf(null, true, false).map(ExtensionSwitch::of),
        )
        assertEquals(
            listOf(AppUploaderSwitch.ON, AppUploaderSwitch.ON, AppUploaderSwitch.OFF),
            listOf(null, true, false).map(AppUploaderSwitch::of),
        )
    }
}
