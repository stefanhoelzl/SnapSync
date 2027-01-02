# create-event Specification

## Purpose
Serves the host: anyone without an event can start one from the app's front screen by naming it and
choosing the event's date range, and then joins it the same way every guest does. It promises that the
host decides, at creation, the one window of capture dates from which any member may ever share photos
(capability `photo-sharing`), that no account or photo access is needed to create, and that the host is
held to that window exactly like every guest. How long the event and its photos live is capability
`event-lifetime`. Decision record: changes/archive/2026-07-22-add-event-date-range

## Requirements
### Requirement: The front screen offers to start an event
While the device is in no event and no invite is being answered, the app SHALL show the create screen:
it asks for the event's name and its date range, offers a Create action, and passively hints that an
event can also be joined by scanning its QR code with the Camera app. The create screen SHALL describe
the app as sharing photos to an event, never as backing up the user's photo library.

#### Scenario: A user with no event sees the create screen
- **WHEN** the app is opened on a device that is in no event and no invite is open
- **THEN** the create screen is shown with a name field, the event's date range, a Create action, and a hint that scanning an event's QR code with the Camera app joins it

#### Scenario: The create screen frames sharing, not backup
- **WHEN** the create screen is shown
- **THEN** its wording frames the app as sharing photos with the event's members and never as backing up the user's library

### Requirement: The front screen tells a refused phone before it tries

While the app's latest attempt to verify this phone was refused (capability `privacy-security`, "A refused phone
is told why"), the create screen SHALL show that refusal in the place of the scan hint as soon as the app learns
of it — from the attempt it makes when opened — before the user taps anything. While the app says it cannot
reach the network, the network notice SHALL be shown instead (as "Without a network, Create waits" requires).

#### Scenario: A refused phone learns it on opening the app
- **WHEN** a user with no event opens the app on a phone the service refuses as not genuine
- **THEN** the create screen shows the refusal and its cause in place of the scan hint before they type anything,
  and Create can still be tapped

#### Scenario: Offline outranks a refusal
- **WHEN** the front screen shows a refusal and the device goes offline
- **THEN** the line below Create says the device is offline, and shows the refusal again once the network returns

### Requirement: Create tries to verify a refused phone again

While the app's latest attempt to verify this phone was refused, Create SHALL stay available: tapping it SHALL
first try to verify the phone again, so a create on a phone the service no longer refuses proceeds as any
create, and one still refused ends as "A failed create says so and changes nothing" requires.

#### Scenario: A refusal the service stopped making heals on the next tap
- **WHEN** the front screen shows a refusal and the service no longer refuses this phone by the time the host taps
  Create
- **THEN** the event is created as on any genuine phone, without reopening the app

### Requirement: The event name is required and at most 100 characters
The name field SHALL accept at most 100 characters, and Create SHALL be disabled while the name is empty
or only whitespace. Leading and trailing whitespace SHALL NOT become part of the event's name.

#### Scenario: An empty name cannot be submitted
- **WHEN** the name field is empty or contains only spaces
- **THEN** the Create action is disabled

#### Scenario: The name stops at 100 characters
- **WHEN** the host tries to type a 101st character
- **THEN** the field keeps the first 100 characters only

### Requirement: The host chooses the event's date range and its end time

The create screen SHALL always carry a date range whose start is preset to now, to the minute; how that preset
follows the clock is "The start follows the clock until the host chooses the range". The start shown SHALL be
exactly the start created. The range's last day SHALL be preset to the start's day, but the time the event ends
SHALL start unset and SHALL be chosen by the host; choosing a last day SHALL NOT fill in that time.

#### Scenario: The start is preset to now
- **WHEN** the create screen opens at 18:04
- **THEN** the start shown is 18:04 today

#### Scenario: The last day starts as today, but not the end time
- **WHEN** the create screen opens
- **THEN** the range shows today as its last day and the end time as not yet set

#### Scenario: Choosing a later last day does not fill in the end time
- **WHEN** the host has typed a name and chooses a later day as the event's last day
- **THEN** the end time is still shown as not yet set, and Create stays disabled

