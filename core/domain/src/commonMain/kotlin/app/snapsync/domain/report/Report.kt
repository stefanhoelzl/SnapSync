package app.snapsync.domain.report

/**
 * What the screen contributes to a bug report: the opaque label of the surface it was sent from, and [shown] — what
 * that surface displayed, keyed as the report keys it (`shown_shared`, `shown_received`). Both recorded verbatim: a
 * report exists to catch the screen disagreeing with the stores, so it carries what was rendered rather than a
 * re-derivation.
 */
data class ReportContext(
    val screen: String,
    val shown: Map<String, String> = emptyMap(),
    val origin: ReportOrigin = ReportOrigin.MENU,
)

/**
 * What became of a bug report the user confirmed, as the app briefly says it: handed
 * to the reporting service, kept on this device, or neither. [SENT] is a hand-off, never a delivery — the channel
 * may queue and retry, and nothing reports back.
 */
enum class ReportAnswer { SENT, SAVED, NOT_SENT }

/**
 * The build's version and build number as the app menu shows them.
 */
data class BuildLabel(val version: String, val buildNumber: String)

/**
 * Where a bug report goes — a constant of the build: a distributed build sends it to
 * the developer's error-tracking service; a build that reports nowhere keeps it on this device.
 */
enum class ReportDestination { DEVELOPER, THIS_DEVICE }

/** Where a bug report was opened from. */
enum class ReportOrigin {
    MENU,

    /** "Report this" beside a refusal: only then does the report carry the refused verification's facts. */
    REFUSAL,
}
