# event-lifetime Specification

## Purpose

Serves hosts and guests of a short-lived event with plain promises about how its life runs, from creation to the
deletion of its photos. The date range bounds only which photos may be shared; an event has an open-until date — its
end, or a later date its host chose at creation — and nothing closes: joining, sharing,
receiving and renaming keep working until the photos are deleted, so a guest who scans late still joins and
contributes. The photos are deleted soon after everyone still in the event has shared and received everything once
the open-until date has passed, a few days after the last activity at the latest, and never later than 30 days after
the open-until date — the retention promise every member relies on. The app never leaves an event on its own; a
deleted event is shown as over.
Decision record: changes/archive/2026-10-12-back-dated-events

## Requirements

### Requirement: The date range closes nothing

The end of an event's date range SHALL bound only which photos may be shared (capability `photo-sharing`);
reaching it SHALL close nothing. Until the event's photos are deleted (see "An event's photos are deleted once
it is finished, and after 30 days at the latest"), joining, rejoining, sharing in-range photos, withdrawing
them, receiving, renaming and changing settings SHALL all keep working after the range has ended, including
after the event's open-until date.

#### Scenario: A late guest still joins
- **WHEN** a guest scans the invite a week after the event's range ended, while its photos have not been
  deleted
- **THEN** they can join and their photos taken within the range are shared

#### Scenario: Sync continues after the end
- **WHEN** a member still has in-range photos to upload after the range ended
- **THEN** they upload and reach the other members as before

#### Scenario: A rename after the end
- **WHEN** a member renames an event days after its range ended, while its photos have not been deleted
- **THEN** the new name shows for every member

### Requirement: A member who leaves keeps contributing what they shared

Photos a member shared before leaving SHALL remain part of the event for the other members, including
members who join later, until the event's photos are deleted — unless the member withdraws them (capability
`photo-sharing`).

#### Scenario: A late joiner sees a departed member's photos
- **WHEN** a member shares photos and leaves, and a new guest joins afterwards
- **THEN** the new guest receives the departed member's photos

### Requirement: A member's share is settled only after their own range has ended

A member's device SHALL settle which of its photos it shares to an event only after the member's own capture
range has ended — for most members the event's end; earlier for a range that ends before it, later for one that
ends after it (capability `photo-sharing`) — and only once it has looked at the photo library since then, so
that every photo the member took within their range is part of what they share — including photos only in iCloud
or taken while the phone was offline.

#### Scenario: A photo from the last evening
- **WHEN** a member takes a photo an hour before the range ends and their phone stays off until the next
  day
- **THEN** that photo is shared to the event

### Requirement: Only a complete look after the end settles a member's share

Only a look that read everything the member shares from — the library, or under limited access the selection —
and began after their range ended SHALL settle what the member shares: a look that could not be made, or that
began before the end, SHALL leave the share unsettled until a later look succeeds. A member who shares nothing
has nothing to look at, and their device SHALL settle once their range has ended.

#### Scenario: A look that fails after the end settles nothing
- **WHEN** a member's range has ended and their phone cannot read their photo library, while every other member
  is done
- **THEN** the event is not finished, and once the phone reads the library it shares the in-range photos it finds
  and then settles

#### Scenario: A member who shares nothing settles at the end
- **WHEN** a member who only receives has a range that ends, and every photo of the others is in their library
- **THEN** that member is done without their phone looking at the library

### Requirement: Settling starts over after a rejoin and never stops sharing

A member who leaves and joins the event again SHALL settle again, whatever their device said before the leave.
Settling SHALL NOT wait for the photos to finish uploading, and SHALL NOT stop the member sharing: until the
event's photos are deleted, a member's device that finds more photos to share SHALL still share them.

#### Scenario: Selecting more photos after the end
- **WHEN** a limited-access member adds in-range photos to their selection after the range ended, before
  the event's photos were deleted
- **THEN** those photos are shared to the event, and every other member receiving them is not done until
  they have arrived

#### Scenario: Rejoining after the end settles again
- **WHEN** a member whose range has ended and whose phone had settled leaves the event, then joins it again while
  the service cannot tell the phone which of its photos it already holds
- **THEN** the member's phone settles again, and the event can finish without
  waiting for its latest deletion date

### Requirement: A member is done once all they share and receive has arrived

A member SHALL count as **done** with the event once their device has settled its share, every photo it shares
has reached the event, and — if the member receives — every photo of the others is in their library or was
deleted by them there. Being done SHALL NOT be final: new photos from another member, or a new photo of their
own within their range, SHALL make them not done until their device has caught up. A member who left SHALL count
as done with whatever of theirs had reached the event.

#### Scenario: A late guest's photos reopen the others
- **WHEN** every member of an ended event is done and a late guest joins and shares photos
- **THEN** the other members are not done until those photos are in their libraries

#### Scenario: A range that ends after the event keeps it unfinished
- **WHEN** a member's range ends two days after the event's end, and every other member is done by then
- **THEN** the event is not finished before that member's range has ended and their device has settled, and
  their photos from those two days are shared

