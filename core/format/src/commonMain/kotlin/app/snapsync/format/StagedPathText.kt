package app.snapsync.format

import app.snapsync.domain.event.EventId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.StagedPath
import app.snapsync.domain.receiving.StagingFolder
import app.snapsync.domain.receiving.TransferTag

/** Where a received photo's bytes wait, and the text a folder of them has in a row and in a transfer's tag. */
object StagedPathText {
    /** The directory every staged file lives under — runtime identity: devices hold files under it. */
    const val ROOT: String = "download-staging"

    /**
     * Where a resource of [ref] fetched for [folder] lands: under its event, so one event's staged bytes are one
     * folder. `/` is not legal in a segment: a device id never holds one, and a key or an unrecognised event may.
     */
    fun of(folder: StagingFolder, ref: AssetRef, resourceKey: String): StagedPath {
        val leaf = "${ref.sourceDeviceId.value}/${segment(resourceKey)}"
        return StagedPath(
            when (folder) {
                is StagingFolder.Event, is StagingFolder.Unrecognised -> "$ROOT/${segment(textOf(folder))}/$leaf"
                StagingFolder.Legacy -> "$ROOT/$leaf"
            },
        )
    }

    /** Where [tag]'s transfer lands. */
    fun of(tag: TransferTag): StagedPath = of(tag.folder, tag.ref, tag.resourceKey)

    /** The folder a stored or tagged event [text] names; the empty text is the one no event was named in. */
    fun folderOf(text: String): StagingFolder =
        if (text.isEmpty()) StagingFolder.Legacy else named(text)

    /** The text [folderOf] reads back as [folder]. */
    fun textOf(folder: StagingFolder): String = when (folder) {
        is StagingFolder.Event -> folder.id.value
        is StagingFolder.Unrecognised -> folder.text
        StagingFolder.Legacy -> ""
    }

    private fun named(text: String): StagingFolder =
        EventId.parse(text)?.let(StagingFolder::Event) ?: StagingFolder.Unrecognised(text)

    private fun segment(text: String): String = text.replace('/', '_')
}
