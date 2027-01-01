package app.snapsync.ui.components

/**
 * The variant axis of the status hero: a semantic value the call site picks at RUNTIME, not a choice
 * between components. Design-time choices stay distinct components (`PrimaryButton` rather than one button with a
 * role), per the design-system rules; this one arrives from UI state, so it is a value.
 *
 * An **enum**, because neither case carries anything. A variant axis that does carry payloads lives next door as
 * [AppSyncStatus], whose `Syncing(upload, download)` and `NeedsAccess(prompt)` do. If a case here ever needs data,
 * this becomes a sealed interface.
 *
 * A case nothing constructs is removed with its last caller: nothing else would report it, because a case with no
 * callers still compiles as long as the renderer's `when` names it.
 */
enum class StatusIndicator {
    /** Indeterminate spinner: work with no measurable progress (e.g. reading persisted state). */
    Loading,

    /** A fault the user is being told about, rendered by the error banner. */
    Error,
}