#### Scenario: A range that ends early is done early
- **WHEN** a member who shares but does not receive has a range ending on Saturday evening, their phone settles
  that evening once their photos have reached the event and then stays off, and the event ends on Sunday with
  every other member done
- **THEN** the event is finished without waiting for that phone

### Requirement: An event's photos are deleted once it is finished, and after 30 days at the latest

An event's photos SHALL be deleted from the server within about a day of whichever comes first: the event being
finished; 3 days after the latest of its open-until date, the last time a device joined, and the moment its last
photo arrived; or every member who joined having left. These SHALL apply only to an event someone has joined.

#### Scenario: Everyone has everything
- **WHEN** an event's range ended on Sunday evening and by Monday morning every member has shared and
  received all of its photos
- **THEN** within about a day its photos are gone from the server, without waiting 3 days

#### Scenario: A member who never comes back
- **WHEN** one member's phone stays off after the range ends while the others are done, and no photo reaches
  the event and nobody joins for 3 days after the end
- **THEN** the event's photos are deleted about 3 days after the end

#### Scenario: Photos still arriving push deletion back
- **WHEN** a member's last photos reach the event two days after the range ended while another member is
  still silent
- **THEN** the photos are deleted about 3 days after those last photos arrived, not 3 days after the end

### Requirement: An event is finished once it is past its open-until date and everyone in it is done

