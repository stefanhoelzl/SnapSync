package app.snapsync.domain.album

import app.snapsync.domain.asset.AssetId

/**
 * Photos split into the library changes that place them in an album, [SIZE] each. The platform's add blocks its thread
 * for the whole change and was measured LINEAR, about 0.65 ms per photo on an iOS 26 simulator, so the size changes no
 * gather's total cost — it only bounds each change: about 0.3 s at 500 (decision record
 * `2026-09-21-album-gathers-retroactively` D5).
 */
class AlbumBatches private constructor(val batches: List<List<AssetId>>) {
    companion object {
        const val SIZE: Int = 500

        fun of(photos: List<AssetId>): AlbumBatches = AlbumBatches(photos.chunked(SIZE))
    }
}
