package app.snapsync.domain.network

/** What the app sees of the network at a moment: a reading, or nothing, because nobody is looking. */
sealed interface NetworkSighting {
    /** The operating system's reading, while the app is in front. */
    data class Reading(val access: NetworkAccess) : NetworkSighting

    /** The app is away: the network is not watched, and nothing is told of it. */
    data object NotWatched : NetworkSighting
}