### Requirement: The end time counts only once its hour and minute are chosen

The end time SHALL count as chosen only once both its hour and its minute are chosen: choosing the end's hour
SHALL NOT fill in its minute, while starting to choose the end's minute with its hour unset SHALL fill in the
current hour, or the allowed hour nearest to it, and SHALL show real minutes while the host moves through them.

#### Scenario: Choosing only the end's hour does not set the end time
- **WHEN** the host has typed a name and chooses 22 as the end's hour without choosing a minute
- **THEN** the end's minute is still shown as not yet set, Create stays disabled, and the screen says the end time is what is still needed

#### Scenario: Choosing the end's minute first fills in the current hour
- **WHEN** it is 18:04, the end time is not set, and the host starts moving through the end's minutes
- **THEN** the end's hour shows 18 and the minutes show as numbers while they move, and the minute the host stops on completes the end time

### Requirement: Create waits for a name and a complete range

Create SHALL be disabled until the name is set and the end time is chosen. While Create is disabled, the screen
SHALL name the next thing the host still has to do: the name, then the end time.

#### Scenario: A name alone does not allow Create
- **WHEN** the host types a name and has not set the end time
- **THEN** Create is disabled and the screen says the end time is what is still needed

#### Scenario: Setting the end time completes the range
- **WHEN** the host sets the end time
- **THEN** Create is enabled, and the screen shows how long the event lasts where it named the missing step

#### Scenario: The next missing step is named from the start
- **WHEN** the create screen opens with no name typed
- **THEN** Create is disabled and the screen says the event needs a name

### Requirement: The event's range may lie in the past or the future, up to 30 days long

The host SHALL be able to change the start's day and time and the end's day and time, choosing dates in the past
(to bring photos already taken into the event) or in the future (to create an event ahead of time); the start
and end may fall on the same day. The create screen SHALL prevent a range whose start is not before its end and
a range longer than 30 days.

#### Scenario: A past or future range can be chosen
- **WHEN** the host picks a range that started three weeks ago, or one that starts next month
- **THEN** the screen accepts it and shows the new range

#### Scenario: A same-day event needs only its end time
- **WHEN** the host types a name and sets an end time later today, without choosing another day
- **THEN** the range is complete and Create is enabled

#### Scenario: A range longer than 30 days cannot be chosen
- **WHEN** the host tries to set an end more than 30 days after the start
- **THEN** the screen does not allow it, so no such event can be submitted

#### Scenario: An inverted range cannot be chosen
- **WHEN** the last day is the start's day and the host tries to set an end time at or before the start
- **THEN** the screen does not allow it, so no such event can be submitted

### Requirement: The create screen says how long the event lasts and what it shares

Once the range is complete, the create screen SHALL show how long it lasts. The screen SHALL state that photos
taken between these dates are shared, and that each member can widen or narrow their own range (capability
`join-event`).

#### Scenario: The duration and the consequence are stated
- **WHEN** the host completes a range that spans five days
- **THEN** the screen reads that the event lasts 5 days, beside the statement that photos taken between these dates are shared and that each member can widen or narrow their own range

### Requirement: The start follows the clock until the host chooses the range

While the host has chosen nothing in the range (no day, no end hour or minute, no change to the start), the
start SHALL be now, to the minute: it SHALL advance as the clock does while the create screen is shown, and
SHALL move to now when the app returns to the foreground; the last day SHALL move with it to the start's day.
Create SHALL send the start shown at the moment it is tapped.

#### Scenario: An untouched start keeps up with the clock
- **WHEN** the create screen opens at 18:04 and the host spends ten minutes typing a name without touching the range
- **THEN** the start shown is 18:14, and tapping Create once the end time is set creates the event starting 18:14

#### Scenario: An untouched start moves to now after a short absence
- **WHEN** the host opens the create screen at 18:04, types a name, switches to another app at 18:05 and comes back at 18:12
- **THEN** the start shown is 18:12 and the name is still there

