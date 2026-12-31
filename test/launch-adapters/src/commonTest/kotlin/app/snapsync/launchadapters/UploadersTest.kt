package app.snapsync.launchadapters

import app.snapsync.mock.MockDevice
import app.snapsync.ports.CreateOutcome
import app.snapsync.ports.ExtensionRegistry
import app.snapsync.ports.RegistrationAnswer
import app.snapsync.ports.RegistrationState
import app.snapsync.ports.TransferNetwork
import app.snapsync.ports.TransferSession
import app.snapsync.ports.TransferSource
import app.snapsync.ports.UploadTarget
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The adapters a launch takes one uploader away with ([Uploaders]). */
class UploadersTest {

    private class Registry(override val supported: Boolean = true) : ExtensionRegistry {
        val writes = mutableListOf<Boolean>()

        override fun isEnabled() = RegistrationState.REGISTERED

        override suspend fun setEnabled(enabled: Boolean): RegistrationAnswer {
            writes += enabled
            return TOOK
        }
    }

    @Test
    fun a_withheld_registration_reads_absent_is_removed_and_is_never_added() = runTest {
        val real = Registry()
        val withheld = WithheldExtensionRegistry(real)
        assertEquals(RegistrationState.NOT_REGISTERED, withheld.isEnabled(), "so the core registers, its disable first")
        assertEquals(TOOK, withheld.setEnabled(false), "a record an earlier launch left is removed")
        assertEquals(RegistrationAnswer.Unsupported, withheld.setEnabled(true))
        assertEquals(listOf(false), real.writes, "the enable never reached the operating system")
    }

    @Test
    fun a_withheld_registration_an_operating_system_never_had_stays_unsupported() {
        val withheld = WithheldExtensionRegistry(Registry(supported = false))
        assertEquals(false, withheld.supported)
        assertEquals(RegistrationState.UNSUPPORTED, withheld.isEnabled())
    }

    @Test
    fun a_full_session_starts_nothing() = runTest {
        val real = object : TransferSession by MockDevice().uploadSession.port() {
            override suspend fun create(source: TransferSource, target: UploadTarget, tag: String): CreateOutcome =
                error("a transfer started")
        }
        val target = UploadTarget(url = "https://x.invalid", headers = emptyMap(), network = TransferNetwork.ANY)
        assertEquals(
            CreateOutcome.LIMIT_EXCEEDED,
            FullTransferSession(real).create(TransferSource.File("x"), target, "t"),
        )
    }

    private companion object {
        val TOOK = RegistrationAnswer.Answered(ok = true, domain = null, code = null)
    }
}
