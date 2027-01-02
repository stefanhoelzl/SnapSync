# event-site Specification

## Purpose
Serves the web visitor: anyone who opens an event's invite link where SnapSync is not installed — on
Android, on a computer, or on an iPhone without the app. Whether or not the visitor ever installs SnapSync,
the photos the members shared are theirs to keep, so the link opens a page that names the event and lets them save
all of its photos in one download, with no app and no account, alongside a way to get SnapSync. How an
invite link reaches the app where it is installed, and what to do after installing, is capability `invite-link`;
what this page may reveal or record is capability `privacy-security`.
Decision record: changes/archive/2026-07-21-web-event-download

## Requirements

### Requirement: An invite link without the app opens the event's page

Opening an event's invite link, in either form (capability `invite-link`), in a browser where SnapSync does not
claim it SHALL show a page naming the event and how many photos are ready to download. The page SHALL work in
any modern browser on any platform, with no install, no account and no sign-in.

#### Scenario: A guest on Android opens the invite
- **WHEN** a guest opens a valid invite link on an Android phone
- **THEN** a page shows the event's name, its dates, how many members it has, and the number of photos available

#### Scenario: A guest on a computer opens the invite
- **WHEN** a guest opens a valid invite link in a desktop browser
- **THEN** the same event page is shown

#### Scenario: Both forms open the same page
- **WHEN** a visitor opens an event's invite of the fragment form, and another opens the same event's invite of the path form
- **THEN** both see the same page for that event

### Requirement: The event page shows the event's dates, members and progress

