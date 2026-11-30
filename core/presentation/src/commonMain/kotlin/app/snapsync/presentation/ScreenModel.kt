package app.snapsync.presentation

import app.snapsync.domain.album.AlbumContents
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.EventWindow
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.report.BuildLabel
import app.snapsync.domain.report.ReportDestination
import app.snapsync.domain.report.ReportOutcome
import app.snapsync.domain.request.ShareRequest
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.domain.time.Timestamp
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.domain.version.Store
import app.snapsync.presentation.JoinedLayer.shown
import app.snapsync.presentation.RangeResolution.resolve
import app.snapsync.presentation.ScreenModel.Companion.outsideReach
import app.snapsync.presentation.ScreenModel.Companion.view
import app.snapsync.presentation.range.EventRange
import app.snapsync.presentation.range.RangeBounds
import app.snapsync.presentation.range.RangeEditing.view
import app.snapsync.ui.state.AlbumHolds
import app.snapsync.ui.state.BuildLine
import app.snapsync.ui.state.CreateForm
import app.snapsync.ui.state.CreateStep
import app.snapsync.ui.state.JoinedEvent
import app.snapsync.ui.state.KeepOpenChoice
import app.snapsync.ui.state.KeepOpenRow
import app.snapsync.ui.state.KeepOpenSheet
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.OutsideReach
import app.snapsync.ui.state.RangeView
import app.snapsync.ui.state.RefusalCause
import app.snapsync.ui.state.ReportNotice
import app.snapsync.ui.state.ReportTarget
import app.snapsync.ui.state.UiState
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * The status container's state: what the screen shows ([ui], display values only) and the
 * domain values behind it that the taps act on ([shown]) — both produced by ONE reduction pass, so a tap acts on
 * exactly what was displayed, and the screen never sees a domain value.
 */
data class ScreenModel(val ui: UiState, val shown: Shown) {
    companion object {
        /** The bounds a member's range is picked in, around the event's `[windowStart, windowEnd]`. */
        internal fun CutoffFormatter.shareBounds(windowStart: LocalDateTime, windowEnd: LocalDateTime): RangeBounds =
            RangeBounds.aroundEvent(windowStart, windowEnd, this)

        /**
         * A form and what it resolved to — with the calendar, while it is [picking] — as the participation surface
         * shows them.
         * [permission] decides what the surface says is shared: under a partial grant, the member's selection.
         */
        internal fun RangeForm.view(
            range: ResolvedRange,
            permission: PhotoGrant,
            picking: Picking?,
        ): RangeView = RangeView(
            shareOn = shareOn,
            receiveOn = receiveOn,
            saveToAlbum = saveToAlbum,
            albumHolds = albumContents.shown,
            preset = preset,
            from = range.from,
            until = range.until,
            windowStart = range.windowStart,
            windowEnd = range.windowEnd,
            nowAvailable = range.nowAvailable,
            today = range.today,
            commitEnabled = range.commitEnabled,
            shareCount = range.shareCount,
            picker = picking?.let { it.range.view(it.bounds, range.today) },
            outside = outsideReach(range),
            sharesSelection = permission == PhotoGrant.LIMITED,
        )

        /**
         * Where [range] reaches past the event's window — said beneath the count, so a wide range never passes for the
         * event's.
         */
        internal fun outsideReach(range: ResolvedRange): OutsideReach? {
            val before = range.from < range.windowStart
            val after = range.until > range.windowEnd
            return when {
                before && after -> OutsideReach.BOTH
                before -> OutsideReach.BEFORE
                after -> OutsideReach.AFTER
                else -> null
            }
        }
    }
}

/**
 * The domain values behind what the screen shows, which a tap acts on but no screen renders.
 *
 * [store] is the build's store page, while the update notice shows: the screen only
 * names the store, and "open the store" opens this. [range] is the range the showing participation surface resolves —
 * what its calendar opens on — and [countedRange] the same while the count row shows, whose photos it counts;
 * each `null` when no surface shows it. [share] is what the joined layer's share shares: the very invite its QR
 * code shows, so the two can never differ.
 */
data class Shown(
    val store: Store? = null,
    val range: ResolvedRange? = null,
    val countedRange: ResolvedRange? = null,
    val share: ShareRequest? = null,
)

/** One reduction's layer, the range its surface resolved, and what its share shares — each `null` when it has none. */
internal class Reduced(val layer: Layer, val range: ResolvedRange? = null, val share: ShareRequest? = null)

/** A form against an event window, as the container resolves it at the moment of asking. */
internal interface WindowResolution {
    fun resolve(form: RangeForm, startsAt: EventStart, endsAt: EventEnd): ResolvedRange
}

/** The container's state flow, read at each use: the container's to replace (Orbit's test harness does). */
internal interface ScreenSource {
    fun models(): StateFlow<ScreenModel>
}

/**
 * The conversions from the domain into what the screen shows: every moment into the device's zone, through the one
 * [CutoffFormatter], and a form against an event window through the container's one resolution.
 */
