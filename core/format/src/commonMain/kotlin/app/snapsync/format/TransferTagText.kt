package app.snapsync.format

import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.TransferTag

/**
 * A [TransferTag] as the platform keeps it with a download: its fields joined by newlines, which occur in neither a
 * device id, a sanitized key nor an event id. A tag names its event as a fourth field; one
 * started by a build before transfers named their event has three.
 */
object TransferTagText {
    private const val SEP = "\n"
    private const val DEVICE = 0
    private const val ASSET = 1
    private const val KEY = 2
    private const val EVENT = 3
    private val FIELDS = KEY + 1..EVENT + 1

    fun of(tag: TransferTag): String = listOf(
        tag.ref.sourceDeviceId.value,
        tag.ref.sourceAssetId.value,
        tag.resourceKey,
        StagedPathText.textOf(tag.folder),
    ).joinToString(SEP)

    /** The tag [text] spells, or `null` for a text no build wrote. */
    fun parse(text: String): TransferTag? = text.split(SEP).takeIf { it.size in FIELDS }?.let(::fields)

    private fun fields(parts: List<String>): TransferTag? {
        val device = DeviceId.parse(parts[DEVICE]) ?: return null
        val asset = AssetId.parse(parts[ASSET]) ?: return null
        val folder = StagedPathText.folderOf(parts.getOrElse(EVENT) { "" })
        return TransferTag(AssetRef(device, asset), parts[KEY], folder)
    }
}
