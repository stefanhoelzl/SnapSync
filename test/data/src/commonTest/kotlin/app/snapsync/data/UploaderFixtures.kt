package app.snapsync.data

import app.snapsync.data.gallery.GrantRead
import app.snapsync.data.upload.OsUploader
import app.snapsync.ports.ExtensionRegistry
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.RegistrationAnswer
import app.snapsync.ports.RegistrationState
import kotlinx.coroutines.flow.StateFlow

/**
 * The OS's own uploader as a test plays it: an OS that [supported] carries the extension or not, the [grant] as the
 * gallery publishes it, and what the OS reads of the registration ([registered]) — each read at
 * every ask, so a test that changes one governs the next answer.
 */
internal fun osUploaderOver(
    supported: Boolean,
    grant: StateFlow<LibraryGrant>,
    registered: () -> RegistrationState = { RegistrationState.NOT_REGISTERED },
): OsUploader = OsUploader(
    object : ExtensionRegistry {
        override val supported: Boolean = supported

        override suspend fun setEnabled(enabled: Boolean): RegistrationAnswer = RegistrationAnswer.Unsupported

        override fun isEnabled(): RegistrationState = registered()
    },
    GrantRead(grant),
)
