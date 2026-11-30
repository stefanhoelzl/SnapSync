# Design

## Context

See proposal.md — Why. What exists (decision record `changes/back-dated-events`, D1 and D9):

- **Service.** `POST /events` takes an optional `openUntil` and admits it for *any* event when
  `endsAt ≤ openUntil ≤ max(endsAt, now + 1 h slack) + 30 d` (`api/src/lifecycle.ts` `openUntilAdmitted`). The
  sweep, the derived `closedAt` and `deletesAt` all read the stored `open_until`. Nothing here is back-dated-specific.
  The delete-by is `max(createdAt, openUntil) + lifetimeSeconds` (`deleteByMs`, the stamped 30 days), served as
  `deletesAt` and applied by the sweep; the mock backend (`BackendRouter`) derives the same value for the JVM world.
- **Create flow** (`:core:presentation`). `CreateDraft` holds name, range, `rangeTouched`, `askingHowLong`.
  `CreateFlow.onConfirm` opens the sheet when `end < now`; `onKeepOpenFor(days)` creates with
  `CutoffFormatter.openFor(days)` = `now + days` in instants. `KEEP_OPEN_DAYS = [1, 7, 14, 30]` is the sheet's list.
  `ScreenModel.create` renders `CreateForm` with `keepOpen: KeepOpenSheet?`.
- **UI.** `CreateEventScreen` draws the form and `KeepOpenQuestion` (an `AppChoiceSheet`); strings
  `keep_open_*` in `:ui:screens` EN + DE.
- **Joined screen.** `ScreenModel.joinableUntil` already shows the line whenever `openUntil > range.end` and the day
  is ahead — it never asked whether the event was created after its end. Only its KDoc and the spec say "back-dated".
- **Test equipment.** `Taps.create` (control) and `createAgain` (integration) tap `ConfirmCreate` then
  `KeepOpenFor(n)`; `WorldInspectorController` presets `KeepOpenFor(7)`; `UiContract` lists both sheet intents.

## Goals / Non-Goals

**Goals:**
- One formula for the open-until date a choice of days leads to, used by the form row and the sheet alike.
- The row is draft state like the range: kept across a failed create, reset by a fresh draft.
- No event occupies storage for more than 60 days after the later of its start and its creation, and no event's
  latest deletion moves later than today's rule puts it.

**Non-Goals:**
- Any wire, storage-schema or migration change; any change to the open-until bound a create may ask for.
- A free date picker, or choices other than the existing 1/7/14/30.
- Showing the date on the join screen or the invite page.
- Editing the open-until date after creation (unchanged write-once rule).

## Decisions

### D1 — The draft holds a number of days, `keepOpenDays: Int?`

`null` is "when it ends". `CreateDraft.fresh` sets `null`, so a long absence resets it; the container already keeps
the draft across a failed create, so the row survives a failure with no extra code. Setting it does not touch
`rangeTouched` — the start keeps following the clock. A days value outside `KEEP_OPEN_DAYS` is refused (inert), as
`onKeepOpenFor` already does.

*Alternative:* storing the resulting day (rejected in the interview: a range edit would leave a stale day, or one
before the new end).

### D2 — One formula: `openFor(days, end) = max(end, now) + days`, in instants