#### Scenario: A start that moved past midnight takes the last day with it
- **WHEN** the create screen opens at 23:58 and the host touches nothing in the range until 00:03 the next day
- **THEN** the start shown is 00:03 on the new day and the last day is the new day

### Requirement: The host's first choice in the range fixes the start

The first choice the host makes in the range SHALL freeze the start where it is, and returning to the foreground
SHALL then keep it. Typing or changing the name SHALL NOT freeze the start.

#### Scenario: A choice in the range freezes the start
- **WHEN** the create screen opens at 18:04, the host chooses the end's hour at 18:06, and the clock reaches 18:20
- **THEN** the start shown is still 18:06

#### Scenario: A frozen start survives a short absence
- **WHEN** the host has set the start to 15:00, switches to another app, and comes back 10 minutes later
- **THEN** the start shown is still 15:00, with the rest of the range as the host left it

### Requirement: The next missing step leads to where it is done
While the end time is not set, tapping the range's statement that the end time still has to be picked, or the
screen's line naming the end time as the next missing step, SHALL bring the end-time choice fully into view and
briefly mark it, without setting any time. While the name is missing, tapping the line naming the name as the
next missing step SHALL put the cursor in the name field with the keyboard raised. Once the end time is set, its
statement SHALL do nothing when tapped.

#### Scenario: Tapping the unset end time shows where to set it
- **WHEN** the end time is not set, the end-time choice is scrolled out of view, and the host taps the range's "pick a time"
- **THEN** the end-time choice scrolls fully into view and is briefly highlighted, and the end time is still not set

#### Scenario: Tapping the missing-step line for the end time shows where to set it
- **WHEN** the name is set, the end time is not, and the host taps the line above Create that says to pick an end time
- **THEN** the end-time choice scrolls fully into view and is briefly highlighted

#### Scenario: Tapping the missing-step line for the name starts typing it
- **WHEN** the name is empty and the host taps the line above Create that says to name the event
- **THEN** the name field is in view with the cursor in it and the keyboard raised

#### Scenario: A set end time is not a tap target
- **WHEN** the end time is set and the host taps the range's end statement
- **THEN** nothing changes and nothing scrolls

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

### Requirement: Creating needs no photo access
Creating an event SHALL NOT require, request, or be blocked by photo-library access; a missing grant is
dealt with after joining (capability `photo-access`).

#### Scenario: A host who never granted photo access creates an event
- **WHEN** a host who has not granted, or has denied, photo access taps Create with a valid name and range
- **THEN** the event is created and the host is taken to join it, with no photo-access dialog raised by the create step

### Requirement: The creator joins through the same join screen as every guest

While the event is being created the screen SHALL show that it is working, keeping the host in place. On success
the host SHALL be taken to the join screen for the new event (capability `join-event`) with the event's own
dates preselected as the range they share, and SHALL become a member only by confirming there. The host SHALL be
bound by the same range rule as any guest (capability `join-event`).

#### Scenario: A created event opens its join screen
- **WHEN** the host taps Create and the event is created
- **THEN** the join screen for that event opens with its name and the event's own dates preselected, and the host is not a member until they tap Join

#### Scenario: The host gets no exemption from the window
- **WHEN** the host, on the join screen of the event they just created, tries to share a range longer than 30 days or one that does not overlap the event's dates
- **THEN** the calendar does not allow it, exactly as for any guest

### Requirement: Abandoning the join after a create leaves the host in no event

Abandoning the join screen that follows a create SHALL leave the host in no event; the unused event is removed
with its lifetime (capability `event-lifetime`).

#### Scenario: Cancelling after creating leaves the host in no event
- **WHEN** the host cancels on the join screen of the event they just created
- **THEN** the create screen is shown again and the device is in no event

### Requirement: A failed create says so and changes nothing

When an event cannot be created, the create screen SHALL return and SHALL show the failure as a message directly
below the Create action, in place of the hint about scanning a QR code (never by marking the name field as
wrong, and without pushing the date range out of view), keeping that message until the next attempt. Create
SHALL stay available, and the app SHALL NOT try again until the host taps it. A failed create SHALL NOT join the
device to anything.