The event page SHALL show:
- the event's dates as the host chose them, in the host's own calendar, wherever the visitor is (in Coordinated
  Universal Time for an event created before events kept their host's calendar);
- whether the event has not started yet, is happening now, or has ended;
- how many members it has;
- once it has ended, how many of them have finished sharing their photos, and the date until which its photos
  stay available at the latest (capability `event-lifetime`).

#### Scenario: The dates are the host's
- **WHEN** a host in Berlin creates an event from Saturday 4 October to Sunday 5 October, and a visitor in New York opens its invite
- **THEN** the page shows Saturday 4 October to Sunday 5 October

#### Scenario: An event that has not started
- **WHEN** a visitor opens the invite of an event whose start is still ahead
- **THEN** the page says when the event starts

#### Scenario: An ended event still settling
- **WHEN** a visitor opens the invite of an event that has ended, where 4 of its 6 members have finished sharing
- **THEN** the page says the event has ended, that 4 of 6 members have finished sharing, and until when the photos stay available

### Requirement: The event page names the event without scripts

The event's name, dates, status and members SHALL be shown even when the browser runs no script. An encrypted
event's name, which SnapSync's service cannot read (capability `invite-link`), SHALL be shown without a script
only as the name its invite carries for previews, and not at all when the invite carries none.

#### Scenario: A browser without scripts
- **WHEN** a visitor opens a valid invite of the path form in a browser that runs no script
- **THEN** the page still names the event and shows its dates, status and members

#### Scenario: An encrypted event without scripts and without a preview name
- **WHEN** a visitor opens an encrypted event's whole invite that carries no preview name, in a browser that runs no
  script
- **THEN** the page shows the event's dates, status and members, and names no event

### Requirement: The members' name for an encrypted event replaces its preview name

Once the whole invite has opened an encrypted event in the browser, the page SHALL show the name the members
gave the event in its place, even where the invite's preview name is missing, stale or altered.

#### Scenario: The members' name replaces a stale preview name
- **WHEN** an encrypted event "Ana's 3oth" was renamed to "Ana's 30th", and a visitor opens an invite shared before the
  rename, whole, in a browser that runs scripts
- **THEN** the page names the event "Ana's 30th"

### Requirement: A shared invite previews its event

When an invite of the path form is shared in a messenger or anywhere else that shows a link preview, the preview
SHALL name the event and SHALL show its dates and how many members it has, or once it has ended, how many have
finished sharing. A preview SHALL NEVER show any of the event's photos. An invite of the fragment form SHALL
preview as SnapSync's event page, naming no event.

#### Scenario: Sharing an invite in a chat
- **WHEN** a member pastes an event's path-form invite into a messenger
- **THEN** the link preview shows the event's name, its dates and how many members it has

#### Scenario: A preview shows no photo
- **WHEN** an invite of an event full of photos is previewed
- **THEN** the preview's image is SnapSync's icon, not a photo from the event

### Requirement: An encrypted event previews under its preview name

An encrypted event's preview SHALL name the event as its invite's preview name (capability `invite-link`), and
SHALL name no event when the invite carries none.

#### Scenario: Sharing an encrypted event's invite in a chat
- **WHEN** a member of the encrypted event "Ana's 30th" shares its invite into a messenger
- **THEN** the link preview shows "Ana's 30th", its dates and how many members it has

### Requirement: An invite that leads nowhere previews as invalid or expired

The preview of an invite whose event never existed, or whose photos were deleted because it finished or reached
the end of its lifetime, SHALL say the link is invalid or expired and SHALL NOT name any event, whatever name
the invite carries.

#### Scenario: An expired invite's preview
- **WHEN** the path-form invite of a finished event whose photos were deleted is pasted into a messenger
- **THEN** the preview says the link is invalid or expired, and names no event

#### Scenario: An expired encrypted invite's preview names nothing
- **WHEN** the invite of a deleted encrypted event, carrying its name for previews, is pasted into a messenger
- **THEN** the preview says the link is invalid or expired, and names no event

### Requirement: The page always offers the download and both stores
The event page SHALL always offer a control to download all of the event's photos as one zip file, a link to
get SnapSync from the App Store and a link to get it from Google Play, the two store links side by side,
whatever device or browser the visitor uses.

#### Scenario: Both actions are offered
- **WHEN** the event page is shown for an event with photos
- **THEN** it offers "download all photos (zip)" and "Get SnapSync"

#### Scenario: Both stores are offered
- **WHEN** a visitor opens an event's page on any device
- **THEN** the page offers SnapSync on both the App Store and Google Play

#### Scenario: Both stores are offered for an invalid link too
- **WHEN** a visitor opens an invalid or expired invite link
- **THEN** the page says the link is invalid or expired and still offers SnapSync on both the App Store and Google Play

### Requirement: The zip holds every photo the members have shared

The downloaded zip SHALL contain every photo and video the event's members have shared that has finished
arriving in the event — including those shared by members who have since left — each as its original file, under
its original name, with same-named files kept apart by renaming rather than one replacing another. The zip SHALL
be named after the event. Which photos are in the event, and when a photo is withdrawn from it, is capability
`photo-sharing`.

#### Scenario: A full download
- **WHEN** a visitor downloads an event whose members have shared 40 photos and videos, none of them Live
  Photos
- **THEN** the zip holds 40 files, each under its original file name, and is named after the event

#### Scenario: Two photos with the same name
- **WHEN** two members' photos carry the same original file name
- **THEN** both are in the zip, one of them under a distinguishing name

### Requirement: A Live Photo stays a pair in the zip

A Live Photo SHALL be saved as its still image and, beside it, its motion video, the two under the same name
apart from their extensions, so the pair stays together when opened again; a renamed Live Photo SHALL keep its
two files under the same new name.

#### Scenario: A Live Photo
- **WHEN** the event holds a Live Photo whose still is "IMG_4471.HEIC"
- **THEN** the zip holds "IMG_4471.HEIC" and its motion video "IMG_4471.MOV"

#### Scenario: Two Live Photos with the same name
- **WHEN** two members' Live Photos carry the same original file name
- **THEN** both pairs are in the zip, and the renamed pair's still and video share their new name

### Requirement: The download shows its progress and can be retried
The zip SHALL be prepared in the visitor's browser. While it is being prepared the download control SHALL
be disabled and the page SHALL show how far it has got; the zip SHALL then be saved like any browser
download. If the download fails, the page SHALL say so and the visitor SHALL be able to try again. An event
too large for the browser's memory SHALL fail with a message saying a very large event may exceed it.

#### Scenario: Progress while downloading
- **WHEN** a visitor starts the download
- **THEN** the control is disabled and the page shows progress through the photos until the zip is saved

#### Scenario: A failed download
- **WHEN** the connection drops partway through a download
- **THEN** the page says the download failed and the download control is available again

### Requirement: Getting the app does not interrupt a download
Following either store's "Get SnapSync" link while a download is in progress SHALL NOT cancel or restart
the download.

#### Scenario: The visitor taps Get SnapSync mid-download
- **WHEN** a visitor follows "Get SnapSync" while the zip is being prepared
- **THEN** the App Store opens separately and the download continues

#### Scenario: The visitor follows Google Play mid-download
- **WHEN** a visitor follows the Google Play link while the zip is being prepared
- **THEN** Google Play opens separately and the download continues

### Requirement: An invalid or expired link says so
The page SHALL say the link is invalid or expired when the link is malformed or its event no longer
exists — including an event whose photos were deleted because it finished or reached the end of its
lifetime (capability `event-lifetime`). It SHALL then suggest asking the host for a fresh link, still
offer "Get SnapSync", and offer no download.

#### Scenario: A truncated link
- **WHEN** a visitor opens an invite link whose event part is cut off or corrupted
- **THEN** the page says the link is invalid or expired and offers no download

#### Scenario: An event that has been deleted
- **WHEN** a visitor opens the invite link of an event that has been deleted
- **THEN** the page says the link is invalid or expired and offers no download

#### Scenario: A finished event
- **WHEN** a visitor opens the invite link of an event whose members all received its photos and whose
  photos were then deleted, before the latest date its photos could have stayed available
- **THEN** the page says the link is invalid or expired and offers no download

### Requirement: An empty or unreachable event is explained
When the event exists but no photos have been shared to it yet, the page SHALL say so and offer no
download. When the event cannot be loaded because of a network or service problem, the page SHALL ask the
visitor to check their connection and reload, and SHALL NOT claim the link is invalid.

#### Scenario: No photos yet
- **WHEN** a visitor opens the invite link of an event no one has shared a photo to yet
- **THEN** the page says no photos have been shared yet and offers no download

#### Scenario: Offline visitor
- **WHEN** a visitor opens a valid invite link and the event cannot be loaded because the connection fails
- **THEN** the page asks them to check their connection and reload, and does not call the link invalid

### Requirement: An encrypted event's photos open only with the whole invite

An encrypted event's page opened with its whole invite SHALL offer the event's photos exactly as a plain event's
page does, opened in the visitor's browser (capability `invite-link`), each under the name it had on its
sender's phone, also opened in the browser, and the zip SHALL be named after the name the members gave the
event. A photo whose name does not open with the invite's key SHALL be left out of the zip, a Live Photo's still
and video together.

#### Scenario: The whole invite downloads the photos
- **WHEN** a visitor opens an encrypted event's whole invite in a browser and downloads its photos
- **THEN** the zip holds every shared photo, each one viewable as it was taken and under its original file name, and
  is named after the event

#### Scenario: A photo whose name does not open is left out
- **WHEN** a visitor downloads an encrypted event's photos with its whole invite, and one Live Photo's name does not
  open with the invite's key
- **THEN** the zip holds every other photo, and neither the still nor the video of that Live Photo

### Requirement: Without its key, an invite opens no photos on the page

An encrypted event's page opened without the key, or with another, SHALL still show the event's dates, status
and members, SHALL name the event only as its invite's preview name, if it carries one, SHALL say that only the
whole invite opens its photos, SHALL still offer "Get SnapSync", and SHALL offer no download.

#### Scenario: An invite without its key
- **WHEN** a visitor opens an encrypted event's invite whose key was cut off
- **THEN** the page names the event as the invite's preview name, shows its dates, status and members, says the whole
  invite is needed for the photos, and offers no download

#### Scenario: An invite without its key or a preview name
- **WHEN** a visitor opens an encrypted event's invite that carries neither its key nor a preview name
- **THEN** the page shows its dates, status and members, names no event, says the whole invite is needed for the
  photos, and offers no download
