package app.snapsync.composition.app

import app.snapsync.application.mobiledata.SetMobileData
import app.snapsync.application.sharing.CountOwnPhotos
import app.snapsync.data.foreground.AppForeground
import app.snapsync.data.network.NetworkReadings
import app.snapsync.data.network.NetworkSightings
import app.snapsync.data.network.NetworkStatus
import app.snapsync.data.sharing.AdmittedPhotos
import app.snapsync.data.sharing.OwnPhotos
import app.snapsync.data.store.ChangedElsewhere
import app.snapsync.domain.sharing.SharingProgressRead
import app.snapsync.inbound.CompositionOnly
import app.snapsync.ports.NetworkMonitor
import app.snapsync.query.mobiledata.MobileDataQuery
import app.snapsync.query.mobiledata.MobileDataStatuses
import app.snapsync.query.mobiledata.StoredMobileDataQuery
import app.snapsync.query.network.NetworkStatusQuery
import app.snapsync.query.network.ShownNetworkStatusQuery
import app.snapsync.query.sharing.SharingProgressQuery
import app.snapsync.scheduling.Runtime
import app.snapsync.scheduling.SharedState
import kotlinx.coroutines.flow.StateFlow

/**
 * The joined screen's status (`docs/patterns.md`): the member's admitted photos and the use case that counts them, the
 * sharing progress followed from the shared database, and what another process's commit is announced on.
 */
class StatusGraph(
    services: ServicesGraph,
    receiving: ReceivingGraph,
    ownPhotos: OwnPhotos,
    foreground: AppForeground,
    uploader: UploaderGraph,
    runtime: Runtime,
) {
    /** The total `N`, as last counted or walked: the upload's own, which every walk updates. */
    val admitted: AdmittedPhotos = uploader.layers.admitted

    /** The count of the total, a step of the opening, a join, a settings change and a selection change. */
    val count: CountOwnPhotos = CountOwnPhotos(services.shared.membership, receiving.received, ownPhotos, admitted)

    /** How far the member's photos are shared. */
    @OptIn(CompositionOnly::class)
    val sharing: StateFlow<SharingProgressRead> = SharedState(runtime).of(
        SharingProgressQuery(
            foreground,
            services.shared.records.changes,
            services.shared.membership,
            uploader.progress,
            admitted,
        ).progress,
        SharingProgressRead.NotYetRead,
    )

    /** The app's stores, as the `Databases` port names them when the upload extension committed to one. */
    val changedElsewhere: ChangedElsewhere = ChangedElsewhere(services.shared.records, receiving.file)
}

/** The mobile-data choice's layers: the change the menu's switch runs, the status it is answered on, and the read. */
class MobileDataGraph(services: ServicesGraph) {
    val statuses: MobileDataStatuses = MobileDataStatuses()
    val set: SetMobileData = SetMobileData(services.shared.mobileData)
    val query: MobileDataQuery = StoredMobileDataQuery(services.shared.mobileData, statuses)
}

/**
 * The app's network watch — the app says when it cannot reach the network — over the [NetworkMonitor] port: what it
 * tells, what the app sees of it while it is in front, and the screen's read.
 */
class NetworkGraph(monitor: NetworkMonitor, foreground: AppForeground) {
    /** What the member is told about the network, and when a missing one returns. */
    val status: NetworkStatus = NetworkStatus()

    /** The platform's readings while the app is in front — its monitor runs only then. */
    val sightings: NetworkSightings = NetworkSightings(NetworkReadings(monitor), foreground)

    /** The screen's read of [status]. */
    val query: NetworkStatusQuery = ShownNetworkStatusQuery(status)
}