An event SHALL be **finished** once its open-until date has passed and every member still in it is done (see "A
member is done once all they share and receive has arrived"); a guest joining afterwards SHALL make it
unfinished again until they are done too.

#### Scenario: A late guest keeps the event alive
- **WHEN** a guest joins two days after the end while another member is still silent
- **THEN** the photos are kept at least 3 days after that join, and the guest receives them

### Requirement: No event outlives its latest day

Whatever else happens, an event and its photos SHALL be deleted at the earlier of 30 days after its open-until
date and 60 days after the later of its start and the moment it was created; an event nobody ever joined lives
until then. That latest moment SHALL be fixed at creation and SHALL NOT be extended by anything afterwards,
including a rename, a join or a photo arriving.

#### Scenario: A back-dated event
- **WHEN** a host creates on 1 June an event for a weekend in May, chooses 7 days, and is done at once
- **THEN** its photos are not deleted before 8 June, so guests who scan the invite that week still join and
  receive them

#### Scenario: An event created ahead of its start
- **WHEN** an event is created on 1 June for a range from 20 to 22 June, and one member stays silent
- **THEN** its photos are deleted no later than 30 days after 22 June

#### Scenario: The latest day
- **WHEN** an event keeps receiving photos and new members long after its open-until date
- **THEN** its photos are deleted no later than 30 days after its open-until date, and no later than 60 days
  after the later of its start and its creation

#### Scenario: A month-long event kept open a month
- **WHEN** a host creates on 1 July an event from 1 to 31 July, chooses 30 days, and it keeps receiving photos and
  new members until the end of August
- **THEN** its photos are deleted no later than 30 August, not 30 days after its open-until date

#### Scenario: A rename does not extend the lifetime
- **WHEN** a member renames an event after its range ended
- **THEN** its photos are deleted no later than they would have been without the rename

#### Scenario: Created but never joined
- **WHEN** a host creates an event and cancels before confirming the join
- **THEN** the event and its invite still work until 30 days after its open-until date

### Requirement: Deletion removes the photos and closes the invite

From the deletion of its photos on, an event SHALL admit no one, and its invite SHALL lead to no photos. The
deletion SHALL remove every photo shared to the event from the server, except a photo another still-existing
event also holds.

#### Scenario: An invite opened after the deletion
- **WHEN** someone opens an event's invite after the event's photos were deleted
- **THEN** they cannot join the event, and the invite leads to no photos

### Requirement: A leave counts even when the service could not take it at once

A member's leave SHALL count toward the deletion of the event's photos even if it was made offline or while the
service was failing, once the service takes it, without the member doing anything more.

#### Scenario: A leave made offline still counts
- **WHEN** the last member leaves while offline and is online again the next day
- **THEN** the event's photos are deleted within about a day after that, without the member doing
  anything more

#### Scenario: A leave the service failed to take still counts
- **WHEN** the last member leaves while the service is failing, and the service works again the next day
- **THEN** the event's photos are deleted within about a day after that, without the member doing anything more

### Requirement: A member counts as done only once the service knows it

A member SHALL count as done only once the service has learned it from their phone: while their phone cannot
tell it, the photos SHALL NOT be deleted on account of that member before the 3-day limit and the latest day,
and SHALL be deleted as for any finished event once it has.

#### Scenario: A member who cannot say they are done holds deletion back
- **WHEN** after the range ended one member has received every photo, but the service fails each time their phone
  tells it so, while every other member is done
- **THEN** the photos are not deleted on that member's account before the 3-day limit, and are deleted within
  about a day once their phone has told the service

### Requirement: Deletion is never announced and never touches anyone's library

Deleting an event or its photos SHALL NOT send any notification the member sees; each member's app learns of
it on its own and keeps the member on the event, telling them it is over (requirement "The app never leaves an
event on its own"; what the screen shows: capability `sync-status`). Photos already in a member's photo
library SHALL stay there when the event or its photos are deleted.

#### Scenario: A member opens the app after deletion
- **WHEN** an event's photos have been deleted and a member opens the app days later
- **THEN** no notification was ever shown, the app says the event is over, and the photos they had received
  are still in their library

### Requirement: An event stays open until the date its host chose

Every event SHALL have an **open-until date**, fixed at creation: the day its host chose when creating it, or
the end of its range when the host chose none. A chosen day SHALL NOT be before the end of the range, and SHALL
NOT be more than about 30 days after the later of that end and the moment the event was created; an event asked
for with a day outside that bound SHALL NOT be created. When the app asks the host for a day is capability
`create-event`.

#### Scenario: No choice keeps the end
- **WHEN** a host creates an event that ends on Sunday evening without choosing a day
- **THEN** the event may be finished, and its photos deleted, from Sunday evening on

#### Scenario: A chosen day is bounded
- **WHEN** a host creating an event that ends on 10 June, on 1 June, asks to keep it open until 15 July
- **THEN** the event is not created, and no event of theirs is kept open past 10 July

### Requirement: The open-until date holds deletion back and changes nothing else

An event SHALL NOT be finished — and its photos SHALL NOT be deleted for being finished or idle — before its
open-until date. The open-until date SHALL NOT change which photos are shared; that remains the range's alone.

#### Scenario: Guests join a party that is over
- **WHEN** a host creates on Monday an event for Saturday's party, choosing 7 days, and shares the invite
- **THEN** guests who scan it during the following week join and share their photos taken on Saturday, and
  receive everyone's

#### Scenario: A party kept open before it starts
- **WHEN** a host creates on Monday an event for Saturday 14:00 to 23:00, choosing 7 days, and every guest present
  on Saturday has shared and received everything by Sunday morning
- **THEN** the event's photos are kept, and guests who scan the invite until the following Saturday evening still
  join, share their photos taken on Saturday, and receive everyone's

#### Scenario: The host alone does not finish it
- **WHEN** the host of a back-dated event has shared and received everything an hour after creating it
- **THEN** the event's photos are kept, and the invite still works, until at least the chosen date

#### Scenario: The range still bounds the photos
- **WHEN** a guest of a back-dated event took photos the day after the party, before the chosen date
- **THEN** those photos are not shared

### Requirement: The app never leaves an event on its own

The app SHALL NOT end a membership on its own — not when the event's range ends, not when the member is done,
not when the event is finished and not when its photos are deleted. A membership SHALL end only when the member
leaves, or when they open another event's invite and switch (capability `invite-link`).

#### Scenario: A finished event stays on screen
- **WHEN** an event becomes finished while the member's phone is in their pocket
- **THEN** the next time they open SnapSync they are still in the event, shown as up to date

### Requirement: A deleted event stays on the phone and is said to be over

Once the server confirms an event's photos were deleted — whether it is asked about the event, or answers so
when the member's phone shares photos or renames the event — the app SHALL keep the member on it, say it is over
(capability `sync-status`), and share nothing more to it.

#### Scenario: A deleted event is not left silently
- **WHEN** a member opens SnapSync after the event's photos were deleted
- **THEN** they are still in the event, the app says it is over, and the photos they received are in their
  library

#### Scenario: Sharing into a deleted event marks it over
- **WHEN** the member's phone shares photos in the background and the service answers that the event's photos
  were deleted
- **THEN** the next time the member sees the joined screen it says the event is over, they are still in the
  event, and nothing more is shared to it

### Requirement: Only the server's confirmation makes an event over

The app SHALL NOT treat an event as deleted on any evidence but the server's confirmation: not while offline,
not on a server error, not on an answer it does not understand, and not when the server merely fails to find the
event before the latest day its photos may live. Every doubt SHALL resolve toward the event still running.

#### Scenario: A server error never ends a membership
- **WHEN** the member opens the app while the server is failing or the phone is offline
- **THEN** the member stays in the event and nothing says it is over

#### Scenario: A premature "gone" is disbelieved
- **WHEN** the server fails to find the event before the latest day its photos may live, without confirming
  they were deleted
- **THEN** the member stays in the event and sharing continues

### Requirement: Only the name changes after creation, until the photos are deleted

After an event is created, its name SHALL be the only thing about the event anyone can change (capability
`manage-membership`), and only until its photos are deleted. Its date range, its open-until date and its
lifetime SHALL stay exactly as created.

#### Scenario: Widening the range is impossible
- **WHEN** someone holding the invite tries to change an event's date range after creation
- **THEN** the range is unchanged, so no member's shared range can be widened after the fact

#### Scenario: The open-until date cannot be extended
- **WHEN** someone holding the invite tries to move an event's open-until date later after creation
- **THEN** the date is unchanged, and so is the latest day its photos are deleted
