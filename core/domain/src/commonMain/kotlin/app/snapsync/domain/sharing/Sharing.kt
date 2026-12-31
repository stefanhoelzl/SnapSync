package app.snapsync.domain.sharing

/** What a membership does with this member's own photos — [SelectionPolicy.sharing], the one place it is decided. */
enum class Sharing {
    /** Its direction includes upload: its range and exclusions say which photos. */
    SHARES,

    /** Its direction is receive only: nothing is walked, and nothing sent. */
    SHARES_NOTHING,
}
