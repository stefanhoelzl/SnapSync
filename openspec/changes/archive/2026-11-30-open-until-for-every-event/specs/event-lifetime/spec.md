## MODIFIED Requirements

### Requirement: An event stays open until the date its host chose

Every event SHALL have an **open-until date**, fixed at creation: the day its host chose when creating it, or the
end of its range when the host chose none. A chosen day SHALL NOT be before the end of the range, and SHALL NOT be
more than about 30 days after the later of that end and the moment the event was created; an event asked for with
a day outside that bound SHALL NOT be created. When the app asks the host for a day is capability `create-event`.
The event SHALL NOT be finished — and its photos SHALL NOT be deleted for being finished or idle — before its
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

#### Scenario: No choice keeps the end
- **WHEN** a host creates an event that ends on Sunday evening without choosing a day
- **THEN** the event may be finished, and its photos deleted, from Sunday evening on

#### Scenario: A chosen day is bounded
- **WHEN** a host creating an event that ends on 10 June, on 1 June, asks to keep it open until 15 July
- **THEN** the event is not created, and no event of theirs is kept open past 10 July

### Requirement: An event's photos are deleted once it is finished, and after 30 days at the latest

An event SHALL be **finished** once its open-until date has passed and every member still in it is done
(see "A member's share is settled only after their own range has ended"); a guest joining afterwards SHALL make it
unfinished again until they are done too.

An event's photos SHALL be deleted from the server within about a day of whichever comes first: the event
being finished; 3 days after the latest of its open-until date, the last time a device joined, and the moment
its last photo arrived; or every member who joined having left. These SHALL apply only to an event someone
has joined. In any case, the event and its photos SHALL be deleted at the earlier of 30 days after its open-until
date and 60 days after the later of its start and the moment it was created; an event nobody ever joined lives
until then. That latest moment SHALL be fixed at creation and SHALL NOT be extended by
anything afterwards, including a rename, a join or a photo arriving. From deletion on the event SHALL admit no
one, and its invite SHALL lead to no photos. Deleting SHALL remove every photo shared to the event from the
server, except a photo another still-existing event also holds. A member's leave SHALL count toward this even
if it was made offline or while the service was failing, once the service takes it, without the member doing
anything more. A member SHALL count as done only once the service has learned it from their phone: while their
phone cannot tell it, the photos SHALL NOT be deleted on account of that member before the 3-day and latest limits
above, and SHALL be deleted as for any finished event once it has.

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

#### Scenario: A late guest keeps the event alive
- **WHEN** a guest joins two days after the end while another member is still silent
- **THEN** the photos are kept at least 3 days after that join, and the guest receives them

#### Scenario: A leave made offline still counts
- **WHEN** the last member leaves while offline and is online again the next day
- **THEN** the event's photos are deleted within about a day after that, without the member doing
  anything more

#### Scenario: A leave the service failed to take still counts
- **WHEN** the last member leaves while the service is failing, and the service works again the next day
- **THEN** the event's photos are deleted within about a day after that, without the member doing anything more

#### Scenario: A member who cannot say they are done holds deletion back
- **WHEN** after the range ended one member has received every photo, but the service fails each time their phone
  tells it so, while every other member is done
- **THEN** the photos are not deleted on that member's account before the 3-day limit, and are deleted within
  about a day once their phone has told the service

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

