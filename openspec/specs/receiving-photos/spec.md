# receiving-photos Specification

## Purpose

A member who receives expects the other members' event photos to simply appear in their own Photos
library — no gallery to open, nothing to tap. This capability promises that every complete photo another member shares
arrives, at full fidelity, sorted by when it was taken, and that the library is respected — a received photo the member
deletes never comes back, nothing arrives twice, their own photos are never sent back to them, received photos are
never shared back into the event as theirs, and no received photo takes up space twice. How photos travel in the
background is capability `delivery`; what the other members share is capability `photo-sharing`; grouping received
photos into an album is capability `event-album`.
Decision record: changes/archive/2026-06-30-add-photo-download

## Requirements

### Requirement: Other members' photos arrive in the photo library automatically

A receiving member SHALL get every photo the other members of their event share, once it is complete (capability
`photo-sharing`), saved into their phone's photo library without any action. A member joining an event already
under way SHALL receive its existing photos straight away, whether or not the event's start date has passed.
Receiving SHALL work the same under full and under limited photo access (capability `photo-access`).

#### Scenario: Receiving under limited access
- **WHEN** a member who granted limited access receives photos from others
- **THEN** they are saved into the library exactly as under full access

#### Scenario: A co-member's photo appears in the library
- **WHEN** another member of the event shares a photo
- **THEN** it appears in this member's photo library without them doing anything

#### Scenario: Joining a live event brings its history
- **WHEN** a member joins an event that already holds photos from others
- **THEN** those photos start arriving immediately

### Requirement: Received photos sit beside the member's own

Received photos SHALL be saved into the Photos library on iPhone and, on Android, into the camera folder, where
they sit in the gallery's timeline beside the member's own camera photos — or, while the event album is on, into
the album's own folder, which gallery apps show as an album named after the event and whose photos sit in the
same timeline (capability `event-album`). The app SHALL have no gallery of its own.

#### Scenario: On Android, a received photo is in the camera roll
- **WHEN** an Android member with the event album off receives a photo another member took
- **THEN** it appears among the photos in their phone's camera folder, in any gallery app

#### Scenario: On Android with the album on, a received photo is in the event's album
- **WHEN** an Android member with the event album on receives a photo another member took
- **THEN** it appears in the event's album and in the gallery's timeline, in any gallery app, and not in the camera folder

### Requirement: A device never receives its own photos

A device's own photos SHALL never be downloaded back to it.

#### Scenario: Own photos are not received back
- **WHEN** this device's own shared photos are part of the event
- **THEN** none of them is downloaded or saved again on this device

### Requirement: A file the phone cannot open does not hold up the others

A received file the phone's photo library cannot open SHALL NOT hold up the others: it is not saved, every other
photo still arrives, and the member is shown as up to date without it (capability `sync-status`).

#### Scenario: A photo the phone cannot open
- **WHEN** another member shares a file this phone's photo library cannot open, together with an ordinary photo
- **THEN** the ordinary photo appears in the library, the unreadable one does not, and the member is shown as up to date

### Requirement: Received photos arrive in full fidelity

A received photo SHALL be saved as the sender's original: full resolution and original format, its original
capture date (so it sorts where it was taken), and the filename it had on the sender's device with a short
SnapSync mark added before the extension — on Android with a number added when the folder it is saved into
already holds a file of that name. The mark SHALL identify the photo as received through SnapSync and SHALL
reveal no identifier of the sender, their device or the event.

#### Scenario: A received photo sorts by capture time
- **WHEN** a photo taken yesterday is received today
- **THEN** it appears in the library at yesterday's capture time

#### Scenario: The sender's filename is kept
- **WHEN** a photo the sender knew as "IMG_4471.HEIC" is received
- **THEN** it carries a filename of the form "IMG_4471.snapsync-….HEIC" in the receiver's library, never an
  internal name

### Requirement: A moving photo arrives moving

A moving photo SHALL arrive moving, in the receiving phone's own form: on iPhone a received Live Photo, and a
received Android motion photo, SHALL be a working Live Photo; on Android a received Live Photo SHALL be a motion
photo that plays. A moving photo that cannot be made to move on the receiving phone SHALL arrive as its still
photo, at full resolution, exactly once. A video SHALL arrive as a video.

#### Scenario: A Live Photo stays live
- **WHEN** another member shares a Live Photo and an iPhone member receives it
- **THEN** it arrives as a Live Photo that plays

#### Scenario: A Live Photo reaches Android as a motion photo
- **WHEN** an iPhone member shares a Live Photo and an Android member receives it
- **THEN** it arrives as a motion photo that plays in Google Photos, at full resolution, at its capture time and
  location, under the sender's filename with its SnapSync mark

#### Scenario: An Android motion photo reaches iPhone as a Live Photo
- **WHEN** an Android member shares a motion photo and an iPhone member receives it
- **THEN** it arrives as a Live Photo that plays

