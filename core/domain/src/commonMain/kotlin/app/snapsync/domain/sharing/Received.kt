package app.snapsync.domain.sharing

import app.snapsync.domain.asset.AssetFacts
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.receiving.ReceivedMark

/**
 * What this device received through SnapSync, as echo suppression judges it — never a member's own photo:
 * - [handles]: the library asset each import created, by its identity;
 * - [marks]: the mark token ([app.snapsync.domain.receiving.ReceivedPhotoName.token]) of every received photo that is
 *   or was in the library — what still identifies one the library holds again under a NEW identity (a gallery's copy,
 *   a restore, a Photos duplicate), whose name keeps the mark (decision record `changes/keep-received-copies-out`).
 *
 * Only this device's marks count, so a marked photo that reached the member another way (AirDrop, a messenger) is
 * judged like any other photo.
 */
class Received(val handles: Set<AssetId>, val marks: Set<String>) {

    /** The copies among [assets]: a received photo's mark on an asset its import did not create. */
    fun copiesAmong(assets: List<AssetFacts>): Copies =
        assets.mapNotNull { asset -> asset.copyMark()?.let { asset.assetId to it } }.toMap().let(Copies::of)

    private fun AssetFacts.copyMark(): String? = when (val mark = mark) {
        is ReceivedMark.Marked -> mark.token.takeIf { it in marks && assetId !in handles }
        ReceivedMark.Unmarked, ReceivedMark.Unread -> null
    }

    companion object {
        /** Nothing received. */
        val NOTHING = Received(emptySet(), emptySet())
    }
}

/** The copies of received photos a read found, by the asset the library holds each as and the mark it carries. */
sealed interface Copies {
    data object None : Copies

    class Found(val assets: Map<AssetId, String>) : Copies

    companion object {
        /** [assets] as found copies — [None] when there are none. */
        fun of(assets: Map<AssetId, String>): Copies = when (assets.isEmpty()) {
            true -> None
            false -> Found(assets)
        }
    }
}