#### Scenario: The failure message stays until the next attempt
- **WHEN** a create has failed and the host types a name without tapping Create
- **THEN** the failure message is still shown in place of the scan hint, and it disappears — the scan hint returning — when the host taps Create again

### Requirement: A failed create says what went wrong

The message of a failed create SHALL tell a rejected name apart from a failing service, which it SHALL tell as
the condition that applies (capability `app-experience`, "A failing service is told as what it is"), and both
apart from the service refusing this phone as not genuine, which it SHALL show as that refusal (capability
`privacy-security`, "A refused phone is told why").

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

#### Scenario: A refused phone's create says why
- **WHEN** the host taps Create on a phone the service refuses as not genuine
- **THEN** the message below Create says this phone was refused and why, never that the server could not be
  reached, and the device is still in no event

### Requirement: A failed create keeps what the host entered

After a failed create, the name, the date range and how long guests can join, as the host entered them, SHALL
still be there, so a retry is one tap.

#### Scenario: A failed create keeps what the host entered
- **WHEN** a create fails
- **THEN** the create screen shows the name, the complete date range and how long guests can join as the host had
  entered them, and tapping Create again retries with them

### Requirement: Without a network, Create waits

While the app says it cannot reach the network (capability `sync-status`), the create screen SHALL keep its
content and SHALL show the notice — its cause, and when blocked the way to open SnapSync's Settings page — in
the place of the scan hint or the failure message below Create, and Create SHALL be unavailable. When the
network returns, Create SHALL be available again and the line SHALL show what it showed before, a failure
message from an earlier attempt included.

#### Scenario: Offline, Create is unavailable
- **WHEN** a user with no event opens the app while the device is offline
- **THEN** the create screen is shown with its name and date range, the line below Create says the device is
  offline, and Create cannot be tapped

#### Scenario: Blocked, the user is offered Settings
- **WHEN** the create screen is shown and the network is blocked for SnapSync
- **THEN** the line below Create says so and offers to open SnapSync's Settings page

#### Scenario: The network returns
- **WHEN** the network returns while the create screen shows the notice
- **THEN** Create can be tapped again and the line shows the scan hint, or the failure message an earlier
  attempt left

### Requirement: A create under way outlasts a lost network

