# sync-status Specification

## Purpose

Serves a joined member who wants one answer at a glance: is my part of the event getting there? The
joined screen says the device has joined, shows the event's dates and how long it has left, its invite while
it is open, a single status line and — beneath it — how many photos were shared and received, and it explains
how the event works for this member: where their photos go, where the group's land, and what to do when photos
are not arriving. The status line is honest in every direction: it never claims "Up to date" before the app has
actually looked, never hides work in a direction the member uses, and says plainly when the event has not started,
whom an ended event still waits for, when access is missing, when the app cannot reach the network, when the device
cannot be verified, or when it has lost the event's key. How the app behaves on every screen is capability
`app-experience`; the invite itself is capability `invite-link`.
Decision record: changes/archive/2026-10-06-explain-joined-screen

## Requirements

### Requirement: The joined screen shows one status line in a fixed priority

The joined screen SHALL show exactly one status line. When several conditions hold at once it SHALL show the
first of these that applies: the member neither shares nor receives; the device has lost the event's key; photo
access missing; no usable network; the event has not started; the device cannot be verified; the service is
failing; the app is still reading its state; then "Up to date" or work in progress. Limited photo access SHALL
NOT count as missing access (capability `photo-access`).

#### Scenario: Missing access outranks a future start
- **WHEN** a joined member without photo access is in an event that starts tomorrow
- **THEN** the status line asks for photo access, so they can fix it before the event begins

#### Scenario: Missing access outranks a missing network
- **WHEN** a joined member without photo access has no network
- **THEN** the status line asks for photo access

#### Scenario: A lost key outranks missing access
- **WHEN** a joined member without photo access has lost the event's key
- **THEN** the status line asks for the event's invite

#### Scenario: A missing network outranks everything else
- **WHEN** a joined member with access has no network, in an event that has not started or while everything is
  up to date
- **THEN** the status line says the network is missing, with its cause

#### Scenario: A future start outranks progress
- **WHEN** a member with access is joined to an event that has not started
- **THEN** the status line says sharing starts with the event, whatever work is outstanding

#### Scenario: A failing service outranks progress
- **WHEN** a member with access is joined to a started event, photos wait to be shared, and the service is failing
- **THEN** the status line tells the service's condition rather than the progress

#### Scenario: A known problem shows before the app has looked
- **WHEN** a joined member without photo access opens the app and it has not finished reading its state
- **THEN** the status line asks for photo access at once, without showing the neutral line first

#### Scenario: Limited access shows ordinary progress
- **WHEN** a member with limited access is joined to a started event
- **THEN** the status line shows "Up to date" or progress, never the missing-access line

### Requirement: With both directions switched off, the status line says so

When the member neither shares nor receives (both switched off in the event's settings, capability
`manage-membership`), the status line SHALL read "Not sharing or receiving" once no work remains in either
direction, and the neutral line while the app is still reading its state.

#### Scenario: Neither sharing nor receiving is said plainly
- **WHEN** a joined member has switched both sharing and receiving off and nothing is left to transfer
- **THEN** the status line reads "Not sharing or receiving", without counts, even if photo access is missing, the network is gone or the event has not started

#### Scenario: Switching both directions off mid-upload is said at once
- **WHEN** a member switches both directions off while a photo is still uploading
- **THEN** the status line reads "Not sharing or receiving" at once, with no progress for that upload, which is
  withdrawn (capability `manage-membership`)

### Requirement: Only missing access and a blocked network make the status line tappable

When photo access is missing, the status line SHALL be a tappable attention line: tapping it SHALL
raise the system's access dialog if access was never decided, and SHALL open the app's page in the phone's
Settings if it was refused (capability `photo-access`). When the network is blocked for SnapSync, the status line
SHALL be tappable too, and tapping it SHALL open the app's page in the phone's Settings. These two SHALL be the
only tappable status lines; the offline line SHALL NOT be tappable.

#### Scenario: Never asked
- **WHEN** access was never decided and the member taps the line
- **THEN** the system's photo-access dialog appears

#### Scenario: Previously refused
- **WHEN** access was refused and the member taps the line
- **THEN** the app's page in the phone's Settings opens

#### Scenario: Network blocked
- **WHEN** the status line says the network is blocked for SnapSync and the member taps it
- **THEN** the app's page in the phone's Settings opens

#### Scenario: Offline
- **WHEN** the status line says the device is offline and the member taps it
- **THEN** nothing happens

### Requirement: A not-yet-started event says when it starts

