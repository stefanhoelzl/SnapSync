package app.snapsync.gallery

import app.snapsync.control.Verifies
import app.snapsync.ports.ResourceKind
import platform.Photos.PHAssetResourceTypeAdjustmentBasePhoto
import platform.Photos.PHAssetResourceTypeAdjustmentData
import platform.Photos.PHAssetResourceTypeAlternatePhoto
import platform.Photos.PHAssetResourceTypeAudio
import platform.Photos.PHAssetResourceTypeFullSizePairedVideo
import platform.Photos.PHAssetResourceTypeFullSizePhoto
import platform.Photos.PHAssetResourceTypeFullSizeVideo
import platform.Photos.PHAssetResourceTypePairedVideo
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The `PHAssetResourceType` → [ResourceKind] table.
 *
 * A table over Apple's ABI asserted as bare integers against bare integers is one no JVM run can disagree with and no
 * gate can see, because an ABI decoder written in primitives is indistinguishable from arithmetic. Here the
 * assertions name the SDK's own constants, so a value moving under us is a red test rather than a silently dropped
 * resource.
 */
class PhotoKitResourceKindTest {

    @Test
    fun `original resource types map to their kinds and audio to none`() {
        assertEquals(ResourceKind.PHOTO, photoKitResourceKind(PHAssetResourceTypePhoto))
        assertEquals(ResourceKind.VIDEO, photoKitResourceKind(PHAssetResourceTypeVideo))
        assertEquals(ResourceKind.PAIRED_VIDEO, photoKitResourceKind(PHAssetResourceTypePairedVideo))
        assertNull(photoKitResourceKind(PHAssetResourceTypeAudio), "an audio-only item is no photo")
    }

    // A filter is an edit: Photos keeps the original and renders the filtered full-size photo beside it. Reading only the
    // original is this table's decision.
    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only the original is uploaded, complete",
        scenario = "An edit is not shared",
    )
    fun `edit artifacts and raw alternates are dropped`() {
        val dropped = listOf(
            PHAssetResourceTypeAlternatePhoto, // RAW
            PHAssetResourceTypeFullSizePhoto,
            PHAssetResourceTypeFullSizeVideo,
            PHAssetResourceTypeAdjustmentData,
            PHAssetResourceTypeAdjustmentBasePhoto,
            PHAssetResourceTypeFullSizePairedVideo,
        )
        dropped.forEach { assertNull(photoKitResourceKind(it), "type $it should be dropped") }
    }

    @Test
    fun `a future or unknown type is dropped rather than guessed`() {
        // Absence is one answer for "unknown" and "deliberately not carried" — the caller skips the
        // resource either way, so the collapse costs nothing.
        assertNull(photoKitResourceKind(99L))
    }

    @Test
    fun `an edited live photo yields only its originals`() {
        // An edited Live Photo exposes its originals (photo + pairedVideo) alongside edit artifacts
        // (a full-size render, adjustment data, a full-size paired video). Only the originals survive.
        val exposed = listOf(
            PHAssetResourceTypePhoto,
            PHAssetResourceTypePairedVideo,
            PHAssetResourceTypeFullSizePhoto,
            PHAssetResourceTypeAdjustmentData,
            PHAssetResourceTypeFullSizePairedVideo,
        )
        assertEquals(
            listOf(ResourceKind.PHOTO, ResourceKind.PAIRED_VIDEO),
            exposed.mapNotNull { photoKitResourceKind(it) },
        )
    }
}