A create already under way when the network drops SHALL NOT be interrupted; it ends as any create ends (as "A
failed create says so and changes nothing" requires).

#### Scenario: A create under way is not interrupted
- **WHEN** the host taps Create and the network drops before the event is created
- **THEN** the create either completes or fails as it would have, and the notice shows only once it has ended

### Requirement: The host may let guests join for longer than the event lasts

The create screen SHALL ask, below the date range, until when guests can join the event, preset to "when it
ends". It SHALL also offer 1, 7, 14 and 30 days, the same choices the sheet for an event already over offers
(requirement "Creating an event that is already over asks how long guests have to join"). Leaving it at "when it
ends" SHALL create the event exactly as without this question.

#### Scenario: Left alone, the event stays open until its end
- **WHEN** the host creates an event for Saturday 14:00 to 23:00 without touching how long guests can join
- **THEN** the event is created as before, open to guests until Saturday 23:00

### Requirement: A choice of days counts from the event's end

A choice of days for guests to join SHALL lead to that many days after the range's end, or, once the end has
passed, after the moment Create is tapped, so that no choice leads to a day already gone; it becomes the event's
open-until date (capability `event-lifetime`). Each choice of days SHALL show the day it leads to while the end
time is set, and no day while it is not.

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

#### Scenario: A range already over counts from now
- **WHEN** on 12 October the host picks 2 to 4 October, chooses 7 days, and taps Create
- **THEN** the event is created at once, without the sheet, and guests can join until 19 October

### Requirement: The host chooses a number of days, not a day

The host's choice of how long guests can join SHALL be the number of days, not a day: changing the range
afterwards SHALL keep the choice and move the days it shows. Making that choice SHALL NOT be needed to create,
and SHALL NOT freeze the start (requirement "The start follows the clock until the host chooses the range").

#### Scenario: Changing the range keeps the choice
- **WHEN** the host has chosen 7 days for a range ending on 11 October and moves the last day to 12 October
- **THEN** 7 days is still chosen and now shows 19 October

### Requirement: The create screen explains what a longer stay means

While a choice of days for guests to join is selected, the create screen SHALL say that guests can still join
and share the photos they took until that day, and that for privacy SnapSync keeps the photos only for a limited
time; it SHALL NOT promise that the photos are deleted on that day. While "when it ends" is selected, it SHALL
say nothing about it.

#### Scenario: A longer stay is explained
- **WHEN** the host chooses 14 days
- **THEN** the screen says guests can still join and share their photos until that day and that photos are kept
  only for a limited time, without saying they are deleted on that day

#### Scenario: The default says nothing more
- **WHEN** "when it ends" is selected
- **THEN** the screen says nothing about how long photos are kept

### Requirement: Creating an event that is already over asks how long guests have to join

When the host taps Create, the end of the chosen range has already passed, and the host left until when guests
can join at "when it ends" (requirement "The host may let guests join for longer than the event lasts"), the app
SHALL NOT create the event at once but SHALL first ask, in a sheet over the create form, how long guests have to
join it.

#### Scenario: A weekend already over
- **WHEN** on 12 October the host names an event, picks 2 October 18:00 to 4 October 20:00, leaves until when
  guests can join at "when it ends", and taps Create
- **THEN** nothing is created yet, and a sheet says the event is already over, that guests can still join and
  share their photos, that photos are kept only for a limited time, and offers 1, 7, 14 and 30 days with the
  days they lead to, and Cancel

#### Scenario: An event that ends while the host types is asked about
- **WHEN** the host picks an end at 20:00, leaves until when guests can join at "when it ends", and taps Create at
  20:05
- **THEN** the sheet asks how long guests have to join before anything is created

### Requirement: The sheet for an event already over explains what guests can still do

The sheet that asks how long guests have to join an event already over SHALL explain that the event is already
over, that guests can still join and share the photos they took, and that for privacy SnapSync keeps the photos
only for a limited time; it SHALL NOT promise that the photos are deleted on the day chosen.

#### Scenario: The sheet explains itself
- **WHEN** the host is asked how long guests have to join an event that is already over
- **THEN** the sheet says that guests can still join and share the photos they took and that SnapSync keeps the photos only for a limited time, and names no day on which they are deleted

### Requirement: The sheet for an event already over offers days or a way back

The sheet for an event already over SHALL offer 1, 7, 14 and 30 days counted from the moment it asks, each as
its own choice showing the day it leads to and creating the event at once with that day as the day until which
guests can join (capability `event-lifetime`), and a way to cancel. Cancelling — also by swiping the sheet away
— SHALL return to the create form with everything the host entered kept and nothing created. A choice in the
sheet SHALL NOT change what the form shows.

#### Scenario: A choice creates the event
- **WHEN** the host chooses 7 days in the sheet on 12 October
- **THEN** the event is created at once, its join screen opens, and guests can join it at least until
  19 October

#### Scenario: Cancelling keeps the draft
- **WHEN** the host cancels the sheet, or swipes it away
- **THEN** the create form shows the name and range the host entered, and no event was created

### Requirement: An event not yet over, or with days already chosen, needs no sheet

An event whose end has not yet passed when Create is tapped, even by a minute, or for which the host chose a
number of days on the form, SHALL be created without the sheet.

#### Scenario: An event still running needs no choice
- **WHEN** the host taps Create for an event that started yesterday and ends in an hour
- **THEN** the event is created without the sheet

### Requirement: A create after the sheet proceeds like any other

After a choice in the sheet for an event already over, creating proceeds exactly as for any other event, failure
included (requirements "The creator joins through the same join screen as every guest" and "A failed create says
so and changes nothing"); a retry SHALL ask again.

#### Scenario: A retry after a failure asks again
- **WHEN** the host chose 7 days, the create failed because the server could not be reached, and the host taps
  Create again
- **THEN** the sheet asks again how long guests have to join, and the chosen choice creates the event
