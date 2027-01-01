package app.snapsync.domain.upload

/**
 * The transfers the app's own process carries now, by tag, and when the background time held for them begins and ends.
 */
class CarriedTransfers private constructor(private val tags: Set<String>) {
    constructor() : this(emptySet())

    /** The transfer tagged [tag] starts. */
    fun with(tag: String): CarriedTransfers = CarriedTransfers(tags + tag)

    /** The transfer tagged [tag] ended. */
    fun without(tag: String): CarriedTransfers = CarriedTransfers(tags - tag)

    /** What one more transfer needs: the first one begins the hold, a later one finds it held. */
    fun onStart(): HoldStart = if (tags.isEmpty()) HoldStart.BEGIN else HoldStart.HELD

    /** What the end of [tag]'s transfer leaves: the last one's ends the hold; one these do not carry ends nothing. */
    fun onEnd(tag: String): HoldEnd = if (tags == setOf(tag)) HoldEnd.END else HoldEnd.NEEDED
}

/** What a transfer's start does to the background time held for the running ones. */
enum class HoldStart { BEGIN, HELD }

/** What a transfer's end leaves of the background time held for the running ones. */
enum class HoldEnd { END, NEEDED }
