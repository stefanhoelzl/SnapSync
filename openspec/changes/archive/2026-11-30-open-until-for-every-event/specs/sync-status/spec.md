## RENAMED Requirements

- FROM: `### Requirement: A back-dated event says until when guests can join`
- TO: `### Requirement: An event kept open past its end says until when guests can join`

## MODIFIED Requirements

### Requirement: An event kept open past its end says until when guests can join

For an event whose host chose, when creating it, a day after the end of its date range until which guests can join
(capability `create-event`), the joined screen SHALL say until which day guests can join it — whether the event was
created before, during or after its range — for as long as that day has not passed, in the device's own timezone.
It SHALL NOT be shown for an event whose host left that day at the end of the range, nor once the day has passed
(joining stays possible until the event's photos are deleted — capability `event-lifetime`).

#### Scenario: A back-dated event
- **WHEN** a host creates on 12 October an event for 2–4 October and chooses 7 days, then opens the joined
  screen
- **THEN** besides its dates and that it has ended, the screen says guests can join until 19 October

#### Scenario: An event kept open ahead of time
- **WHEN** a host creates on 1 October an event for 10–11 October, chooses 7 days after it ends, and a member
  opens the joined screen on 5 October
- **THEN** besides its dates, the screen says guests can join until 18 October

#### Scenario: A regular event
- **WHEN** a member opens the joined screen of an event whose host left the day guests can join until at the end
  of its range
- **THEN** the screen says nothing about until when guests can join

#### Scenario: The day has passed
- **WHEN** a member opens the joined screen of an event kept open past its end after the day the host chose
- **THEN** the screen no longer says until when guests can join
