package app.snapsync.presentation

import app.snapsync.control.Verifies
import app.snapsync.domain.event.CreationAnswer
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.service.ServiceFault
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.domain.sharing.SharingProgressRead
import app.snapsync.presentation.JoinedLayer.shown
import app.snapsync.presentation.Switches.mobileData
import app.snapsync.presentation.UiIntents.onIntent
import app.snapsync.query.membership.MembershipShown
import app.snapsync.testids.testEventId
import app.snapsync.ui.state.JoinPhase
import app.snapsync.ui.state.KeepOpenChoice
import app.snapsync.ui.state.KeepOpenRow
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.RangeChoice
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.orbitmvi.orbit.test.testWithInternalState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The range calendars' intents (capabilities `create-event`, `join-event`): each gesture reaches the open calendar, or
 * else the create form's; the calendar over the join gate opens on the resolved range, takes its span on OK, and closes
 * unchanged on Cancel; and Create creates only a form that may be created. The clock reads Thursday 9 July 2026, 12:00.
 */
class RangeIntentsTest {

    @Test
    fun `every gesture reaches the create form's calendar`() = runTest {
        host(backgroundScope).testWithInternalState(this) {
            runOnCreate()
            val on = containerHost
            on.onIntent(UiIntent.RangeDay(day(10)))
            testScheduler.runCurrent()
            assertEquals(day(10), picker().endDay)
            on.onIntent(UiIntent.RangeDragEnd(day(12)))
            testScheduler.runCurrent()
            assertEquals(day(12), picker().endDay)
            on.onIntent(UiIntent.RangeDragStart(day(8)))
            testScheduler.runCurrent()
            assertEquals(day(8), picker().from.date)
            on.onIntent(UiIntent.RangeSweep(day(14), day(16)))
            testScheduler.runCurrent()
            assertEquals(day(14) to day(16), picker().from.date to picker().endDay)
            on.onIntent(UiIntent.RangeFromHour(9))
            testScheduler.runCurrent()
            on.onIntent(UiIntent.RangeFromMinute(30))
            testScheduler.runCurrent()
            assertEquals(LocalDateTime(2026, 7, 14, 9, 30), picker().from)
            on.onIntent(UiIntent.RangeUntilMinuteDrag)
            testScheduler.runCurrent()
            assertEquals(12, picker().untilHour, "a blank end hour fills with the clock's")
            on.onIntent(UiIntent.RangeUntilHour(18))
            testScheduler.runCurrent()
            on.onIntent(UiIntent.RangeUntilMinute(15))
            testScheduler.runCurrent()
            assertEquals(LocalDateTime(2026, 7, 16, 18, 15), picker().until)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `Create creates only a form that may be created and creates what it shows`() = runTest {
        val created = mutableListOf<Triple<String, EventStart, app.snapsync.domain.event.EventEnd>>()
        host(backgroundScope, created = { n, s, e, _ -> created += Triple(n, s, e) }).testWithInternalState(this) {
            runOnCreate()
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.CreateName("Party"))
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertTrue(created.isEmpty(), "no end time yet: $created")
            containerHost.onIntent(UiIntent.RangeUntilHour(13))
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangeUntilMinute(0))
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertEquals(
                listOf(
                    Triple(
                        "Party",
                        EventStart(timestamp("2026-07-09T12:00:00Z")),
                        EventEnd(timestamp("2026-07-09T13:00:00Z")),
                    ),
                ),
                created,
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `the join gate's calendar opens on the resolved range then takes its span or closes unchanged`() = runTest {
        host(backgroundScope).testWithInternalState(this) {
            runOnCreate()
            // Nothing to open, and nothing open to take or close: inert.
            val before = containerHost.screen.value
            containerHost.onIntent(UiIntent.RangePickerOpen)
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangePickerConfirm)
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangePickerDismiss)
            testScheduler.runCurrent()
            assertEquals(before, containerHost.screen.value)

            containerHost.onInvite(invited(testEventId(EVENT_ID), null))
            awaitShown { (it.joining?.phase as? JoinPhase.Detailed)?.step == JoinPhase.Detailed.Step.Ready }

            containerHost.onIntent(UiIntent.RangePickerOpen)
            testScheduler.runCurrent()

            testScheduler.runCurrent()
            val opened = assertNotNull(shownRange().picker)
            assertEquals(
                LocalDateTime(2026, 7, 4, 18, 0) to LocalDateTime(2026, 7, 20, 18, 0),
                opened.from to opened.until,
            )
            containerHost.onIntent(UiIntent.RangePickerDismiss)
            testScheduler.runCurrent()
            assertNull(shownRange().picker, "Cancel closes the calendar")
            assertEquals(RangeChoice.EVENT_START, shownRange().preset, "and changes nothing")

            containerHost.onIntent(UiIntent.RangePickerOpen)
            testScheduler.runCurrent()

            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangeDay(day(13)))
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangePickerConfirm)
            testScheduler.runCurrent()
            assertNotNull(shownRange().picker, "a range without its last day is not taken")
            containerHost.onIntent(UiIntent.RangeDay(day(15)))
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangePickerConfirm)
            testScheduler.runCurrent()
            awaitShown { it.joining?.range?.preset == RangeChoice.CUSTOM }
            assertNull(shownRange().picker)
            assertEquals(
                LocalDateTime(2026, 7, 13, 18, 0) to LocalDateTime(2026, 7, 15, 18, 0),
                shownRange().from to shownRange().until,
            )

