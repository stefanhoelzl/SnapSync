# mobile-data Specification

## Purpose

Serves a member on a limited or expensive data plan: it promises that, when they choose so once for their
phone, their event photos are sent and received only over an unrestricted Wi-Fi network while the rest of
SnapSync keeps working on any network, and that photos held back are never lost — they travel, in the
background, as soon as such a Wi-Fi is available.

Decision record: changes/archive/2026-10-07-mobile-data-per-device

## Requirements

### Requirement: The member chooses for the device whether photos may use mobile data

The device SHALL carry one choice whether photos may be sent and received over mobile data, and it SHALL govern
the photo transfers of whichever event the device is in. The choice SHALL be on — photos may use mobile data —
unless the member turns it off, so a member who never touches it shares and receives exactly as without the
choice. The choice SHALL apply the same way to sharing and to receiving.

#### Scenario: Untouched, photos use any network
- **WHEN** a member joins without ever changing the mobile-data choice and takes a photo while on mobile data
- **THEN** the photo is shared over mobile data, as it would be without the choice

### Requirement: The mobile-data choice is made in the menu and kept

The mobile-data choice SHALL be made in the app menu (capability `app-experience`), with or without an event,
and SHALL apply as soon as it is switched, without a Save; it SHALL work offline. It SHALL keep its value when
the member leaves an event, joins another and when the app is updated; a new installation of the app SHALL start
with it on.

#### Scenario: The choice carries to the next event
- **WHEN** a member who turned mobile data off leaves an event and later joins another
- **THEN** the new event's photos travel only on Wi-Fi, without the member choosing again

#### Scenario: Chosen before joining
- **WHEN** someone with no event turns mobile data off in the menu, then joins an event while on mobile data
- **THEN** the join completes, and no photo of that event is transferred until the phone joins an unrestricted Wi-Fi

### Requirement: A mobile-data choice that cannot be saved or read spends no data

If the mobile-data choice cannot be saved, the switch SHALL return to the choice still in effect and say that
the change could not be saved, and no transfer SHALL follow the change. If the phone cannot read the choice, it
SHALL be treated as off: the menu SHALL show it off, and every photo SHALL wait for an unrestricted Wi-Fi, so a
doubt never spends the member's mobile data.

#### Scenario: A change that cannot be saved
- **WHEN** the member flips the mobile-data switch and the change cannot be saved
- **THEN** the switch returns to the choice in effect, the menu says the change could not be saved, and transfers keep the rule they had

#### Scenario: A choice the phone cannot read
- **WHEN** the phone cannot read the member's mobile-data choice
- **THEN** the menu shows mobile data off, and photos are sent and received only over an unrestricted Wi-Fi

### Requirement: With mobile data off, photos wait for an unrestricted Wi-Fi

With the choice off, the member's photos SHALL NOT be uploaded or downloaded over mobile data, over another
phone's personal hotspot or any other network the phone treats as costly, or while the phone's Low Data Mode
(iPhone, on the network in use) or Data Saver (Android, on every network, Wi-Fi included) is in force. Data
Saver SHALL NOT hold photos back when the member allowed SnapSync unrestricted data in it. Mobile data SHALL
count as such even while the carrier does not charge for it.

#### Scenario: On mobile data nothing is transferred
- **WHEN** a member with mobile data off takes an in-range photo while on mobile data, and another member shares a photo meanwhile
- **THEN** neither photo is transferred until the phone joins an unrestricted Wi-Fi

#### Scenario: A hotspot counts as mobile data
- **WHEN** a member with mobile data off is connected to another phone's personal hotspot
- **THEN** no photo is uploaded or downloaded over it

#### Scenario: Low Data Mode counts as mobile data
- **WHEN** a member with mobile data off is on a Wi-Fi network for which the phone's Low Data Mode or Data Saver is on
- **THEN** no photo is uploaded or downloaded over it

#### Scenario: SnapSync allowed unrestricted data
- **WHEN** an Android member with mobile data off has Data Saver on but allowed SnapSync unrestricted data, and is on an ordinary Wi-Fi
- **THEN** their photos are uploaded and downloaded over that Wi-Fi

#### Scenario: Mobile data the carrier does not charge for
- **WHEN** an Android member with mobile data off is on mobile data the carrier currently does not charge for, such as an unlimited allowance in a particular area
- **THEN** no photo is uploaded or downloaded over it

### Requirement: Photos held back travel once an unrestricted Wi-Fi is there

Photos held back while mobile data is off SHALL wait and SHALL be sent and received, in the background and
without the member opening the app, as soon as the phone is on a network none of these apply to; after the
member switches Data Saver off they SHALL travel in the background too, though not necessarily at once. A
transfer already under way when the member switches Data Saver on MAY still finish. Waiting SHALL never lose a
photo or bring one twice; it only delays it.

#### Scenario: Data Saver holds photos on an ordinary Wi-Fi
- **WHEN** an Android member with mobile data off switches Data Saver on while on their home Wi-Fi, with photos to share and to receive
- **THEN** no photo is uploaded or downloaded until Data Saver is off, and once it is the photos travel without the app being opened

#### Scenario: Reaching Wi-Fi sends what waited
- **WHEN** a member with mobile data off reaches an unrestricted Wi-Fi with photos waiting in both directions, and does not open the app
- **THEN** the waiting photos are uploaded and the waiting received photos arrive in their library

### Requirement: Waiting for Wi-Fi does not extend the event

The mobile-data choice SHALL NOT extend the event: a photo still waiting when the event's photos are deleted
(capability `event-lifetime`) is not shared to it.

#### Scenario: A photo still waiting at the deletion
- **WHEN** a photo of a member with mobile data off still waits for an unrestricted Wi-Fi when the event's photos are deleted
- **THEN** the photo is not shared to the event

### Requirement: Everything but photo transfers keeps working on any network
The mobile-data choice SHALL govern only the transfer of photos. Joining, leaving, renaming the event,
saving settings, the counts and status on the joined screen, telling the event which photos the member
shares, being woken for new photos, and sending a diagnostic report SHALL keep working on mobile data with
the choice off.

#### Scenario: Joining on mobile data
- **WHEN** a member on mobile data joins an event with the choice turned off
- **THEN** the join completes and the joined screen shows the event and its counts

#### Scenario: Renaming on mobile data
- **WHEN** a member with mobile data off renames the event while on mobile data
- **THEN** the rename succeeds for every member

### Requirement: A change applies to transfers that start afterwards
Changing the choice SHALL govern every photo transfer that starts after the change. A transfer
already under way SHALL keep the rule it started with: after turning mobile data off, a transfer already
under way MAY still finish over mobile data; after turning it on, a photo already waiting for Wi-Fi MAY
keep waiting for it, while every other photo uses mobile data at once. No transfer SHALL be cancelled or
lost because of a change.

#### Scenario: Turning mobile data on sends the rest at once
- **WHEN** a member with mobile data off and many photos waiting turns the choice on while on mobile data
- **THEN** photos start uploading and arriving over mobile data without waiting for Wi-Fi, apart from the few already handed over to wait

#### Scenario: Turning mobile data off stops new transfers
- **WHEN** a member turns the choice off while on mobile data
- **THEN** no photo transfer starts over mobile data from then on
