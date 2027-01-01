package app.snapsync.composition.app

import app.snapsync.application.wake.RearmHeartbeat
import app.snapsync.application.wake.WatchLibrary
import app.snapsync.data.gallery.GrantRead
import app.snapsync.data.upload.OsUploader
import app.snapsync.data.wake.WakeArming

/** The wake's layers (`docs/patterns.md`): the wakes the app asks for — the watch
 * every wake begins with, and the re-arm it ends with. */
class WakeGraph(ports: AppPorts, services: ServicesGraph, grant: GrantRead, osUploader: OsUploader) {
    val arming: WakeArming = WakeArming(ports.wake)
    val watchLibrary: WatchLibrary = WatchLibrary(arming, services.shared.membership, grant)
    val rearm: RearmHeartbeat = RearmHeartbeat(
        arming,
        services.shared.membership,
        services.shared.clock,
        grant,
        osUploader,
        services.shared.mobileData,
    )
}