internal class Display(
    private val dates: CutoffFormatter,
    private val window: WindowResolution,
) {
    /** [form] against the window from [startsAt] to [endsAt], as the container resolves it now. */
    fun resolve(form: RangeForm, startsAt: EventStart, endsAt: EventEnd): ResolvedRange =
        window.resolve(form, startsAt, endsAt)

    /** The joined membership as the joined screen states it. */
    fun event(joined: Membership): JoinedEvent = JoinedEvent(
        eventId = joined.event.id.value,
        name = joined.event.name.text,
        startsAt = dates.toLocal(joined.event.range.start),
        endsAt = dates.toLocal(joined.event.range.end),
        sharesFrom = dates.toLocal(joined.share.range.from),
        sharesUntil = dates.toLocal(joined.share.range.until),
        shares = joined.share.direction.includesUpload,
        receives = joined.share.direction.includesDownload,
        savesToAlbum = AlbumSwitch.isOn(joined.share.album),
    )

    /** The device's date. */
    fun today(): LocalDate = dates.nowLocal().date

    /**
     * Until when guests can still join [joined]'s event, for an event its host kept open past its end — whenever it was
     * created — while that date is still ahead of [now] and the event's photos are not deleted; `null` otherwise.
     */
    fun joinableUntil(joined: Membership, now: Timestamp): LocalDateTime? = joined.event.openUntil
        ?.takeIf { joined !is Membership.Deleted && it.at > joined.event.range.end.at && it.at > now }
        ?.let(dates::toLocal)

    /**
     * What a created event's range may be: anywhere in time, at most the event window long, its end time the host's.
     */
    val createBounds: RangeBounds = RangeBounds.lastingAtMost(dates)

    /**
     * The end a draft may be created with, or `null` while Create is not offered: only a complete draft has one. The
     * window checks restate what the calendar already cannot produce (an inverted or over-long range), so a regression
     * there is refused rather than submitted.
     */
    fun creatableEnd(draft: CreateDraft): LocalDateTime? {
        val until = draft.range.until?.takeIf { draft.name.isNotBlank() } ?: return null
        return until.takeIf { draft.range.from < it && dates.fitsEventWindow(draft.range.from, it) }
    }

    /** The create form as the screen shows it. */
    fun create(draft: CreateDraft): CreateForm {
        val until = draft.range.until
        return CreateForm(
            name = draft.name,
            draft = draft.session.epoch,
            picker = draft.range.view(createBounds, today()),
            // The next missing step, in the order the form asks for it — or, once there is none, how long it lasts.
            nextStep = when {
                draft.name.isBlank() -> CreateStep.Name
                until == null -> CreateStep.EndTime
                else -> CreateStep.Complete(dates.coarseDuration(draft.range.from, until))
            },
            canCreate = creatableEnd(draft) != null,
            maxDays = EventWindow.MAX.inWholeDays.toInt(),
            keepOpenRow = KeepOpenRow(draft.keepOpenDays, keepOpenChoices(until)),
            keepOpen = if (draft.askingHowLong) KeepOpenSheet(keepOpenChoices(until)) else null,
        )
    }

    /**
     * Each number of days guests can join for, beside the day it leads to for a range ending at [end] — the form's row
     * and the already-over sheet alike; no day while there is no end.
     */
    private fun keepOpenChoices(end: LocalDateTime?): List<KeepOpenChoice> = KEEP_OPEN_DAYS.map { days ->
        KeepOpenChoice(days, end?.let { dates.toLocal(dates.openFor(days, it)).date })
    }
}

/**
 * A range calendar open over a participation surface: the range it shows, held to the share-range rule around the
 * event's window ([RangeBounds.aroundEvent]) — the one instance its gestures, its view and its confirm all ask.
 */
internal data class Picking(val range: EventRange, val bounds: RangeBounds)

internal val AlbumContents.shown: AlbumHolds
    get() = when (this) {
        AlbumContents.SharedAndReceived -> AlbumHolds.SHARED_AND_RECEIVED
        AlbumContents.Received -> AlbumHolds.RECEIVED
    }

internal val DeviceRefusal.cause: RefusalCause
    get() = when (this) {
        DeviceRefusal.DEVICE_MODIFIED -> RefusalCause.DEVICE_MODIFIED
        DeviceRefusal.DEVICE_UNVERIFIABLE -> RefusalCause.DEVICE_UNVERIFIABLE
        DeviceRefusal.APP_NOT_GENUINE -> RefusalCause.APP_NOT_GENUINE
    }

/**
 * The container's display half, as a state of its own: read synchronously ([value]), and collected as distinct values —
 * so a reader of the screen sees exactly what the container last reduced, with no stage of its own between. [source] is
 * read at each use rather than once, because the container's state flow is the container's to replace (Orbit's test
 * harness does).
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class Displayed(private val source: ScreenSource) : StateFlow<UiState> {
    override val value: UiState get() = source.models().value.ui

    override val replayCache: List<UiState> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<UiState>): Nothing {
        var last: UiState? = null
        source.models().collect { model ->
            if (model.ui != last) {
                last = model.ui
                collector.emit(model.ui)
            }
        }
    }
}

internal val ReportDestination.shown: ReportTarget
    get() = when (this) {
        ReportDestination.DEVELOPER -> ReportTarget.DEVELOPER
        ReportDestination.THIS_DEVICE -> ReportTarget.THIS_DEVICE
    }

internal val ReportOutcome.shown: ReportNotice
    get() = when (this) {
        ReportOutcome.SENT -> ReportNotice.SENT
        ReportOutcome.SAVED -> ReportNotice.SAVED
        ReportOutcome.NOT_SENT -> ReportNotice.NOT_SENT
    }

internal val BuildLabel.shown: BuildLine get() = BuildLine(version, buildNumber)