#### Scenario: A motion photo stays moving between Android phones
- **WHEN** an Android member shares a motion photo and another Android member receives it
- **THEN** it arrives as the same motion photo, unchanged

#### Scenario: A Live Photo reaches Android as its still
- **WHEN** an Android member receives a Live Photo that cannot be made into a motion photo on their phone
- **THEN** it arrives once, as the Live Photo's still photo at full resolution, and no second copy appears later

#### Scenario: A motion photo iPhone does not recognise arrives as its still
- **WHEN** an iPhone member receives a moving photo from Android in a form iPhone cannot make into a Live Photo
- **THEN** it arrives once, as its still photo at full resolution

### Requirement: A copy converted to keep moving loses nothing else

Where making a photo move needs a different format on the receiving phone, the saved copy MAY take that format —
at full resolution, keeping its capture date and location and the sender's filename and mark apart from its
extension — while the photo shared in the event SHALL stay the sender's original, unchanged, for every other
member and for the event's download. Photos received before a phone could keep them moving SHALL stay as they
were saved.

#### Scenario: A HEIC Live Photo is saved on Android as a JPEG
- **WHEN** an Android member receives a Live Photo whose still the sender's iPhone saved as HEIC
- **THEN** their library holds it as a JPEG motion photo named like the sender's photo, with its SnapSync mark
  and a JPEG extension, while every other member and the event's download still get the sender's HEIC

### Requirement: A received photo is saved only whole

A received photo SHALL never be saved partially or broken: it is saved only once all its parts have arrived
intact.

#### Scenario: The connection drops while a photo arrives
- **WHEN** the connection is lost while a photo is being received
- **THEN** no partial or broken photo appears in the library, and the photo is saved once all its parts have arrived

### Requirement: A deleted received photo never comes back

Once a received photo has been saved, the app SHALL NOT download or save it again, even after the member deletes
it from their library, leaves and rejoins, switches events, or the app restarts. A photo shared into two events
this device joins SHALL be saved once.

#### Scenario: Deleting a received photo
- **WHEN** the member deletes a received photo and new photos later arrive
- **THEN** the deleted photo is not received again

#### Scenario: The same photo in two events
- **WHEN** a photo this device already received in one event is also part of another event it joins
- **THEN** it is not saved a second time

### Requirement: A reinstall recognises the received photos still in the library

Deleting the app SHALL NOT make a received photo that is still in the library, carrying its SnapSync mark and
visible to the app, arrive again: joining an event recognises such photos as already received, and nothing is
received before it has.

#### Scenario: A reinstall recognises received photos
- **WHEN** a member with full photo access who received an event's photos deletes and reinstalls the app,
  then joins that event again
- **THEN** the received photos still in their library do not arrive a second time

#### Scenario: A rejoin that cannot reach the event receives nothing twice
- **WHEN** a member with full photo access reinstalls the app and joins the same event again while the event's
  photos cannot be read, and they can be read later
- **THEN** the received photos still in their library do not arrive a second time

### Requirement: A reinstall may receive some photos a second time

Deleting the app does forget the rest — a member who reinstalls and joins an event again MAY receive a second
time a photo they had deleted before the reinstall, a photo received by a version of the app that did not mark
it, a photo the app cannot see because photo access is limited to a selection, or a photo shared into the event
after that join; this SHALL count as an accepted gap.

#### Scenario: A reinstall may receive again
- **WHEN** a member deletes a received photo, then deletes and reinstalls the app and joins that event again
- **THEN** that photo may arrive in their library a second time

#### Scenario: A reinstall under limited access may receive again
- **WHEN** a member whose photo access is limited to a selection reinstalls the app and joins the event again
  without selecting the photos they had received
- **THEN** those photos may arrive in their library a second time

### Requirement: Nothing arrives twice

A crash, the app being killed while a photo is being saved, or two background runs at once SHALL NOT
leave two copies of a received photo in the library. A save that was interrupted before it happened SHALL
still happen later.

#### Scenario: Killed while saving
- **WHEN** the app is killed while a received photo is being saved and later runs again
- **THEN** the library holds that photo exactly once

### Requirement: Received photos are never shared back

A photo this device received SHALL never be uploaded back into the event as the member's own — not after a
crash, a restart, a leave or a switch, and not after a reinstall while it is still in the library, carrying its
SnapSync mark and visible to the app, whether the member rejoins sharing and receiving or sharing only. Only
marks of photos this device received count: a marked photo that reaches the member any other way is judged like
any other photo (capability `photo-sharing`).

#### Scenario: A received photo stays out of the member's contribution
- **WHEN** a received photo lands in the library inside the member's capture range
- **THEN** it is not uploaded, not counted as the member's to share, and no member receives it twice

#### Scenario: A reinstall does not share received photos back
- **WHEN** a member with full photo access deletes and reinstalls the app and joins the same event again
  with a capture range covering photos they had received and still hold
- **THEN** those photos are not shared as theirs, and no other member receives them a second time

