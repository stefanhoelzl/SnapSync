package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.held
import app.snapsync.data.receiving.PathStatements.stranded
import app.snapsync.data.receiving.RowStatements.refsOf
import app.snapsync.data.receiving.RowStatements.valid
import app.snapsync.data.receiving.db.DownloadStoreQueries
import app.snapsync.domain.event.EventId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.DownloadState
import app.snapsync.domain.receiving.ForeignPhotos
import app.snapsync.domain.receiving.PositionMove
import app.snapsync.domain.receiving.StagedPath
import app.snapsync.domain.receiving.UnionPage
import app.snapsync.domain.receiving.UnionPhoto
import app.snapsync.domain.receiving.WithdrawnRefs
import app.snapsync.format.TimestampText

// The download store's statements that plan a union page, each inside the plan's one transaction.

object PlanStatements {
    /** [page] of [event]'s union, recorded: its [foreign] photos, and its position when it [moved]. */
    internal fun record(
        q: DownloadStoreQueries,
        event: EventId,
        page: UnionPage,
        foreign: ForeignPhotos,
        moved: PositionMove,
    ) {
        foreign.open.forEach { recordPhoto(q, event, it) }
        foreign.refs.forEach { q.insertEventRef(valid(event), valid(it.sourceDeviceId), valid(it.sourceAssetId)) }
        recordPosition(q, event, page, moved)
    }

    /** Only when it moved: a wake that found nothing new costs no durable commit. */
    private fun recordPosition(q: DownloadStoreQueries, event: EventId, page: UnionPage, moved: PositionMove) =
        when (moved) {
            PositionMove.MOVED -> q.upsertUnionCursor(valid(event), page.position, page.othersDeclared)
            PositionMove.UNMOVED -> Unit
        }

    private fun recordPhoto(q: DownloadStoreQueries, event: EventId, photo: UnionPhoto) {
        val (device, asset) = valid(photo.ref.sourceDeviceId) to valid(photo.ref.sourceAssetId)
        q.upsertAsset(device, asset, DownloadState.PENDING, TimestampText.captureText(photo.captured))
        photo.resources.forEach { r ->
            q.upsertResource(device, asset, r.key, r.url, r.role, r.contentType, r.originalFilename.value, event.value)
        }
    }

    /** Drops [event]'s rows the union no longer [listed], sparing every [claimed] import; the files it stranded. */
    internal fun withdrawn(
        q: DownloadStoreQueries,
        event: EventId,
        listed: Set<AssetRef>,
        claimed: Set<AssetRef>,
    ): List<StagedPath> {
        val stored = q.selectWithdrawable(
            valid(event),
        ) { device, asset -> device.held() to asset.held() }.executeAsList()
            .flatMap(::refsOf)
        WithdrawnRefs.of(stored, listed, claimed).refs
            .forEach { q.deleteWithdrawn(valid(it.sourceDeviceId), valid(it.sourceAssetId)) }
        return stranded(q)
    }
}