`CutoffFormatter.openFor(days)` becomes `openFor(days, end: Timestamp)`. The row's create passes the draft's end; the
sheet passes the same end, which is past by construction, so it reduces to today's `now + days`. One function means
the row and the sheet cannot drift, and it stays in instants for the reason D1 of back-dated-events gives (a DST
change must not push "30 days" past the service's bound). The bound holds: `max(end, now_device) + 30 d` ≤
`max(end, now_server + 1 h) + 30 d` while the phone's clock is less than an hour fast — the existing slack.

Days shown on the form are computed the same way at render time (`now` the render's). A host who leaves the form open
across midnight after the end has passed may see a day move by one; the day created is the one at the tap, as for
the sheet today.

*Alternative:* counting from the end only (rejected in the interview: for a range already over, every choice can
lie in the past).

### D3 — The sheet asks only when the row is `null`

`onConfirm`: `end < now && draft.keepOpenDays == null` → sheet; otherwise create with
`draft.keepOpenDays?.let { openFor(it, end) }`. An end passing while the host types is covered by the same check. The
sheet's answer creates with its own days and does **not** write `keepOpenDays` (spec: a sheet choice does not change
the form), so a failed create re-asks, as today.

### D4 — One choice list, two surfaces

`KEEP_OPEN_DAYS` stays the single list. `CreateForm` gains `keepOpenRow: KeepOpenRow(chosen: Int?, choices)`, and
`KeepOpenChoice.until` becomes `LocalDate?` — `null` while the end time is not set (the sheet only ever renders with an
end, so its choices are always dated). The hint is drawn from `chosen != null`; it needs no state of its own. A new
intent `UiIntent.KeepOpenChoose(days: Int?)` sets the row; `KeepOpenFor` / `KeepOpenDismiss` stay the sheet's.
Placement: a `CreateQuestion` below the range picker, a single-choice control from `:ui:components` (reuse what the
share-range presets use, if it fits; otherwise a new component there, not ad-hoc in the screen).

*Alternative:* a separate row choice type (rejected: two types for "N days → until day").

### D5 — The joined line needs no code change

`joinableUntil` already reads `openUntil > end`. Its KDoc drops "created after its end", and a `JoinedLayerTest`
case for an event created before its end pins the generalized spec.

### D6 — Test equipment speaks the row

`Taps.create` and `Person.createEvent` gain `keepOpenDays: Int? = null`, tapped as `KeepOpenChoose` before
`ConfirmCreate` when given; `openUntilDays` keeps answering the sheet (inert when nothing asks). Over 50 callers rely on
today's "until it ends" for a coming range and a sheet answered for a past one, so the form's choice is a new,
opt-in parameter rather than a reinterpretation of the old one. `Given.createdEvent` passes it through.
`UiContract`, the mock binding's intent list and `UiIntentVocabularyTest` gain the new intent.

*Alternative:* one parameter tapping the row for every range (rejected: it would silently keep every coming event
in the suite open a week and shift each deletion it asserts).

### D7 — A second cap on the delete-by, counted from the start

`deleteByMs = min(max(createdAt, openUntil) + lifetimeSeconds, max(createdAt, startsAt) + eventStorageMaxSeconds)`,
with `eventStorageMaxSeconds` = 60 days: a new value in `deployments/components/policy.json`, generated into the
api's config like `eventWindowMaxSeconds`. It is read live, **not stamped** per row — unlike `lifetimeSeconds` —
because it deliberately applies to every row. `deletesAt`, the sweep's DROP verdict and the mock backend all go
through the one derivation, so the app's "a premature gone is disbelieved" rule compares against the same instant the
sweep acts on.

Why 60 and why the minimum: the range is at most 30 days and a choice adds at most 30, so `openUntil ≤
max(createdAt, startsAt) + 60 d` for every create the service admits — every choice the form offers always fits, and
nothing on the form is greyed or refused. The first term keeps today's promise for every event whose open-until date
lies within 30 days of the later of start and creation (every default event, every back-dated one); only an event
kept open past that is cut, and never earlier than its open-until date. No row written before this change has such an
open-until date (until now only a back-dated event could be kept open, and its anchor is its creation), so applying
the formula to every row moves no existing deadline and needs no `PENDING_CLEANUPS.md` entry.

*Alternatives (from review):* 60 days only (rejected: a 1-day party's worst case would grow from about 31 to 60 days);
a 30-day cap plus a 7-day grace with choices that do not fit greyed out and Create blocked (rejected: the user
preferred every choice to stay possible).

## Risks / Trade-offs

- [An event at both maxima — a 30-day range kept open 30 days — may be deleted the moment its open-until date passes,
  so a guest who joins on its last day may receive nothing] → accepted: the 60-day storage promise outranks the last
  day of a join window that long; every shorter combination keeps time after its open-until date.
- [Longer retention for events whose hosts pick 30 days] → bounded by D7: never past 60 days after the later of start
  and creation, never later than today's rule; the hint states the limited-time promise. The default is unchanged.
- [Hosts misread "when it ends" as "never deleted"] → the row is silent at the default; the hint appears only when
  a longer stay is chosen. Copy follows `metadata/messaging.md`.
- [Day shown vs. day created differ by a render/tap gap] → only after the end has passed and only across a day
  boundary; same as the sheet today.

## Migration Plan

The api and the app ship in either order: the app's choices fit the create bound the api already enforces, and D7 only
shortens deadlines of events no shipped build can create. Every shipped build keeps creating without `openUntil` for a
not-yet-over event. Rollback: reverting the api restores today's delete-by (an event kept open past 30 days after its
start then lives to 30 days after its open-until date); reverting the app removes the row; events already created
keep their stored open-until date either way.
