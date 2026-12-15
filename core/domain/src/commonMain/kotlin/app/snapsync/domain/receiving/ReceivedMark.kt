package app.snapsync.domain.receiving

/**
 * The SnapSync mark an asset's primary filename carries ([ReceivedPhotoName]), as a fact of the asset — what tells a
 * received photo the library holds again under a new identity (a gallery's copy, a restore from its recycle bin, a
 * Photos duplicate) from the member's own (decision record `changes/keep-received-copies-out`).
 *
 * A name is cheap where the platform holds it with an asset's facts (Android's `DISPLAY_NAME`, a selection's resources
 * in hand) and a resource read where it does not (an iPhone's library), so a read may leave it [Unread]: the policy
 * then asks for exactly the names it needs ([app.snapsync.domain.sharing.SelectionPolicy.needingMark]).
 */
sealed interface ReceivedMark {
    /** The name carries no mark. */
    data object Unmarked : ReceivedMark

    /** The name carries the mark of the shared photo whose token is [token]. */
    data class Marked(val token: String) : ReceivedMark

    /** The name has not been read. */
    data object Unread : ReceivedMark

    companion object {
        /** The mark [filename] carries — [Unread] when there is no name to read. */
        fun of(filename: String?): ReceivedMark = when (filename) {
            null -> Unread
            else -> ReceivedPhotoName.tokenOf(filename)?.let(::Marked) ?: Unmarked
        }

        /** The mark the first of an asset's primary [names] carries — [Unmarked] for an asset with none. */
        fun ofPrimary(names: List<String>): ReceivedMark = when (val name = names.firstOrNull()) {
            null -> Unmarked
            else -> of(name)
        }
    }
}
