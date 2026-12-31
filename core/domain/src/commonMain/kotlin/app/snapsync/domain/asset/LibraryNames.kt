package app.snapsync.domain.asset

/** Whether the library's own name was found for every asset the app asked it for. */
enum class LibraryNames {
    COMPLETE,

    /** Some name no asset the library could hold. */
    SOME_LEFT_OUT,
    ;

    companion object {
        /** The names of a set [leftOut] of whose assets have none. */
        fun of(leftOut: Int): LibraryNames = if (leftOut > 0) SOME_LEFT_OUT else COMPLETE
    }
}