            // A preset closes the calendar it sits on.
            containerHost.onIntent(UiIntent.RangePickerOpen)
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.RangePreset(RangeChoice.EVENT_START))
            testScheduler.runCurrent()
            awaitShown { it.joining?.range?.preset == RangeChoice.EVENT_START }
            assertNull(shownRange().picker)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `a range already over asks how long guests have to join before anything is created`() = runTest {
        val created = mutableListOf<Created>()
        host(backgroundScope, created = { n, s, e, o -> created += Created(n, s, e, o) }).testWithInternalState(this) {
            runOnCreate()
            pastRange { testScheduler.runCurrent() }
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertTrue(created.isEmpty(), "nothing is created yet: $created")
            val sheet = assertNotNull(form().keepOpen, "the sheet asks")
            assertEquals(
                listOf(1 to day(10), 7 to day(16), 14 to day(23), 30 to LocalDate(2026, 8, 8)),
                sheet.choices.map { it.days to it.until },
                "each choice beside the day it leads to",
            )

            // Cancelling keeps the draft.
            val draft = form().copy(keepOpen = null)
            containerHost.onIntent(UiIntent.KeepOpenDismiss)
            testScheduler.runCurrent()
            assertEquals(draft, form(), "the form is as the host left it")
            assertTrue(created.isEmpty(), "and nothing was created")

            // A choice creates at once, guests joining for that many days from now.
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.KeepOpenFor(7))
            testScheduler.runCurrent()
            assertEquals(
                listOf(
                    Created(
                        "Party",
                        EventStart(timestamp("2026-07-01T12:00:00Z")),
                        EventEnd(timestamp("2026-07-02T13:00:00Z")),
                        OpenUntil(timestamp("2026-07-16T12:00:00Z")),
                    ),
                ),
                created,
            )
            assertNull(form().keepOpen, "the sheet closed")

            // A retry — after a create that failed — asks again; a tap that outlived the sheet creates nothing.
            containerHost.onIntent(UiIntent.KeepOpenFor(7))
            testScheduler.runCurrent()
            assertEquals(1, created.size, "no sheet, no create")
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertNotNull(form().keepOpen, "Create asks again")
            containerHost.onIntent(UiIntent.KeepOpenFor(2))
            testScheduler.runCurrent()
            assertEquals(1, created.size, "a number the sheet does not offer creates nothing")
            // The form beneath the sheet emptied of its name: the answer closes the sheet and creates nothing.
            containerHost.onIntent(UiIntent.CreateName(""))
            containerHost.onIntent(UiIntent.KeepOpenFor(7))
            testScheduler.runCurrent()
            assertEquals(1, created.size, "a form that may not be created is not")
            assertNull(form().keepOpen)
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    fun `an event ending a minute from now is created without the sheet`() = runTest {
        val created = mutableListOf<Created>()
        host(backgroundScope, created = { n, s, e, o -> created += Created(n, s, e, o) }).testWithInternalState(this) {
            runOnCreate()
            containerHost.onIntent(UiIntent.CreateName("Party"))
            containerHost.onIntent(UiIntent.RangeDay(day(9)))
            containerHost.onIntent(UiIntent.RangeUntilHour(12))
            containerHost.onIntent(UiIntent.RangeUntilMinute(1))
            testScheduler.runCurrent()
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertNull(form().keepOpen)
            assertEquals(
                listOf(EventEnd(timestamp("2026-07-09T12:01:00Z")) to null),
                created.map { it.ends to it.openUntil },
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    @Verifies(
        spec = "create-event",
        requirement = "The host may let guests join for longer than the event lasts",
        scenario = "A party kept open a week",
    )
    @Verifies(
        spec = "create-event",
        requirement = "The host may let guests join for longer than the event lasts",
        scenario = "Without an end time no day is shown",
    )
    fun `a number of days chosen on the form keeps a coming event open that long after its end`() = runTest {
        val created = mutableListOf<Created>()
        host(backgroundScope, created = { n, s, e, o -> created += Created(n, s, e, o) }).testWithInternalState(this) {
            runOnCreate()
            containerHost.onIntent(UiIntent.CreateName("Party"))
            testScheduler.runCurrent()
            assertEquals(KeepOpenRow(null, listOf(1, 7, 14, 30).map { KeepOpenChoice(it, null) }), form().keepOpenRow)

            containerHost.onIntent(UiIntent.KeepOpenChoose(7))
            containerHost.onIntent(UiIntent.RangeDay(day(10)))
            containerHost.onIntent(UiIntent.RangeDay(day(11)))
            containerHost.onIntent(UiIntent.RangeUntilHour(20))
            containerHost.onIntent(UiIntent.RangeUntilMinute(0))
            testScheduler.runCurrent()
            assertEquals(
                KeepOpenRow(
                    7,
                    listOf(1 to day(12), 7 to day(18), 14 to day(25), 30 to LocalDate(2026, 8, 10)).map {
                        KeepOpenChoice(it.first, it.second)
                    },
                ),
                form().keepOpenRow,
                "the choice kept, each beside the day it leads to after the end",
            )

            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertNull(form().keepOpen, "no further question")
            assertEquals(
                listOf(EventEnd(timestamp("2026-07-11T20:00:00Z")) to OpenUntil(timestamp("2026-07-18T20:00:00Z"))),
                created.map { it.ends to it.openUntil },
            )
            cancelAndIgnoreRemainingItems()
        }
    }

    @Test
    @Verifies(
        spec = "create-event",
        requirement = "The host may let guests join for longer than the event lasts",
        scenario = "A range already over counts from now",
    )
    fun `a number of days chosen on the form for a range already over counts from now and skips the sheet`() = runTest {
        val created = mutableListOf<Created>()
        host(backgroundScope, created = { n, s, e, o -> created += Created(n, s, e, o) }).testWithInternalState(this) {
            runOnCreate()
            pastRange { testScheduler.runCurrent() }
            containerHost.onIntent(UiIntent.KeepOpenChoose(2))
            testScheduler.runCurrent()
            assertNull(form().keepOpenRow.chosen, "a number the form does not offer is not taken")
            containerHost.onIntent(UiIntent.KeepOpenChoose(7))
            testScheduler.runCurrent()
            assertEquals(day(16), form().keepOpenRow.choices.single { it.days == 7 }.until, "seven days from now")
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertNull(form().keepOpen, "no sheet")
            assertEquals(listOf(OpenUntil(timestamp("2026-07-16T12:00:00Z"))), created.map { it.openUntil })

            // Back at "when it ends", Create asks again.
            containerHost.onIntent(UiIntent.KeepOpenChoose(null))
            containerHost.onIntent(UiIntent.ConfirmCreate)
            testScheduler.runCurrent()
            assertNotNull(form().keepOpen, "the sheet asks")
            containerHost.onIntent(UiIntent.KeepOpenFor(14))
            testScheduler.runCurrent()
            assertNull(form().keepOpenRow.chosen, "the sheet's answer leaves the form's choice as it was")
            cancelAndIgnoreRemainingItems()
        }
    }

    /** One create the container fired. */
    private data class Created(
        val name: String,
        val starts: EventStart,
        val ends: app.snapsync.domain.event.EventEnd,
        val openUntil: OpenUntil?,
    )

    /** "Party", 1 July 12:00 to 2 July 13:00 — over a week before the clock's 9 July. */
    private fun org.orbitmvi.orbit.test.OrbitScopedTestContextInternal<ScreenModel, *, *, StatusContainerHost>.pastRange(
        settle: () -> Unit,
    ) {
        containerHost.onIntent(UiIntent.CreateName("Party"))
        containerHost.onIntent(UiIntent.RangeDay(day(1)))
        containerHost.onIntent(UiIntent.RangeDay(day(2)))
        containerHost.onIntent(UiIntent.RangeUntilHour(13))
        containerHost.onIntent(UiIntent.RangeUntilMinute(0))
        settle()
        assertTrue(form().canCreate, "the past range is complete: ${form().picker}")
    }

    private fun org.orbitmvi.orbit.test.OrbitScopedTestContextInternal<ScreenModel, *, *, StatusContainerHost>.form() =
        (containerHost.screen.value.layer as Layer.CreateEvent).form

    private val UiState.joining get() = layer as? Layer.JoiningEvent

    private fun org.orbitmvi.orbit.test.OrbitScopedTestContextInternal<ScreenModel, *, *, StatusContainerHost>.picker() =
        assertNotNull((containerHost.screen.value.layer as Layer.CreateEvent).form.picker)

    private fun org.orbitmvi.orbit.test.OrbitScopedTestContextInternal<ScreenModel, *, *, StatusContainerHost>.shownRange() =
        assertNotNull((containerHost.screen.value.layer as Layer.JoiningEvent).range)

    private suspend fun org.orbitmvi.orbit.test.OrbitScopedTestContextInternal<ScreenModel, *, *, *>.awaitShown(
        predicate: (UiState) -> Boolean,
    ) {
        do {
            val shown = awaitShown()
        } while (!predicate(shown))
    }

    private fun day(day: Int) = LocalDate(2026, 7, day)

    private fun host(
        scope: CoroutineScope,
        created: (String, EventStart, EventEnd, OpenUntil?) -> Unit =
            { _, _, _, _ -> },
    ) = TestCommands(
        create = { r ->
            created(r.name.text, r.startsAt, r.endsAt, r.openUntil)
            // Answered, so the form returns: these tests read what was sent, and the form it was sent from.
            CreationAnswer.Failed(ServiceFault.UNREACHABLE)
        },
    ).let { commands ->
        testHost(
            testQueries(
                MutableStateFlow(SharingProgressRead.NotYetRead),
                MutableStateFlow(PhotoGrant.FULL),
                MutableStateFlow(MembershipShown.None),
                creation = commands.requests.creation.status,
                requests = commands.requests.flows,
                network = AlwaysOnline,
                mobileData = AlwaysAllowed,
            ),
            scope,
            commands = commands.door,
            cutoffFormatter = CutoffFormatter(
                now = instants({ Instant.parse("2026-07-09T12:00:00Z") }),
                zone = TimeZone.UTC,
            ),
            joinDetails = joinDetails { _ ->
                found(
                    "Picnic",
                    EventStart(timestamp("2026-07-04T18:00:00Z")),
                    EventEnd(timestamp("2026-07-20T18:00:00Z")),
                    DeletesAt(timestamp("2026-08-03T18:00:00Z")),
                )
            },
            shareableCount = noQueries,
            reduction = Dispatchers.Default,
        )
    }

    private companion object {
        const val EVENT_ID = "11111111-1111-4111-8111-111111111111"
    }
}
