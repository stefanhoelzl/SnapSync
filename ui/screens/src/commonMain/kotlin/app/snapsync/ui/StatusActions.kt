package app.snapsync.ui

import app.snapsync.ui.components.RangeGestures
import app.snapsync.ui.state.AppLink
import app.snapsync.ui.state.ScreenMessage

/**
 * Everything the status screen can ASK FOR, grouped by the surface that asks.
 *
 * These are the SCREEN's vocabulary and deliberately not the domain's. `model/UserCommands` exists and
 * was considered: it holds eleven commands where this holds eighteen, and the shapes do not correspond.
 * `UserCommands.commitJoin` takes a whole `JoinChoice` including `eventId` and `name`, while
 * [onConfirmJoin] takes none of them — the container supplies the event's identity from state.
 * [onCancelJoin], [onRetryLoad], [onRenameStatusConsumed] and [onConfirmSwitch] have no domain counterpart at all;
 * they are screen-local flow control. Passing `UserCommands` in would move that adaptation out of the
 * container and into the screen, which would then have to know event ids and domain argument order.
 *
 * NESTED, NOT FLAT. This held all eighteen callbacks as one list, which is where bundling stops helping:
 * a bundle of a bundle has as many fields as it has GROUPS, and the groups here are the surfaces — the
 * join gate, the joined layer, the access prompts, the switch confirmation. Seven fields for eighteen
 * callbacks, and a reader now finds a callback by asking which surface owns it.
 *
 * NO FIELD IS DEFAULTED, at either level (law "Function-typed parameters have no defaults in production",
 * `docs/architecture.md`). Every field used to default to an inert lambda so each host could wire
 * only what it needed — and three hosts copied the wiring table by hand, and one of them silently dropped
 * "Choose more photos". Every host now builds this through the ONE factory, [statusActions]
 * (`HostStatusActions.kt`), over its container, so a new action is wired once and a forgotten one does not
 * compile.
 *
 * [MenuActions.onSendDiagnostics] is wired on every build: a build with no reporting channel keeps the report on the
 * device, and the sheet says so (`UiState.reportDestination`).
 */
class StatusActions(
    val join: JoinGateActions,
    val joined: JoinedActions,
    val access: AccessActions,
    val switch: SwitchActions,
    /**
     * Opening and dismissing what is drawn over — or instead of — the joined layer.
     *
     * They are acts the screen ASKS for rather than state it holds: what is on screen is reduced,
     * so opening a dialog crosses the container like any other tap.
     * Grouped for the same reason the container groups them — they are one question.
     */
    val surfaces: SurfaceActions,

    /** What the create form asks for. */
    val create: CreateActions,
    /** What the screens standing in for the whole app ask for, each its one button. */
    val wholeScreen: WholeScreenActions,
    /**
     * The member's edits to the capture-range form, bound to the container's intents. Both decision
     * surfaces ask for the same seven, so they are one bundle rather than two identical sets.
     */
    val participation: ParticipationActions,
    /** The app menu, the report it leads to, and the word on a sent report. */
    val menu: MenuActions,
)

/**
 * What the screens that stand in for the whole app ask for — each a single button, belonging to no escalation and
 * sharing its question with nothing else.
 */
class WholeScreenActions(
    /** Open this build's store page — the update-required screen's button. */
    val onOpenStore: () -> Unit,
    /** Try again to read whether this device is in an event — the unreadable-membership screen's button. */
    val onRetryMembershipRead: () -> Unit,
)

/**
 * What the CREATE FORM asks for: the name as it is typed, the range calendar's gestures, how long others may join
 * ("until it ends" as `null`), and Create — which creates the form as the app holds it — and, for a range already over
 * left at "until it ends", the sheet's answer: how many days others may still join, or closing it unchosen.
 */
class CreateActions(
    val onName: (String) -> Unit,
    val range: RangeGestures,
    val onCreate: () -> Unit,
    val onKeepOpenChoose: (days: Int?) -> Unit,
    val onKeepOpenFor: (days: Int) -> Unit,
    val onKeepOpenDismiss: () -> Unit,
)

/**
 * What the APP MENU asks for: opening and closing it, its rows, sending the report it leads
 * to, and tapping away the word on a sent report. A group of its own because every
 * layer that offers the menu asks the same things.
 */
