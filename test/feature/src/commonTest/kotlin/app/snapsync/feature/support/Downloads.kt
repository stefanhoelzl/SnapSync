@file:OptIn(AppProcessOnly::class)

package app.snapsync.feature.support

import app.snapsync.data.backend.BackendExchange
import app.snapsync.data.backend.BackendTarget
import app.snapsync.data.backend.DeliveryContext
import app.snapsync.data.backend.VersionObserver
import app.snapsync.data.mobiledata.MobileDataStore
import app.snapsync.data.receiving.DownloadDatabaseFile
import app.snapsync.data.receiving.DownloadStore
import app.snapsync.data.receiving.DownloadTransfers
import app.snapsync.data.receiving.ReceivingCounts
import app.snapsync.data.receiving.StagingArea
import app.snapsync.data.time.WallClock
import app.snapsync.inbound.AppProcessOnly
import app.snapsync.inbound.CompositionOnly
import app.snapsync.mock.fixedClock
import app.snapsync.mock.inMemoryFiles
import app.snapsync.mock.inMemoryPreferences
import app.snapsync.ports.Databases
import app.snapsync.ports.Download
import app.snapsync.ports.DownloadHandlers
import app.snapsync.ports.HttpRequest
import app.snapsync.ports.HttpResult
import app.snapsync.ports.HttpTransport
import app.snapsync.ports.StartResult
import app.snapsync.ports.TransferNetwork
import kotlin.time.Instant

/**
 * What the download store says of how far this device received, over [databases] — the store as the app composes it,
 * for the tests whose subject reads its counts. Nothing here starts a transfer: the session starts nothing.
 */
fun receivingCounts(databases: Databases): ReceivingCounts = ReceivingCounts(
    DownloadStore(
        DownloadDatabaseFile(databases),
        StagingArea(inMemoryFiles()),
        DownloadTransfers(
            NoDownloads,
            MobileDataStore(inMemoryPreferences()),
            BackendExchange(
                object : HttpTransport {
                    override suspend fun send(request: HttpRequest): HttpResult = request.let {
                        HttpResult.Unreachable("no backend in this test")
                    }
                },
                NoTarget,
                NoVersions,
                DeliveryContext(),
            ),
            WallClock(fixedClock(Instant.parse("2026-07-14T12:00:00Z"))),
        ),
    ),
)

/** A download session that starts nothing: these tests read what the store holds, never what it fetches. */
private object NoDownloads : Download {
    @CompositionOnly
    override fun inbound(handlers: DownloadHandlers) = Unit

    override fun start(url: String, headers: Map<String, String>, tag: String, network: TransferNetwork) =
        StartResult.NotStarted

    override suspend fun cancelAll() = Unit
}

private object NoTarget : BackendTarget {
    override val base = "https://backend.test/api/v2"
    override val declaredVersion = "1.0"
}

private object NoVersions : VersionObserver {
    override suspend fun observe(answer: app.snapsync.domain.trust.BackendAnswer) = Unit
}