Before the event's start, the joined screen's dates SHALL say how long until the event starts (as "The joined screen shows how long
the event lasts" requires), and the status line SHALL say that sharing
starts with the event, without restating the start, and SHALL NOT be tappable. The status line SHALL give way
to the ordinary status within a minute of the start passing while the app is open, without any other trigger.

#### Scenario: Before the start
- **WHEN** a member with photo access is joined to an event that starts in two days
- **THEN** the dates say the event starts in 2 days, and the status line says sharing starts with the event

#### Scenario: The line retires itself
- **WHEN** the app is open before the start and the start passes
- **THEN** within a minute the status line shows the ordinary sync status

### Requirement: A device that cannot be verified is shown, and never blamed on the member

The status line SHALL say, when the device holds no usable verification and the latest attempt to obtain one
failed although the service answered, that this device cannot be verified and that sharing is paused, and SHALL
add only what is true in every case: the app keeps retrying and no photo is lost (the promise itself: capability
`privacy-security`). It SHALL clear as soon as verification succeeds.

#### Scenario: The phone cannot give its proof
- **WHEN** the device's verification has expired, the service answers, and still no new verification can be
  obtained
- **THEN** the status line says the device cannot be verified, sharing is paused, the app keeps retrying and no
  photo is lost — with no button and no suggested remedy

### Requirement: The unverified-device line asks nothing, and names a cause only for a refusal

The line saying that this device cannot be verified SHALL NOT be tappable, name a cause, or ask the member to do
anything — except that when the service has refused this phone as not genuine, the line SHALL say this phone was
refused and name the cause (capability `privacy-security`, "A refused phone is told why"), still adding that no
photo is lost and still not tappable; a member who wants to report it does so from the app's menu.

#### Scenario: A refused phone's line names the cause
- **WHEN** a joined member's verification has expired and the service refuses the phone as not genuine when the app
  tries to verify it again
- **THEN** the status line says this phone was refused and why, and that no photo is lost, and it cannot be tapped

#### Scenario: A failure without a verdict names no cause
- **WHEN** a joined member's verification has expired, the service answers, and no new verification is obtained
  and no refusal is given
- **THEN** the status line says the device cannot be verified and sharing is paused, naming no cause

### Requirement: A failing service or network is not told as an unverified device

When the latest attempt to verify the device failed because the service could not be reached, was having trouble
or was being updated, the status line SHALL instead tell that condition (as "A failing service is shown while
photos wait" requires), never that this device cannot be verified. While the device has no usable network, the
network line SHALL be shown instead (as "The joined screen shows one status line in a fixed priority" requires).

#### Scenario: Unreachable server with an expired verification
- **WHEN** the device has a network, its verification has expired, and renewing it fails because the server
  cannot be reached
- **THEN** the status line says SnapSync cannot be reached and that the member's photos are safe, never that this
  device cannot be verified, with no button and no suggested remedy

#### Scenario: An update with an expired verification
- **WHEN** the device's verification has expired and renewing it fails because the service is being updated
- **THEN** the status line says SnapSync is being updated and is back shortly, never that this device cannot be
  verified

#### Scenario: Offline with an expired verification
- **WHEN** the device's verification has expired and renewing it fails because the device is offline
- **THEN** the status line says the device is offline, not that it cannot be verified

### Requirement: An unverified device is told only after a fresh attempt failed

The line saying that this device cannot be verified SHALL NOT appear while the current verification still works,
however close to renewal, and SHALL NOT be shown on opening the app on the strength of a failure from before
that opening — only once the attempt that opening triggers has also failed.

#### Scenario: A verification about to be renewed is not an alarm
- **WHEN** the device's verification still works but is due for renewal and a renewal attempt fails
- **THEN** the status line shows the ordinary sync status

#### Scenario: Opening the app retries before alarming
- **WHEN** an earlier background attempt failed and the member opens the app
- **THEN** the ordinary status shows until the attempt triggered by opening also fails; if it succeeds
  the cannot-verify line never appears

### Requirement: A failing service is shown while photos wait

The status line SHALL say, while photos wait to be shared or received (or the device's verification has expired)
and the app's latest attempt to reach SnapSync's service failed, which of three conditions applies (capability
`app-experience`, "A failing service is told as what it is"): SnapSync cannot be reached, SnapSync is having
trouble, or SnapSync is being updated and is back shortly. It SHALL add that the member's photos are safe and
will be shared and received once the service works.

#### Scenario: Photos wait while the service is in trouble
- **WHEN** a joined member has photos waiting to be shared and the service keeps answering that it failed
- **THEN** the status line says SnapSync is having trouble and that their photos are safe, and it cannot be tapped

#### Scenario: Photos wait during an update
- **WHEN** a joined member has photos waiting to be received while the service is being updated
- **THEN** the status line says SnapSync is being updated and is back shortly, and that their photos are safe

#### Scenario: Photos wait while the service cannot be reached
- **WHEN** a joined member with a network has photos waiting to be shared and the service does not answer
- **THEN** the status line says SnapSync cannot be reached and that their photos are safe, not that the device is
  offline

### Requirement: The failing-service line appears only on a fresh failure that matters

A failing-service line SHALL NOT be tappable or ask the member to do anything, SHALL NOT replace "Up to date"
while nothing waits, and SHALL NOT be shown on opening the app on the strength of a failure from before that
opening — only once the attempt that opening triggers has also failed. It SHALL clear as soon as an attempt
succeeds. While the device has no usable network, the network line SHALL be shown instead (as "The joined screen
shows one status line in a fixed priority" requires).

#### Scenario: Nothing waiting, nothing said
- **WHEN** a joined member is up to date and the service is failing
- **THEN** the status line reads "Up to date"

#### Scenario: Opening the app retries before telling
- **WHEN** a background attempt failed while photos waited and the member opens the app
- **THEN** the ordinary status shows until the attempt triggered by opening also fails; if it succeeds the
  service's line never appears

#### Scenario: The line clears once the service works
- **WHEN** the status line says SnapSync is having trouble and the next attempt succeeds
- **THEN** the status line shows the ordinary status again

### Requirement: The app says when it cannot reach the network

While the app is open, it SHALL tell the user when the device gives it no usable network, and SHALL say which of
two causes applies: the network is **blocked** for SnapSync — a setting of SnapSync's the user can change, such
as its mobile-data switch — or the device is **offline** — it has no network at all. When blocked, the notice
SHALL offer to open SnapSync's page in the phone's Settings; when offline it SHALL offer nothing, since only
connecting helps.

#### Scenario: Mobile data switched off for SnapSync, away from Wi-Fi
- **WHEN** the user has turned off mobile data for SnapSync and the device has only mobile data
- **THEN** the app says the network is blocked for SnapSync and offers to open its Settings page

#### Scenario: Airplane mode
- **WHEN** the device has no network at all
- **THEN** the app says the device is offline and offers no Settings action

### Requirement: Only a lasting loss of the network is reported as one

The notice of a missing network SHALL NOT appear for a drop that lasts only a few seconds, and SHALL clear as
soon as the network returns. A server that does not answer while the device has a network SHALL NOT be reported
this way. Mobile data being switched off for SnapSync while the device is on Wi-Fi SHALL NOT be reported,
because the app can use the network then.

#### Scenario: A brief drop shows nothing
- **WHEN** the network drops for a second or two and comes back
- **THEN** no notice appears

#### Scenario: Mobile data off but on Wi-Fi
- **WHEN** mobile data is switched off for SnapSync and the device is on Wi-Fi
- **THEN** no notice appears

#### Scenario: The server is down, not the network
- **WHEN** the device has a network but the server does not answer
- **THEN** no network notice appears; whatever failed says so as it does without this notice

### Requirement: The app resumes its work when the network returns

When the network returns while the app is open, the app SHALL resume its work at once — what opening the app
does — without the user doing anything. Where the notice of a missing network appears and what it prevents is
each screen's: the joined screen's status line, the create screen (capability `create-event`) and the join
screen (capability `join-event`).

#### Scenario: The network returns while the app is open
- **WHEN** the notice is shown and the network returns
- **THEN** the notice clears and the app resumes its work — received photos start arriving and the status
  updates — without the user leaving or reopening the app

### Requirement: "Up to date" is never claimed before the app has looked

The status line SHALL NOT read "Up to date" until the app has actually read, since it was opened, what the
member has to share, what has been shared, and what there is to receive. Until then it SHALL show a neutral line
saying it is loading, with no check mark, arrows or attention styling — unless a condition that outranks it is
already known (see "The joined screen shows one status line in a fixed priority"), which it shows instead. A
read that finds nothing to do SHALL settle to "Up to date".

#### Scenario: A cold launch shows the neutral line
- **WHEN** the app launches into a joined event, no condition that outranks reading is known, and it has not
  finished reading its state
- **THEN** the status line is neutral and never shows "Up to date"

#### Scenario: A short visit never shows a false settle
- **WHEN** the member opens the app and leaves it before any read completes
- **THEN** "Up to date" was never shown during that visit

#### Scenario: Outstanding work never reads as a regression
- **WHEN** the first read completes and finds work outstanding
- **THEN** the line moves from the neutral line to work in progress, never from "Up to date"

#### Scenario: Nothing to share still settles
- **WHEN** the member shares nothing and everything to receive has arrived
- **THEN** the status line reads "Up to date"

### Requirement: Direction arrows show the work left and the transfer running

While work remains, the status line SHALL show an upload arrow when some of the member's photos are not yet
shared and a download arrow when some of the others' photos have not yet arrived. An arrow SHALL pulse while a
transfer in its direction is actually running and stay still while work waits; the line SHALL read "Photos on
their way…" when any arrow pulses, whichever direction it is.

#### Scenario: Photos arriving
- **WHEN** the member's uploads are done and others' photos are downloading
- **THEN** only the download arrow shows, pulsing, with "Photos on their way…"

#### Scenario: Photos leaving
- **WHEN** everything to receive has arrived and the member's photos are uploading
- **THEN** only the upload arrow shows, pulsing, with "Photos on their way…" — never a line that says photos
  are arriving

### Requirement: With no transfer running, the status line says what the work waits for

While work remains and no arrow pulses, the status line SHALL read "Waiting for Wi-Fi…" when the work waits
because the member chose not to use mobile data for photos and the phone is on a network that choice avoids
(capability `mobile-data`), "Waiting for photos…" when the only work left is photos the other members have
declared but not yet finished sharing — work this device cannot do anything about — and "Photos queued…"
otherwise.

#### Scenario: A new photo waiting to upload
- **WHEN** the member takes an in-range photo and no upload is running yet
- **THEN** a still upload arrow appears with "Photos queued…"

#### Scenario: Waiting for the others' photos
- **WHEN** everything that can be received has arrived, the member's own photos are shared, and another member
  has declared photos that have not finished uploading
- **THEN** a still download arrow shows with "Waiting for photos…", and the line does not read "Up to date"

#### Scenario: The device's own waiting work comes first
- **WHEN** the member has a photo waiting to upload, no transfer is running, and another member has declared
  photos that have not finished uploading
- **THEN** the line reads "Photos queued…"

#### Scenario: Photos waiting for Wi-Fi are named
- **WHEN** a member with mobile data off is on mobile data and has a photo waiting to upload
- **THEN** a still upload arrow is shown with "Waiting for Wi-Fi…"

#### Scenario: Reaching Wi-Fi replaces the waiting line
- **WHEN** that member's phone joins an unrestricted Wi-Fi while the app is open
- **THEN** the waiting line is replaced by "Photos on their way…" while the photo uploads

### Requirement: "Up to date" means no direction has work left

"Up to date" SHALL be shown exactly when neither arrow is shown and the member shares or receives; with both
switched off and neither arrow shown the line reads "Not sharing or receiving" ("With both directions switched
off, the status line says so"). A direction the member switched off has no work and therefore no arrow:
switching it off withdraws the photos not yet shared, an upload under way included, or stops the downloads under
way (capability `manage-membership`).

#### Scenario: Receive-only ignores the member's own gallery
- **WHEN** a receive-only member has unshared photos in their library and all received photos have
  arrived
- **THEN** the status line reads "Up to date"

#### Scenario: Switching sharing off mid-upload clears the upload arrow
- **WHEN** a member switches sharing off while a photo is uploading, and everything to receive has arrived
- **THEN** the upload arrow disappears at once and the line reads "Up to date"

### Requirement: Progress counts only what this membership shares

The upload side of the status SHALL count exactly the member's photos this membership shares (capability
`photo-sharing`) — a photo counts from the moment it is taken, photos the rules exclude never count, photos
received from others never count, and uploads made for other events never stand in for this event's photos — so
the status can always reach "Up to date" and never reaches it early.

#### Scenario: An excluded screenshot does not hold the status open
- **WHEN** the member takes a screenshot during the event and all their camera photos are shared
- **THEN** the status line reads "Up to date"

#### Scenario: Earlier uploads do not mask this event's work
- **WHEN** the device uploaded many photos for a previous event and three of this event's photos are
  still unshared
- **THEN** the upload arrow shows until those three are shared

### Requirement: There is to receive what the others declared, not only what is ready

The download side SHALL count every photo the other members have declared they share in the event, from the
moment this device learns of it, not only the photos already complete enough to fetch — so a receiver's total
matches what the sharers are sharing rather than trailing it, and the download side never reads complete while a
declared photo is still on its way.

#### Scenario: Photos still uploading count toward what there is to receive
- **WHEN** another member shares 200 photos, 7 of them have finished uploading and this device has received 6
- **THEN** this member's counts read 6 of 200 received, not 6 of 7

### Requirement: What there is to receive grows and shrinks with the event

What the download side counts SHALL grow as other members add photos, and SHALL shrink when a declared photo is
withdrawn before it arrived: deleted, no longer within its sharer's range, or declared by a member who left
before it arrived. A photo that arrived from a member who later left SHALL keep counting.

#### Scenario: New contributions reopen the download side
- **WHEN** another member adds photos while this member is "Up to date"
- **THEN** the download arrow appears until the new photos have arrived

#### Scenario: A departing member's undelivered photos stop counting
- **WHEN** a member leaves while 50 of their declared photos have not finished uploading, and 20 of theirs had
  already arrived
- **THEN** the other members' totals drop by those 50 and keep the 20

#### Scenario: A withdrawn photo stops counting
- **WHEN** a member deletes a photo they had declared before it finished uploading
- **THEN** the other members' totals drop by one

### Requirement: The joined screen shows how long the event lasts

The joined screen SHALL show the event's date range in the device's own timezone — as its first and last
calendar day, or, for an event that starts and ends on the same day, as that day with its start and end times —
together with how far the event is in its life: how long until it starts, how long until it ends, or that it has
ended. The last day SHALL be the calendar day the end falls on, an end at midnight included, so the range reads
as the host chose it.

#### Scenario: A same-day event shows its times
- **WHEN** a member is joined to an event running today from 18:00 to 23:00
- **THEN** the screen shows today, 18:00 to 23:00, and how long until it ends

#### Scenario: Dates in the device's timezone
- **WHEN** an event starts at 22:00 UTC on 13 July and the device is in a UTC+2 timezone
- **THEN** the range shown begins on 14 July

#### Scenario: An end at midnight shows the day it falls on
- **WHEN** a member opens the joined screen of an event running from 12 July, 14:00 to 14 July, 00:00
- **THEN** the screen shows 12 to 14 July

#### Scenario: An event ending at the next midnight spans two days
- **WHEN** a member is joined to an event running from 13 July, 18:00 to 14 July, 00:00
- **THEN** the screen shows 13 to 14 July, not a same-day event with its times

### Requirement: The time left is given in days, then hours, then minutes

The time until a start or an end SHALL be given in whole days while a day or more remains, then in hours, then
in minutes. While the app is open, what the event's dates say SHALL stay correct to within a minute without any
other trigger.

#### Scenario: A running event counts down in days
- **WHEN** a member opens the joined screen of an event running from 12 to 14 July, with two days and five
  hours left
- **THEN** the screen shows 12 to 14 July and that the event ends in 2 days

#### Scenario: The last day counts in hours, then minutes
- **WHEN** five hours of the event remain, and later forty minutes
- **THEN** the screen says it ends in 5 hours, and later that it ends in 40 minutes

### Requirement: The joined screen counts the photos shared and received

Beneath the status line, the joined screen SHALL count, for each direction, the member's photos this membership
shares and how many of them are shared (capability `photo-sharing`, counted as the upload side of "Progress
counts only what this membership shares"), and the other members' photos there are to receive and how many of
them arrived (capability `receiving-photos`). A direction with work remaining SHALL show both numbers; a
complete direction SHALL show its total alone.

#### Scenario: The receiver's total matches the sharer's
- **WHEN** one member has shared 7 of their 200 photos and another member has received 6 of them
- **THEN** the sharer's counts read 7 of 200 shared and the receiver's read 6 of 200 received

#### Scenario: Syncing in both directions
- **WHEN** 12 of the member's 15 photos are shared and 40 of 52 of the others' photos have arrived
- **THEN** the counts read 12 of 15 shared and 40 of 52 received

#### Scenario: Up to date shows totals
- **WHEN** all 15 of the member's photos are shared and all 52 of the others' have arrived
- **THEN** the status line reads "Up to date" and the counts read 15 shared and 52 received

### Requirement: A direction switched off says so in place of its progress

A direction the member switched off SHALL say it is off instead of its progress. Receiving switched off SHALL
also say how many of the others' photos arrived, once none is still arriving and when any did, since they stay
in the member's library; sharing switched off withdraws what it shared, and shows no number.

#### Scenario: Sharing switched off
- **WHEN** a receive-only member has 40 of 52 photos received
- **THEN** the counts say the member is not sharing, and 40 of 52 received

#### Scenario: Receiving switched off keeps what arrived
- **WHEN** a member who received 40 of the others' photos switches receiving off, and none is still arriving
- **THEN** the counts say the member is not receiving, and that 40 photos were received

#### Scenario: Switching sharing off mid-upload counts nothing as shared
- **WHEN** a member with 3 photos still to share switches sharing off while one of them is uploading
- **THEN** the counts say the member is not sharing at once, with no shared-of-total numbers

### Requirement: The photo counts never contradict the status line

The counts of shared and received photos SHALL be shown only while the status line reads "Up to date" or work in
progress, and SHALL be hidden in every other status. They SHALL stay as current as the status line and never
contradict it: "Up to date" SHALL NOT be shown beside a direction with work remaining.

#### Scenario: No counts while access is missing
- **WHEN** a joined member without photo access opens the joined screen
- **THEN** no counts are shown, only the status line asking for access

#### Scenario: No counts before the start or before the app has looked
- **WHEN** the event has not started, or the app has not yet read its state since it was opened
- **THEN** no counts are shown

#### Scenario: Limited access shows counts
- **WHEN** a member with limited access, 6 selected photos shared, is up to date
- **THEN** the counts read 6 shared, alongside the choices to widen access

### Requirement: The status stays current while the app is open

While the app is in the foreground, any change in what has been shared or received SHALL reach the
status line within about two seconds, including uploads finished by iOS in the background and photos
the app just discovered. Opening the app SHALL show read counts promptly even if background work from
an earlier session has not finished. A failed read SHALL keep the last known status rather than
changing it.

#### Scenario: A background upload finishes while the app is open
- **WHEN** the app is open and iOS finishes uploading one of the member's photos in the background
- **THEN** the status line reflects it within about two seconds

#### Scenario: Photos discovered after opening leave "Up to date"
- **WHEN** the app is open showing "Up to date" and it discovers new photos from other members
- **THEN** within about two seconds the line leaves "Up to date"

#### Scenario: A stuck earlier upload does not blank the status
- **WHEN** the member opens the app while an upload pass from an earlier session is still unwinding
- **THEN** the status line shows real progress rather than staying on the neutral line

#### Scenario: A failed read does not flip the status
- **WHEN** the status line reads "Up to date" and one refresh fails to read
- **THEN** it keeps reading "Up to date"

### Requirement: An ended event is marked without stopping sync

After the end of the event's date range, the joined screen's dates SHALL say the event has ended — never merged
into the status line's text — and SHALL say so within a minute of the end passing while the app is open. Ending
SHALL change nothing else: arrows, status, counts and syncing continue exactly as before (the end bounds only
which photos may be shared — capability `event-lifetime`).

#### Scenario: Ended and still syncing
- **WHEN** the event's range has ended and uploads are still outstanding
- **THEN** the dates say the event has ended, the status line reads "Photos queued…" and the
  uploads continue

#### Scenario: The marker appears while open
- **WHEN** the app is open and the event's end passes
- **THEN** within a minute the dates say the event has ended

### Requirement: After the end, the screen says how many it waits for

After the end, while the status line reads "Up to date" or "Waiting for photos…", the joined screen SHALL also
say, with the photo counts, how many of the members still in the event it is waiting for to finish sharing,
without the event's total (capability `event-lifetime`).

#### Scenario: Waiting for the others
- **WHEN** the range has ended, this member is up to date, and two of the event's five members have not yet
  finished sharing
- **THEN** the screen says the event is waiting for 2 members

#### Scenario: Waiting for the others' photos after the end
- **WHEN** the range has ended, this member has shared everything and holds everything that has arrived, and one
  of the event's members still has declared photos uploading
- **THEN** the status line reads "Waiting for photos…" and the screen says the event is waiting for 1 member

### Requirement: After the end, the screen says when everyone has shared

Once every member still in an ended event has finished sharing — settled what they share, and every photo they
share has reached the event — and this member is up to date, the joined screen SHALL say that everyone has
shared their photos instead of how many it waits for, whether or not the others have received everything yet. A
guest joining late, or a member sharing more photos, SHALL turn that back into how many it waits for.

#### Scenario: Everyone has shared
- **WHEN** the range has ended, this member is up to date, and every member still in the event has finished
  sharing, though one of them has not yet received every photo
- **THEN** the screen says everyone has shared their photos

#### Scenario: A late guest turns it back
- **WHEN** the screen says everyone has shared and a guest joins the event and starts sharing
- **THEN** the screen says the event is waiting for 1 member again

### Requirement: The joined screen explains how the event works for this member

The joined screen SHALL explain, beneath the status line, how the event works for this member: what happens to
their photos, what happens to the group's photos, and what to do when photos are not arriving. The explanation
SHALL always be shown — before the start, while the event runs, after its end, with or without photo access —
until the event's photos are deleted (requirement "The joined screen is whole until the event is deleted"), and
SHALL NOT be dismissible.

#### Scenario: Before the start and after the end
- **WHEN** a member opens the joined screen before the event starts, and again after it ended
- **THEN** both times the explanation names the same range of their photos that go to the group

### Requirement: The explanation follows the member's choices and access

The explanation of how the event works SHALL follow the member's current choices and access (capability
`manage-membership`), the same on iPhone and Android. A direction switched off by choice SHALL look different
from one held back by missing access, which is a problem to fix.

#### Scenario: Off by choice, or held back
- **WHEN** one member switched sharing off and another has no photo access
- **THEN** the explanation shows the first as their choice and the second as a problem to fix

### Requirement: The explanation says which of the member's photos are shared

With sharing on and full access, the explanation SHALL say that the photos they take within the range they share
go to the group, naming that range in the device's own calendar days — the same statement before the start,
while the event runs and after its end. Under limited access it SHALL say that only their selected photos within
that range are shared, with the routes to widen access beside it (capability `photo-access`).

#### Scenario: The range the member chose is the one named
- **WHEN** a member shares only part of the event's range
- **THEN** the explanation names that part, not the event's whole range, and updates at once when they
  change it

#### Scenario: Limited access
- **WHEN** a member with limited access opens the joined screen
- **THEN** the explanation says only their selected photos are shared, with the choices to choose more photos
  and to allow full access beside it

### Requirement: The explanation says where the group's photos arrive, and how to catch up

With receiving on, the explanation SHALL say that the group's photos land in the member's gallery on their own —
in the event's album, named, when the member chose one (capability `event-album`), and beside their own photos
otherwise. It SHALL always say that when photos are not arriving, opening the app makes them catch up
(capability `delivery`).

#### Scenario: A sharing and receiving member
- **WHEN** a member with full access, sharing the whole event and receiving into an album, opens the joined
  screen
- **THEN** it says their photos taken within the event's dates go to the group, that the group's photos land
  in their gallery in the event's album, and that opening the app catches up photos that are not arriving

#### Scenario: No album
- **WHEN** a receiving member chose not to have an album
- **THEN** the explanation says the group's photos land beside their own photos

#### Scenario: The remedy is always there
- **WHEN** a member opens the joined screen in any status
- **THEN** it tells them that opening the app makes photos that are not arriving catch up

### Requirement: The explanation says what is not happening and how to change it

Where something is not happening, the explanation SHALL say so plainly and say how to change it, with a direct
route there: a direction the member switched off SHALL say they are not sharing, or not receiving, and lead to
the event's settings; missing photo access SHALL say that nothing is shared and nothing is received and lead to
the same access action the status line offers (capability `photo-access`).

#### Scenario: Sharing switched off
- **WHEN** a member has switched sharing off
- **THEN** the explanation says they are not sharing, and tapping its route opens the event's settings

#### Scenario: Receiving switched off
- **WHEN** a member has switched receiving off
- **THEN** the explanation says they are not receiving, and tapping its route opens the event's settings

#### Scenario: No photo access
- **WHEN** a joined member has no photo access
- **THEN** the explanation says nothing is shared and nothing is received, and tapping its route does what
  the status line's access action does

### Requirement: A device that lost the event's key asks for its invite

When the device is in an encrypted event but no longer holds the event's key — after the phone was restored onto
a new device, or the phone's own protection of the key was reset — the joined screen SHALL say so in its status
line and ask the member to open the event's invite again, for example from another member. The line SHALL NOT be
tappable. A device that merely cannot read the key for a moment — a phone locked since it was started — SHALL
NOT show this line.

#### Scenario: A restored phone asks for the invite
- **WHEN** a member restores their phone onto a new device and opens SnapSync, and the event's key did not come with it
- **THEN** the joined screen's status line asks them to open the event's invite again, and no photo is uploaded or
  downloaded

#### Scenario: A locked phone is not mistaken for a lost key
- **WHEN** a member's phone is woken in the background while still locked since it was started
- **THEN** the joined screen does not ask for the invite once the phone is unlocked and the app opened

### Requirement: Without the event's key nothing moves until the invite is opened

While the event's key is missing, nothing SHALL be uploaded or downloaded and the progress SHALL NOT advance,
and the member SHALL stay in the event with every setting unchanged. Opening the event's whole invite SHALL end
this (capability `invite-link`).

#### Scenario: The invite ends it
- **WHEN** a member whose phone lost the event's key opens the event's whole invite
- **THEN** the status line returns to the event's ordinary status, and sharing and receiving resume where they stopped

### Requirement: The joined screen is whole until the event is deleted

Once an event is joined, the app SHALL show one joined screen carrying the event's name, a statement that this
device has joined the event, the event's dates, a single status line, an explanation of how the event works for
this member, its invite (capability `invite-link`), and the membership actions — settings, leave and rename
(rename as capability `manage-membership` offers it). The joined statement SHALL read the same for the member
who created the event and for every other member.

#### Scenario: Host and guest are told the same
- **WHEN** the member who created an event and a guest who scanned its invite each open the joined screen
- **THEN** both are told they have joined the event, in the same words

### Requirement: Every part of the joined screen stays, whatever the status

Every part of the joined screen SHALL be present whatever the status line says, including without photo access,
before the event starts, after it ended, and while the device cannot be verified. The invite and the settings
and leave actions SHALL stay in reach at the bottom of the screen however much the screen above them holds.

#### Scenario: No access still shows everything
- **WHEN** a joined member has no photo access
- **THEN** the event name, the joined statement, the dates, the explanation, the invite, settings, leave and
  rename are all present, with the status line asking for access

#### Scenario: Before the start everything is available
- **WHEN** a joined event has not started yet
- **THEN** the member can already share the invite, show its QR code, change settings, rename and leave

#### Scenario: After the end everything is still available
- **WHEN** a member opens the joined screen days after the event's range ended, its photos not yet deleted
- **THEN** the member can still share the invite, show its QR code, change settings, rename and leave

#### Scenario: The actions stay in reach on a small phone
- **WHEN** a member opens the joined screen on the smallest supported phone and its content is taller than
  the screen
- **THEN** the invite, settings and leave stay visible at the bottom while the content above them scrolls

### Requirement: A deleted event's screen says it is over and keeps only what still applies

Once the event's photos have been deleted (capability `event-lifetime`), the joined screen SHALL stay on that
event and carry only the event's name, its dates, a statement — in place of the status line — that the event is
over and its photos were removed from SnapSync while everything already received stays in the library, the photo
counts as they last stood, and Leave; it SHALL offer no invite, settings or rename, and no explanation of how
the event works.

#### Scenario: A deleted event is shown as over
- **WHEN** a member opens SnapSync after their event's photos were deleted
- **THEN** the joined screen still shows that event's name and dates, says the event is over, its photos were
  removed from SnapSync and what they received stays in their library, shows the counts as they last stood,
  and offers only Leave

### Requirement: The joined screen shows how many members the event has

The joined screen SHALL always show how many members the event has now — devices that joined and have not
left, this one included — in every status, until the event's photos are deleted. The number SHALL be brought up
to date each time the app comes to the foreground; it MAY lag a join or a leave made while the app stays
open.

#### Scenario: The host alone
- **WHEN** a host has just created and joined an event nobody else has joined yet
- **THEN** the joined screen says the event has 1 member

#### Scenario: Guests joined
- **WHEN** three guests joined the host's event and the host opens SnapSync
- **THEN** the joined screen says the event has 4 members

#### Scenario: A member leaves
- **WHEN** one of four members leaves and another member next opens SnapSync
- **THEN** that member's joined screen says the event has 3 members

#### Scenario: Shown without counts too
- **WHEN** a joined member without photo access opens the joined screen
- **THEN** the number of members is shown although no photo counts are

#### Scenario: Not shown once deleted
- **WHEN** a member opens the joined screen of an event whose photos were deleted
- **THEN** no number of members is shown

### Requirement: An event kept open past its end says until when guests can join

For an event whose host chose, when creating it, a day after the end of its date range until which guests can
join (capability `create-event`), the joined screen SHALL say until which day guests can join it — whether the
event was created before, during or after its range — for as long as that day has not passed, in the device's
own timezone.

#### Scenario: A back-dated event
- **WHEN** a host creates on 12 October an event for 2–4 October and chooses 7 days, then opens the joined
  screen
- **THEN** besides its dates and that it has ended, the screen says guests can join until 19 October

#### Scenario: An event kept open ahead of time
- **WHEN** a host creates on 1 October an event for 10–11 October, chooses 7 days after it ends, and a member
  opens the joined screen on 5 October
- **THEN** besides its dates, the screen says guests can join until 18 October

### Requirement: A day until which guests can join is shown only while it says something

Until when guests can join SHALL NOT be shown for an event whose host left that day at the end of the range, nor
once the day has passed (joining stays possible until the event's photos are deleted — capability
`event-lifetime`).

#### Scenario: A regular event
- **WHEN** a member opens the joined screen of an event whose host left the day guests can join until at the end
  of its range
- **THEN** the screen says nothing about until when guests can join

#### Scenario: The day has passed
- **WHEN** a member opens the joined screen of an event kept open past its end after the day the host chose
- **THEN** the screen no longer says until when guests can join