class MenuActions(
    // The diagnostic dump: fired by the report sheet — opened from the menu's
    // "Report a problem" or the hidden double-tap on the app-name label — carrying what the user wrote and the
    // surface they wrote it from. Here because the menu is the report's way in; the gesture is the second one.
    val onSendDiagnostics: (note: String, screen: String) -> Unit,
    val onMenuOpen: () -> Unit,
    val onMenuDismiss: () -> Unit,
    /** "Report a problem": the menu gives way to the report sheet. */
    val onReportBug: () -> Unit,
    val onOpenLink: (AppLink) -> Unit,
    val onReportNoticeDismiss: () -> Unit,
    /** The word on a page the phone did not open, tapped away. */
    val onLinkNoticeDismiss: () -> Unit,
    /** The menu's mobile-data switch: the device's choice, applied as it is flipped. */
    val onMobileData: (Boolean) -> Unit,
)

/**
 * What the JOIN GATE asks for, routed to the container intents.
 *
 * The confirm and retry carry the chosen capture-date range (`cutoff` = lower bound, `until` = upper;
 * both always present), the chosen direction, and the album opt-in. [onRetryJoin] is distinct from
 * [onConfirmJoin] because a retry commits WITHOUT passing back through the loaded phase.
 */
class JoinGateActions(
    val onConfirmJoin: () -> Unit,
    val onRetryJoin: () -> Unit,
    val onCancelJoin: () -> Unit,
    val onRetryLoad: () -> Unit,
)

/** What the JOINED layer asks for: the action cluster, and the two halves of a rename. */
class JoinedActions(
    val onLeaveEvent: () -> Unit,
    val onShareInvite: () -> Unit,
    /** The invite's QR code, shown on request and dismissed. */
    val onQrOpen: () -> Unit,
    val onQrDismiss: () -> Unit,
    // The answers to the settings' "Stop sharing these photos?": every other change
    // applies as it is made, through [StatusActions.participation]; opening and closing the settings live in
    // [StatusActions.surfaces].
    val withdrawal: WithdrawalActions,
    // Rename the joined event: the event the dialog was opened for and the
    // new name. Fired by the pen beside the heading; the outcome arrives back via `renameStatus`.
    val onRenameEvent: (String, String) -> Unit,
    // Clear the rename latch once the screen has acted on a terminal status, so a second rename starts
    // from a clean sequence rather than re-reading the previous outcome.
    val onRenameStatusConsumed: () -> Unit,
)

/**
 * The three ways a screen asks about PHOTO ACCESS — grouped because they are one escalation, not three
 * unrelated taps: request the grant, send the member to Settings when the grant can no longer be asked
 * for, and widen a partial one.
 */
class AccessActions(
    val onRequestPermission: () -> Unit,
    val onOpenSettings: () -> Unit,
    // The joined layer's "Choose more photos" tap under a partial grant: presents the system
    // limited-library picker.
    val onChoosePhotos: () -> Unit,
)

/**
 * The switch confirmation (scanning a different event while joined). [onConfirmSwitch] runs the leave and
 * nothing else, so it carries no choices — the join surface the leave reveals owns every one of them.
 */
class SwitchActions(
    val onConfirmSwitch: () -> Unit,
    val onCancelSwitch: () -> Unit,
)

/**
 * Opening and dismissing the overlays and the settings surface.
 *
 * None of these touches a port: each asks the container to change what is on screen, and the container
 * answers by reducing. That is the property `add-reconfigure-membership` D4 asked for, preserved now that
 * the answer is state rather than a screen-held flag.
 */
class SurfaceActions(
    val onConfirmLeaveOpen: () -> Unit,
    val onConfirmLeaveDismiss: () -> Unit,
    val onRenameOpen: () -> Unit,
    val onRenameDismiss: () -> Unit,
    val onOpenReconfigure: () -> Unit,
    val onCancelReconfigure: () -> Unit,
    /**
     * The diagnostic sheet, by its hidden gesture. Here with the other overlays
     * rather than on the joined layer's group, because the gesture is on the app-name label, which EVERY layer
     * renders — the same reason its flag is not layer-scoped in the state. The menu's way in is [MenuActions].
     */
    val onReportBugOpen: () -> Unit,
    val onReportBugDismiss: () -> Unit,
    /** "Report this" beside a refusal: the same sheet, its description written. */
    val onReportRefusal: (ScreenMessage) -> Unit,
)
