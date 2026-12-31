package app.snapsync.data.gallery

import app.snapsync.data.gallery.GalleryTranslation.assetId
import app.snapsync.domain.asset.AssetFacts
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.CaptureDate
import app.snapsync.domain.asset.LibraryNames
import app.snapsync.domain.asset.MediaKind
import app.snapsync.domain.asset.PixelArea
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.receiving.ReceivedMark
import app.snapsync.format.AssetIdText
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.GalleryAsset
import app.snapsync.ports.GalleryAssetResources
import app.snapsync.ports.PlatformAssetId
import app.snapsync.ports.ResourceKind

// The gallery's vocabulary as the selection speaks it — translations, never decisions.

object GalleryTranslation {
    private val log = Log("GalleryTranslation")

    /** The app's id for the asset the platform calls [this] ([AssetIdText]). */
    fun PlatformAssetId.assetId(): AssetId = AssetIdText.fromPlatform(value)

    /**
     * The platform's ids of the assets the app calls [this]. One the encoding never minted names no asset the library
     * could hold: it is left out, and said so.
     */
    fun Collection<AssetId>.platformIds(): Set<PlatformAssetId> =
        mapNotNullTo(linkedSetOf()) { id -> AssetIdText.platform(id)?.let(::PlatformAssetId) }
            .also { named -> missed(size - named.size) }

    private fun missed(count: Int) = when (LibraryNames.of(leftOut = count)) {
        LibraryNames.SOME_LEFT_OUT -> log.unlabelled.w("ids that name no asset of the library left out", "ids" of count)
        LibraryNames.COMPLETE -> Unit
    }

    /** What the platform says the asset is — its mark unread where the facts carry no name. */
    fun GalleryAsset.facts(): AssetFacts = facts(ReceivedMark.of(primaryFilename))

    /** What the platform says the asset is, its mark read from the resources in hand. */
    fun GalleryAssetResources.facts(): AssetFacts = asset.facts(mark())

    /**
     * The mark this asset's primary resource's name carries — [ReceivedMark.Unmarked] for an asset with no primary,
     * which has no name to carry one.
     */
    fun GalleryAssetResources.mark(): ReceivedMark =
        ReceivedMark.ofPrimary(resources.filter { it.kind.role() == ResourceRole.PRIMARY }.map { it.originalFilename })

    private fun GalleryAsset.facts(mark: ReceivedMark): AssetFacts = AssetFacts(
        assetId = id.assetId(),
        captureDate = CaptureDate.of(created),
        kind = MediaKind.of(isVideo = isVideo, isScreenshot = isScreenshot, isScreenRecording = isScreenRecording),
        isEdited = isEdited,
        pixelArea = PixelArea.of(pixelArea),
        mark = mark,
    )

    /** The place a resource of this kind takes in its asset: a still or a video is its primary, motion is live. */
    fun ResourceKind.role(): ResourceRole = when (this) {
        ResourceKind.PHOTO, ResourceKind.VIDEO -> ResourceRole.PRIMARY
        ResourceKind.PAIRED_VIDEO -> ResourceRole.LIVE
    }
}
