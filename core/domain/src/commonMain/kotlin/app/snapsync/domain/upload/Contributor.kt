package app.snapsync.domain.upload

import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.EventId

/**
 * Whom an upload pass sends as: this [device], into its [event] — read once at the pass's entry ([UploadGate.Run]), so
 * every request and every seal of the pass names the same one.
 */
data class Contributor(val event: EventId, val device: DeviceId)