#### Scenario: On Android a reinstall never shares the album's photos back
- **WHEN** an Android member whose received photos are in the event's album deletes and reinstalls the app
  and joins the same event again with a capture range covering them
- **THEN** none of the album's photos that carry the SnapSync mark is shared as theirs — kept out as on iPhone,
  not by their folder

#### Scenario: A share-only rejoin does not share received photos back
- **WHEN** a member with full photo access reinstalls the app and rejoins the same event sharing only, with
  a capture range covering photos they had received and still hold
- **THEN** those photos are not shared as theirs

#### Scenario: A received photo shared back by an earlier version is withdrawn
- **WHEN** an earlier version of the app shared a copy of a received photo as the member's own, and the member
  updates the app
- **THEN** that copy leaves what the member shares and is withdrawn from the event; members who already received it
  keep it

### Requirement: A received photo the library stores again stays out

A photo this device received SHALL stay out of what the member shares also when the phone's library comes to
hold it as a new photo — copied or moved by a gallery app, restored from the gallery's recycle bin, or rebuilt
by the phone — for as long as that photo still carries the SnapSync mark of a photo this device received, on
iPhone and Android, under full and under limited access alike.

#### Scenario: A received photo the library stores again is not shared back
- **WHEN** an Android member's gallery app copies a received photo into another album, or the member deletes it
  and restores it from the gallery's recycle bin, so the library holds it as a new photo that still carries its
  SnapSync mark, inside the member's capture range
- **THEN** it is not shared as theirs, and no member receives it a second time

#### Scenario: A duplicated received photo is not shared back on iPhone
- **WHEN** an iPhone member duplicates a received photo in Photos and the duplicate keeps the photo's name with its
  SnapSync mark
- **THEN** the duplicate is not shared as theirs, and no member receives it a second time

### Requirement: Nothing is shared after a join until received photos are recognised

After a member joins, nothing of theirs SHALL be shared until the app has read which photos the event holds and
recognised the received ones among the photos it can see; while that read cannot be made, the app SHALL share
nothing and SHALL try again at its next opportunity. A received photo that becomes visible to the app later —
added to a selection under limited access — SHALL be recognised the same way before it can be shared.

#### Scenario: A received photo from before the event is recognised after a reinstall
- **WHEN** another member shared photos from the day before the event's start, this member received them, and
  then reinstalls the app and rejoins with a range that also starts the day before
- **THEN** those received photos are not shared as theirs, and no other member receives them a second time

#### Scenario: A received photo from before the event added to a limited selection is not shared back
- **WHEN** a member whose photo access is limited to a selection reinstalls the app, rejoins, and later adds to
  their selection a received photo dated before the event's start that carries the SnapSync mark
- **THEN** it is not shared as theirs, whatever its date

#### Scenario: A rejoin that cannot reach the event shares nothing yet
- **WHEN** a member reinstalls the app and joins the same event again while the event's photos cannot be read
- **THEN** none of their photos is shared until the event's photos have been read, and once they have, the
  received photos they still hold are not shared as theirs

#### Scenario: Received photos added to a limited selection are not shared back
- **WHEN** a member whose photo access is limited to a selection reinstalls the app, joins the same event
  again, and later adds to their selection photos they had received that still carry the SnapSync mark
- **THEN** those photos are not shared as theirs, and no other member receives them a second time

### Requirement: A reinstall may share some received photos back

After a reinstall, two kinds of received photo are forgotten and a member MAY share them as their own when they
lie inside their capture range, and the other members MAY then receive them a second time; these SHALL count as
accepted gaps: a photo received by a version of the app that did not mark it, and a photo received in a
different event than the one the member joins.

#### Scenario: A reinstall may share received photos back
- **WHEN** a member reinstalls and rejoins with a capture range covering a photo received by a version of
  the app that did not mark it
- **THEN** that photo may be shared as theirs, and the other members may receive it a second time

#### Scenario: A reinstall may share photos received in another event
- **WHEN** a member reinstalls the app and joins a different event whose capture range covers photos they had
  received in an earlier event and still hold
- **THEN** those photos may be shared as theirs into the event they joined

### Requirement: A copy that lost its mark may be shared as the member's own

A copy of a received photo whose filename no longer carries the SnapSync mark — renamed, or rebuilt by an edit
or an export that drops the name — MAY likewise be shared as the member's own; this SHALL count as an accepted
gap, since nothing identifies it any more.

#### Scenario: A copy that lost its mark may be shared back
- **WHEN** a member renames a received photo's copy so its name no longer carries the SnapSync mark, inside their
  capture range
- **THEN** that copy may be shared as theirs, and the other members may receive it a second time

### Requirement: Received photos do not take up space twice

A received photo SHALL occupy space once: the temporary copy the app downloads SHALL be handed over to or
removed from the device once the photo is saved, and when the member leaves or switches events.

#### Scenario: Space is released after saving
- **WHEN** a received photo has been saved into the library
- **THEN** no second copy of it remains in the app's storage
