package app.snapsync.rig

import app.snapsync.contracts.PhotoLibrary
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.device.DeviceId
import app.snapsync.levers.EventRecord
import app.snapsync.levers.PhotoKind
import app.snapsync.levers.PublicBackendLevers
import app.snapsync.levers.UnionEntry
import app.snapsync.mock.MockManifest
import app.snapsync.mock.MockManifestAsset
import app.snapsync.mock.MockManifestResource

/**
 * [PublicBackendLevers] over [reach] — the backend's public surface, as another member or the operator's seeding reaches
 * it — so every method holds against the real `api/` as well as the mock. An omitted `event` or `device` the interface
 * marks arrives here already resolved by the channel.
 */
internal class PublicBackend(private val world: MockWorld, private val reach: BackendReach) : PublicBackendLevers {
    override suspend fun union(event: String?): List<UnionEntry> = reach.unionOf(named(event)).map { a ->
        UnionEntry(a.deviceId, a.assetId, a.resources.map { it.role.value })
    }

    override suspend fun event(event: String?): EventRecord {
        val id = named(event)
        val (registered, name) = reach.eventOf(id)
        return EventRecord(registered, name, reach.closedAtOf(id))
    }

    override suspend fun objects(device: String?, event: String?): List<String> =
        reach.objectsOf(named(event), named(device)).sorted()

    override suspend fun foreignDevice(
        device: String,
        assets: List<String>,
        event: String?,
        kind: PhotoKind?,
        filename: String?,
        final: Boolean?,
        uploading: List<String>?,
        sealedFilename: String?,
    ): String {
        val who = deviceId(device)
        require(assets.isNotEmpty()) { "assets must name at least one asset" }
        val motion = kind == PhotoKind.MOTION_PHOTO
        val manifest = assets.map { foreignAsset(it, resourcesOf(kind ?: PhotoKind.PHOTO, filename)) }
        val bytes = if (motion) PhotoLibrary.motionPhoto else null
        return addForeignDevice(
            who,
            manifest,
            event ?: world.joinedEventId(),
            bytes,
            final == true,
            uploading.orEmpty().toSet(),
            sealedFilename,
        )
    }

    /** What a photo of [kind] is made of, its file named [name] — omitted, as a phone's camera names such a file. */
    private fun resourcesOf(kind: PhotoKind, name: String?): List<MockManifestResource> = when (kind) {
        PhotoKind.PHOTO -> listOf(primary("image/heic", name ?: "IMG.HEIC"))
        PhotoKind.MOTION_PHOTO -> listOf(primary("image/jpeg", name ?: MOTION_FILENAME))
        PhotoKind.LIVE_PHOTO -> listOf(
            primary("image/heic", name ?: "IMG.HEIC"),
            MockManifestResource(ResourceRole.LIVE, "video/quicktime", "IMG.MOV"),
        )
        PhotoKind.VIDEO -> listOf(primary("video/quicktime", name ?: "IMG.MOV"))
        PhotoKind.UNKNOWN_TYPE -> listOf(primary("application/octet-stream", name ?: "IMG.BIN"))
    }

    private fun primary(contentType: String, name: String) =
        MockManifestResource(ResourceRole.PRIMARY, contentType, name)

    override suspend fun foreignDeviceLeave(device: String, event: String?) {
        reach.leave(named(event), deviceId(device).value)
    }

    override suspend fun foreignDeviceRename(device: String, name: String, event: String?) {
        reach.rename(named(event), deviceId(device).value, name)
    }

    override suspend fun foreignDeviceSealedRename(device: String, sealedMeta: String, event: String?) {
        reach.renameSealed(named(event), deviceId(device).value, sealedMeta)
    }

    override suspend fun foreignDeviceReceived(device: String, event: String?) {
        reach.reportReceived(named(event), deviceId(device).value)
    }

    /**
     * A fellow member through the backend's public surface: [who] joins [event] — or an event the backend mints for it —
     * uploads every resource's bytes where the app's uploader addresses them — but [uploading]'s, still on its phone —
     * and publishes its manifest. Returns the event.
     */
    private suspend fun addForeignDevice(
        who: DeviceId,
        assets: List<MockManifestAsset>,
        event: String?,
        bytes: ByteArray?,
        final: Boolean,
        uploading: Set<String>,
        sealedFilename: String?,
    ): String {
        val eventId = event ?: reach.createEvent(FOREIGN_EVENT_NAME, FOREIGN_EVENT_START)
        reach.join(eventId, who.value)
        assets.filterNot { it.assetId.value in uploading }.forEach { asset ->
            asset.resources.forEach {
                if (bytes != null) {
                    reach.upload(who.value, asset.assetId, it, bytes, eventId, sealedFilename)
                } else {
                    reach.upload(who.value, asset.assetId, it, eventId = eventId, asUploaded = sealedFilename)
                }
            }
        }
        reach.publish(eventId, MockManifest(deviceId = who, assets = assets, final = final))
        return eventId
    }

    /** [device] as a device id, refused — before anything reaches the backend — unless it is a canonical UUID. */
    private fun deviceId(device: String): DeviceId =
        requireNotNull(DeviceId.parse(device)) { "device must be a device id — a canonical UUID — was '$device'" }

    private fun named(id: String?): String = requireNotNull(id) { "the channel names the joined event and this device" }

    private companion object {
        const val MOTION_FILENAME = "PXL_MOTION.MP.jpg"
        const val FOREIGN_EVENT_NAME = "Anna's Birthday"
        const val FOREIGN_EVENT_START = "2026-01-01T00:00:00Z"
    }
}
