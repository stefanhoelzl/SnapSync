package app.snapsync.launchadapters

import app.snapsync.ports.CreateOutcome
import app.snapsync.ports.ExtensionRegistry
import app.snapsync.ports.RegistrationAnswer
import app.snapsync.ports.RegistrationState
import app.snapsync.ports.TransferSession
import app.snapsync.ports.TransferSource
import app.snapsync.ports.UploadTarget

/**
 * Which of a phone's two uploaders can work in a launch: both run beside each other on a phone, and a run about one
 * takes the other away. Never a switch the app asks about — the launch composes over an adapter that cannot do it.
 */
enum class Uploaders(
    /** How the adapters file names it. */
    val key: String,
) {
    BOTH("both"),

    /** The app's own transfers only: the extension cannot be registered ([WithheldExtensionRegistry]). */
    APP("app"),

    /** The upload extension only: the app's session starts no transfer ([FullTransferSession]). */
    EXTENSION("extension"),
}

/**
 * The upload extension's registration where the launch takes the extension away: it can be removed, never added. The
 * operating system's record survives the process, so a record an earlier launch left must still be removable — and it is
 * answered as absent, so the core registers, whose leading disable removes it.
 */
internal class WithheldExtensionRegistry(private val real: ExtensionRegistry) : ExtensionRegistry {
    override val supported: Boolean get() = real.supported

    override fun isEnabled(): RegistrationState =
        if (real.supported) RegistrationState.NOT_REGISTERED else RegistrationState.UNSUPPORTED

    override suspend fun setEnabled(enabled: Boolean): RegistrationAnswer =
        if (enabled) RegistrationAnswer.Unsupported else real.setEnabled(false)
}

/**
 * The app's transfer session where the launch leaves uploading to the extension: always full, so nothing starts. What an
 * earlier launch started still finishes and is still reported. The app goes on walking the library and declaring what it
 * finds, as it does on a phone whose session is full.
 */
internal class FullTransferSession(private val real: TransferSession) : TransferSession by real {
    override suspend fun create(source: TransferSource, target: UploadTarget, tag: String): CreateOutcome =
        CreateOutcome.LIMIT_EXCEEDED
}
