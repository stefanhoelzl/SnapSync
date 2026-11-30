# Proposal

## Why

Only a host whose event is already over can choose how long guests may still join (the 1/7/14/30-day sheet,
`changes/back-dated-events`). A host creating a party ahead of time, or while it runs, cannot say "guests who scan
next week should still get in": the event's open-until date is always its end, so once everyone present is done the
photos are deleted and a late guest finds nothing. The service already admits a later open-until date for every
event; only the app withholds the choice. Offering it to every event would let a 30-day event kept open 30 more days
hold its photos up to 90 days after its start, because the latest deletion counts 30 days from the open-until date;
a second cap, counted from the start, keeps that to 60.

## What Changes

- **The create form asks how long guests can join, for every event.** A new optional row under the date range,
  preset to "when it ends" — today's behaviour for a host who leaves it alone — offers 1, 7, 14 and 30 days, each
  showing the day it leads to. The days count from the range's end, or from now once the end has passed, so a choice
  never leads to a day already gone. The row keeps the number of days, so its days follow any later change to the
  range; while the end time is not set it shows no days.
- **A hint once a later day is chosen.** It makes the sheet's promise: guests can still join and share until that
  day, and SnapSync keeps the photos only for a limited time — never that they are deleted on that day.
- **The "already over" sheet asks only when the row was left at "when it ends".** A host who already chose a day on
  the form is not asked again; one who did not is asked as today, an event that ended while the host was typing
  included. The sheet and the row offer the same choices.
- **A long absence resets the row** with the rest of the draft; a failed create keeps it.
- **The joined screen says until when guests can join for every event kept open past its end**, not only a
  back-dated one, for as long as that day is ahead. An event left at "when it ends" shows nothing, as today.
- **A storage cap counted from the start.** An event's photos are deleted at the latest at the earlier of 30 days
  after its open-until date (today's rule) and 60 days after the later of its start and its creation. Every choice
  still fits — the range is at most 30 days and a choice adds at most 30 — and no existing event's deadline moves:
  until now no open-until date could lie more than 30 days past the later of start and creation.
- Unchanged: the join screen; the bounds on the open-until date a create may ask for; the finished, 3-day and
  everyone-left deletion rules; nothing about an event can be extended after creation.

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `create-event`: a new requirement for the open-until row and its hint; the already-over sheet asks only when the
  row is at "when it ends"; a long absence resets the row; a failed create keeps it.
- `event-lifetime`: "An event stays open until the date its host chose" gains a scenario for an event created
  before its end; "An event's photos are deleted once it is finished, and after 30 days at the latest" adds the
  60-day cap from the later of start and creation.
- `sync-status`: "A back-dated event says until when guests can join" becomes "An event kept open past its end says
  until when guests can join", for every event whose open-until date lies past its end.

## Impact

- App: `:core:presentation` (create draft, create flow, screen model, joined facts), `:ui:state` (create form
  state, a new intent), `:ui:screens` (create screen row + hint, strings EN + DE), the rig/control vocabulary and
  the integration tests that drive the sheet.
- api: `src/lifecycle.ts`'s delete-by (served as `deletesAt`, read by the sweep) takes the minimum of the two caps,
  the 60 days a new deployment policy value. No wire, database or migration change: `POST /events` already bounds
  `openUntil` by `max(endsAt, now) + 30 d` for any event. The mock backend serves the same `deletesAt`.
- `docs/architecture.md` and `docs/deployment.md` describe the delete-by; `openspec/config.yaml`'s mission context
  names "1/7/14/30 days only for an event created after its end" and the stamped lifetime — both updated.
