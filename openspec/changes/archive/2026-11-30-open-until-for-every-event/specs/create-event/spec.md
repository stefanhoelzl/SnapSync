## ADDED Requirements

### Requirement: The host may let guests join for longer than the event lasts
The create screen SHALL ask, below the date range, until when guests can join the event, preset to "when it ends".
It SHALL also offer 1, 7, 14 and 30 days, the same choices the sheet for an event already over offers (requirement
"Creating an event that is already over asks how long guests have to join"). A choice of days SHALL lead to that
many days after the range's end, or, once the end has passed, after the moment Create is tapped, so that no choice
leads to a day already gone; it becomes the event's open-until date (capability `event-lifetime`). Each choice of
days SHALL show the day it leads to while the end time is set, and no day while it is not. The host's choice SHALL
be the number of days, not a day: changing the range afterwards SHALL keep the choice and move the days it shows.
Leaving it at "when it ends" SHALL create the event exactly as without this question. Choosing it SHALL NOT be
needed to create, and SHALL NOT freeze the start (requirement "The start follows the clock until the host chooses
the range").

While a choice of days is selected, the screen SHALL say that guests can still join and share the photos they took
until that day, and that for privacy SnapSync keeps the photos only for a limited time; it SHALL NOT promise that
the photos are deleted on that day. While "when it ends" is selected, it SHALL say nothing about it.

#### Scenario: Left alone, the event stays open until its end
- **WHEN** the host creates an event for Saturday 14:00 to 23:00 without touching how long guests can join
- **THEN** the event is created as before, open to guests until Saturday 23:00

#### Scenario: A party kept open a week
- **WHEN** on Monday the host picks Saturday 14:00 to 23:00, chooses 7 days, and taps Create
- **THEN** the event is created at once, without a further question, and guests can join until the following
  Saturday 23:00

#### Scenario: The choices show their days
- **WHEN** the host has picked a range ending on 11 October and looks at how long guests can join
- **THEN** 1, 7, 14 and 30 days show 12, 18 and 25 October and 10 November

#### Scenario: Without an end time no day is shown
- **WHEN** the end time is not set and the host looks at how long guests can join
- **THEN** the choices are offered without days

#### Scenario: Changing the range keeps the choice
- **WHEN** the host has chosen 7 days for a range ending on 11 October and moves the last day to 12 October
- **THEN** 7 days is still chosen and now shows 19 October

#### Scenario: A range already over counts from now
- **WHEN** on 12 October the host picks 2 to 4 October, chooses 7 days, and taps Create
- **THEN** the event is created at once, without the sheet, and guests can join until 19 October

#### Scenario: A longer stay is explained
- **WHEN** the host chooses 14 days
- **THEN** the screen says guests can still join and share their photos until that day and that photos are kept
  only for a limited time, without saying they are deleted on that day

#### Scenario: The default says nothing more
- **WHEN** "when it ends" is selected
- **THEN** the screen says nothing about how long photos are kept

## MODIFIED Requirements

### Requirement: A long absence starts a fresh draft
When the app returns to the foreground after having been in the background for 15 minutes or more, and the
create screen is still showing because no event was created, the screen SHALL start over: an empty name, the
start at now and following the clock again, the last day the start's day, the end time unset, and guests joining
"when it ends". After a shorter absence the screen SHALL keep everything the host entered.

#### Scenario: Coming back after 15 minutes starts over
- **WHEN** the host has typed a name, chosen a range and chosen 7 days, leaves the app at 18:05, and comes back
  at 18:20
- **THEN** the create screen shows an empty name, a start of 18:20, today as the last day, the end time not set and
  guests joining "when it ends"

#### Scenario: Coming back sooner keeps the draft
- **WHEN** the host has typed a name, chosen a range and chosen 7 days, leaves the app at 18:05, and comes back
  at 18:19
- **THEN** the create screen shows the name, the range and 7 days exactly as the host left them

### Requirement: A failed create says so and changes nothing
When an event cannot be created, the create screen SHALL return and SHALL show the failure as a message
directly below the Create action, in place of the hint about scanning a QR code (never by marking the name
field as wrong, and without pushing the date range out of view), keeping that message until the next
attempt. It SHALL tell a rejected name apart from a failing service, which it SHALL tell as the condition that
applies (capability `app-experience`, "A failing service is told as what it is"), and both apart from the service
refusing this phone as not genuine, which it SHALL show as that refusal (capability `privacy-security`, "A refused
phone is told why"). The name, the date range and how long guests can join, as the
host entered them, SHALL still be there, so a retry is one tap. Create SHALL stay available, and the app SHALL NOT try
again until the host taps it. A failed create SHALL NOT join the device to
anything.

#### Scenario: Offline create reports the server as unreachable
- **WHEN** the host taps Create as the device goes offline, before the app says it has no network
- **THEN** a message below Create says the server could not be reached, the name field is not marked as wrong, and the device is still in no event

#### Scenario: An unreachable server is reported as such
- **WHEN** the host taps Create while the device has a network and the server cannot be reached
- **THEN** a message below Create says the server could not be reached, the name field is not marked as wrong, and the device is still in no event

#### Scenario: A service in trouble is reported as such
- **WHEN** the host taps Create and the service answers that it failed
- **THEN** a message below Create says SnapSync is having trouble, without asking the host to check their
  connection, and the device is still in no event

#### Scenario: An update in progress is reported as brief
- **WHEN** the host taps Create while the service is being updated
- **THEN** a message below Create says SnapSync is being updated and is back shortly, Create can still be tapped,
  nothing is created until the host taps it again, and the device is still in no event

#### Scenario: A rejected name is reported as such
- **WHEN** the server refuses the event's name
- **THEN** a message below Create says the name was not accepted and suggests trying a different one

#### Scenario: A failed create keeps what the host entered
- **WHEN** a create fails
- **THEN** the create screen shows the name, the complete date range and how long guests can join as the host had
  entered them, and tapping Create again retries with them

#### Scenario: The failure message stays until the next attempt
- **WHEN** a create has failed and the host types a name without tapping Create
- **THEN** the failure message is still shown in place of the scan hint, and it disappears — the scan hint returning — when the host taps Create again

#### Scenario: A refused phone's create says why
- **WHEN** the host taps Create on a phone the service refuses as not genuine
- **THEN** the message below Create says this phone was refused and why, never that the server could not be
  reached, and the device is still in no event

### Requirement: Creating an event that is already over asks how long guests have to join
When the host taps Create, the end of the chosen range has already passed, and the host left until when guests can
join at "when it ends" (requirement "The host may let guests join for longer than the event lasts"), the app SHALL
NOT create the event at once but SHALL first ask, in a sheet over the create form, how long guests have to join it.
The sheet SHALL explain that the event is already over, that guests can still join and share the photos they took,
and that for privacy SnapSync keeps the photos only for a limited time; it SHALL NOT promise that the photos are
deleted on the day chosen. It SHALL offer 1, 7, 14 and 30 days counted from the moment it asks, each as its own
choice showing the day it leads to and creating the event at once with that day as the day until which guests can
join (capability `event-lifetime`), and a way to cancel. Cancelling — also by swiping the sheet away — SHALL return
to the create form with everything the host entered kept and nothing created. An event whose end has not yet passed
when Create is tapped, even by a minute, or for which the host chose a number of days on the form, SHALL be created
without the sheet. A choice in the sheet SHALL NOT change what the form shows. After a choice, creating proceeds
exactly as for any other event, failure included (requirements "The creator joins through the same join screen as
every guest" and "A failed create says so and changes nothing"); a retry SHALL ask again.

#### Scenario: A weekend already over
- **WHEN** on 12 October the host names an event, picks 2 October 18:00 to 4 October 20:00, leaves until when
  guests can join at "when it ends", and taps Create
- **THEN** nothing is created yet, and a sheet says the event is already over, that guests can still join and
  share their photos, that photos are kept only for a limited time, and offers 1, 7, 14 and 30 days with the
  days they lead to, and Cancel

#### Scenario: A choice creates the event
- **WHEN** the host chooses 7 days in that sheet on 12 October
- **THEN** the event is created at once, its join screen opens, and guests can join it at least until
  19 October

#### Scenario: Cancelling keeps the draft
- **WHEN** the host cancels the sheet, or swipes it away
- **THEN** the create form shows the name and range the host entered, and no event was created

#### Scenario: An event still running needs no choice
- **WHEN** the host taps Create for an event that started yesterday and ends in an hour
- **THEN** the event is created without the sheet

#### Scenario: A retry after a failure asks again
- **WHEN** the host chose 7 days, the create failed because the server could not be reached, and the host taps
  Create again
- **THEN** the sheet asks again how long guests have to join, and the chosen choice creates the event

#### Scenario: An event that ends while the host types is asked about
- **WHEN** the host picks an end at 20:00, leaves until when guests can join at "when it ends", and taps Create at
  20:05
- **THEN** the sheet asks how long guests have to join before anything is created
