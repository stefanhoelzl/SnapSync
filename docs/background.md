# Background execution: each wake's own work, then the wake's work

What each entry point takes is `docs/ports.md`, "The entry table"; the iOS processes are `docs/ios.md`.

How the app process spends an OS wake. The user-visible promises this serves are in
`openspec/specs/delivery` and `receiving-photos`. The code of record is `entrypoints/AppEntryPoints.kt` (one entry
point per trigger, and the shared `WakeWork`), `entrypoints/ReceivingEntryPoints.kt` (`ImportReceived`) and
`entrypoints/UploadEntryPoints.kt` (the upload's sequences) over the runtime in `scheduling/` (`docs/patterns.md`).
Decision record: `changes/archive/2026-09-25-own-work-per-wake`.

## Own work per wake

**Own work per wake.** Every wake — an entry point — runs only the work its event is about, and then the **wake's
work** (`WakeWork.full`). A shared prelude (`Prelude`: membership re-read, attestation refresh) comes before the first
of them that needs it; a selection change runs none:

| wake (entry point) | own work | wake's work | heartbeat re-arm |
|---|---|---|---|
| silent push (`OnSilentPush`; active event only, `PushTailLookup`) | union read, plan, download enqueue | full, detached | the cadence rule |
| download-session relaunch (`OnDownloadSessionEvents`) | stage the delivered files (the drain, then the stagings recorded) | full, detached | the cadence rule |
| upload-session relaunch (`OnUploadSessionEvents`; iOS 18–26.0) | the delegate records terminals (the drain) | full, detached | the cadence rule |
| heartbeat (`OnScheduledWake`; on iOS the `BGTask` `app.snapsync.upload.heartbeat`, or `app.snapsync.heartbeat.idle` when idle) | none: the wake *is* the wake's work | full | the cadence rule |
| limited-grant selection change (`OnSelectionChanged`) | the received-photo recognition (`Recognition`), the status total (`CountOwnPhotos`), snapshot-fed walk → manifest (`WalkAndPublish`) | full | the cadence rule |
| foreground (`OnForeground`) | download reconcile, stored-upload settle (`SettleStoredUploads`), upload-staging sweep (`StagingSweep`), staged-byte reclaim, status and membership refresh (`ForegroundWork`) | full | the cadence rule |
| a reopened invite gave back a lost event key (`OnKeyRestoreRequested`) | the key kept and the member answered, then the foreground's own work | full | the cadence rule |
| the member retried an unreadable membership (`OnMembershipReadRetried`) | the membership and the key re-read, then the foreground's own work | full | the cadence rule |
| mobile data switched on (`OnMobileDataChanged`) | the choice saved | full, only when it is on and saved | the cadence rule |
| the network's return, in the foreground (`OnNetworkReturned`) | the foreground's own work, unchanged | full | the cadence rule |
| membership transition's arm (`UploaderArm.apply` on `ARM`, labelled `OnArm`) | none (detached) | full | the cadence rule |
| upload completion (`OnUploadFinished`; admission `ADMIT` only) | the terminal write | `TopUp` only, detached | never |
| download staged in a running process (`OnDownloadStaged`) | record the staging | `ImportReceived`, then the delivery facts (`ReceivedPositionReport`), detached | never |

## The wake's work

**The wake's work** (`WakeWork.full`) runs two single-flight sequences (`Sequence`, `docs/patterns.md`) **at the same
time**, then the end of the wake once both have ended; neither's failure stops the other, and an import stalled in the
library holds no upload back: `ImportReceived` (import staged downloads — it **yields to a join**, so an import
stalled on a photo-library transaction never holds a new request back; the stalled import runs on, claimed,
`outliving` its pass), and `UploadOwn` (`ReturnLostUploads` — the requested rows whose transfer is gone need a job
again: one that failed before its row was recorded (`EarlyEnds`), and, where the transfers end with the app's process
(Android), one the session no longer holds (`LostTransfers`; SNAPSYNC-82) — then `TopUp` — create jobs for the known
`DISCOVERED` rows the policy admits now, until the platform refuses — then `WalkAndPublish`, the walk → manifest
publish, unless there is no access, then a top-up again when the walk recorded rows). Under a partial grant the walk
reads the in-memory selection snapshot, and the top-up resolves from it (both withheld while it is unread). A
selection change walks it as its own work already; the wake walks it again because that one attempt can fail — while
`downloads.db` cannot be read nothing is admitted — and no later event would name the photo again. A request while a
pass runs **joins** it: the sequence makes exactly one more pass, however many joined, and each joiner awaits it; a
joiner whose time is up withdraws without cancelling a pass others wait for. Whatever the passes ended as, `ensure`
steps re-arm the heartbeat (a cut pass counts as work left) and record the memory footprint before the run answers.
Own work runs **outside** the sequences, so no wake waits behind another wake's walk. The download reconcile never
imports; `ImportReceived` is the only drain, plus the once-per-process interrupted-import sweep at host assembly (same
per-asset claims).

## The heartbeat

**The heartbeat** is requested through data's `WakeArming` over the `Wake` port: a one-shot wake at a **cadence** —
**busy**, no sooner than 60 s, or **idle**, no sooner than an hour (`HeartbeatCadence.trigger`, domain) — needing the
network, re-requested each time; a request at one cadence replaces a pending one at the other. **The cadence rule**
(the domain's `CadenceFacts.cadence`, applied by the use case `RearmHeartbeat` in `WakeWork`'s `ensure("re-arm")` at
the end of every wake's work) keeps one pending **for as long as the device is joined**: busy while work remains
(uploads a wake left, or staged downloads not yet imported) or while a full-grant sharer notices its own new photos only
by looking — no library-change wake standing and the OS uploader not confirmed registered — until the event's end;
idle for every other joined device (receive-only, uploads held back, a partial grant, caught up with a library wake,
and everyone after the end); none once not joined. The use case reads its facts fresh: the membership and its
direction, the event's phase, the grant (`GrantRead`), the OS uploader's standing (`OsUploader`) and the mobile-data
choice. Decision record: `changes/timely-background-receiving` (D1–D3).

## The library watch

**The library watch** is the arming's other wake: `watchLibrary` requests a one-shot `WakeId.LibraryChanged`,
delivered within 60 s of a change to the photo library, and answers whether one now stands. `WatchLibrary` asks for it
as every wake's work begins, **before** the walk reads the library, for a member who shares and gives photo access:
the request tells only of changes made after it, so one asked for at the wake's end missed a photo taken while the
wake still imported or finished (measured on the API 36 emulator, 2027-01-01). The photos a wake imports are changes
too, and may cost one more wake, which imports nothing and so ends it. Where one stands (Android), a caught-up sharer
idles. iOS answers it `Unsupported` — its library-change wake is the upload extension, which counts only once the OS
confirms it registered. A disarm cancels both wakes. Decision record: `changes/archive/2026-09-29-android-sharing`
(D5).

## In-process requests hold time too

**In-process requests hold time too.** Work started from inside the process — a transition's arm, an upload
completion's top-up, a staged download's import, a restored event key — is `detached`: it runs in the runtime's
scope under its own background-time hold, labelled with the trigger that started it, as a wake does. Free on iOS,
where background time is per app; on Android it is what keeps a worker's top-up from being frozen mid-pass.

## Handlers and time

**Handlers and time.** An OS completion handler crosses as a `Completion`, delivered with its event, and the run that
event starts answers it exactly once — nothing stores one in a field. A `Background` delivery's run (a push, a
relaunch, a foreground) holds the process's background time, the `BackgroundTime` port (`beginBackgroundTask` in
`:adapter:ios:app-only`), begun **on the delivering thread, before the callback returns** — the OS may suspend the
process the moment it does. A push is answered after its own work, and a `URLSession` relaunch after its drain report
(and, for downloads, once the stagings it caused are recorded — its adapter's `Completion` puts the call on the main
thread UIKit requires); the wake's work then runs detached under its own hold. A `BGTask` is a `Granted` delivery:
its run holds no time of its own, and `setTaskCompleted` waits until the wake's work ends. **No clock of ours**:
there is no receipt deadline, no manifest timeout and no `backgroundTimeRemaining` read. "Time is up" is only the
`BGTask`'s `expirationHandler` (the wake adapter expires the `Running` the delivery answered; nothing in Swift answers
it) or the background task's expiration handler (the hold expires the run it was begun for); a refused hold reports
as an immediate expiry. On expiry the run is **cancelled**: no new step starts, a sequence's pass is cancelled once
every waiter has gone, and the completion is answered once the cancellation has unwound — or after
`EXPIRY_GRACE` (2 s, measured on the SE2: see its KDoc) regardless, and the hold ended with it. Work that must
happen together is one non-cancellable step: a top-up checks cancellation between creations, and a job the platform
created is recorded `REQUESTED` before the pass can end; a cancelled walk records and publishes nothing; a
photo-library import runs on, `outliving` its pass. A cut pass counts as `WORK_LEFT` for the re-arm. The only
timeout left is the HTTP client's per-request one, which bounds a request and ends no wake.

## Cheaper work in `darwinbg`

**Cheaper work in `darwinbg`.** Background wakes run CPU-clamped (~9× after the first second, measured on an
SE2), so:
- **Walk memo** (app process only): the full-grant walk is reused while `PHPhotoLibrary.currentChangeToken` and the
  walk's bounds are unchanged (~2 ms against a 1.3–2.0 s walk). It reproduces a fresh walk exactly, so it stays
  authoritative for deletion. It lives in memory only, stores only completed full-grant walks, and reads the token
  before the walk.
- A walk's resources are handed, once, to the top-up that follows it (`RecentWalk`), so a row it just read is not
  looked up again.
- Download planning is batched: one transaction plans a whole union read (`ReceivingPlans.plan`).
- Limited-grant selection changes queued behind a running enumeration are folded into one enumeration. Both
  the change and the baseline path drop a snapshot built under a grant that has since become full.
- The denylisted-album lookup is asked only under a full grant (it can only answer the empty set otherwise).
- The status counts are read only while a screen follows them and the app is in front (`AppForeground.whileInFront`):
  away, a commit reads nothing, and each return reads afresh.
- The network is watched only while foregrounded: data's `NetworkSightings` follows `AppForeground` and collects the
  `NetworkMonitor` port's cold flow — through `NetworkReadings`, and the platform's monitor behind it — while the app is
  in front; away, it says `NotWatched`. Where the app is decides it, so no start and stop can run out of order. One
  watch follows it for the life of the process, scheduling's `SettledWatch` (latest-wins); when a reading is told is
  the domain's `NetworkNotice` (a missing network after its grace, its return at once), and what is told is data's
  `NetworkStatus` (`Online` at once when not watched).
  Presentation reads it as the query `NetworkStatusQuery`: the access to show and `returned`, the moment a shown
  notice clears, which `OnNetworkReturned` follows (capability `sync-status`; decision record
  `changes/tell-when-offline`, D1–D2). `Online` carries whether the network is restricted (mobile data, a hotspot,
  Low Data Mode / Data Saver), which the status line reads for "Waiting for Wi-Fi…" (capability `mobile-data`).
- **A photo transfer carries the device's network rule** (capability `mobile-data`; decision records
  `changes/archive/2026-10-04-mobile-data-for-photos` and `changes/archive/2026-10-07-mobile-data-per-device`):
  `TransferNetwork`, read from the device's choice (`MobileDataStore`, one key in the shared `Preferences` both iOS
  processes read — an unreadable one holds to Wi-Fi) the moment a transfer is CREATED and handed over on
  `UploadTarget.network` / `Download.start` — so a change of the choice governs only later transfers, with no state of
  its own. Whoever owns "when may this run" honours it: iOS's request flags (`applyTransferNetwork`, one builder for
  both upload tiers and the download), `DownloadManager`'s metered flag, and on Android's in-process uploader the
  adapter's own wait — resumed after a process death by the busy heartbeat, whose `WakeNetwork` is `UNRESTRICTED`
  while photos are kept off mobile data. Every other request — the device API over `HttpTransport` — ignores it.

## On Android

**On Android** there is one process and one uploader. The `Wake`, `BackgroundTime` and `TransferSession` adapters
(`:adapter:android`'s `work/`) are WorkManager's, but for the library watch:
- **a wake** is the heartbeat's unique one-time WorkManager work (its delay and network constraint), or the library
  watch's own JobScheduler job: content-URI triggers on MediaStore's image and video collections, run by
  `WakeJobService`. The watch is not WorkManager's because WorkManager reads a swipe from the recent apps as a
  force-stop at the next start, and cancels the very job that woke the app (`AndroidWake`'s KDoc). A re-request
  replaces a pending wake, except from inside that wake's own run, where it appends: WorkManager's `APPEND_OR_REPLACE`,
  or the job's other id of two, since rescheduling a running job's id stops it. Worker and job are entry ports on the
  `Application.onCreate` composition and build no screen; their stop (`onStopped`, `onStopJob`) expires the wake's
  run. A reboot drops the watch (a content-URI job cannot persist) until the heartbeat's next run re-arms it.
- **a background-time hold** is an expedited work that runs until the hold ends; its stop is the hold's expiry. It is
  what keeps a process the member just left, or one a worker started, from being frozen mid-unit.
- **an upload** is an in-process PUT streamed from MediaStore (it `takesResources`: no staged copy), one at a time
  (parallel streams only divide a thin uplink), each end reported inline. They end with the process
  (`endsWithTheProcess`), so the core holds background time while any is live (`TransferHold`); its expiry cancels
  them (`OnUploadTimeUp`), each reported failed, to restart on a later run. A small journal names every job not yet
  reported, and a process that died with jobs in it has them reported failed when the next one listens — so a row
  never waits on a transfer that no longer exists. A connection per transfer: a streamed body is sent once, and a
  pooled connection the server closed would fail it outright.

A force-stop cancels every job, WorkManager's and the watch's, until the next opening, when the foreground's wake
re-requests them; before the first unlock the app (not direct-boot aware) never runs. Doze and App Standby defer work
to maintenance windows.

## Push registration is change-driven

**Push registration is change-driven.** The app asks the push service for the token at every launch (as the graph
is composed, from `onLaunch`) and in `OnForeground` at every foreground entry, and the OS answers every time.
`OnPushToken` keeps the delivered token (`PushTokens`) and runs `RegisterPush`, which publishes only a registration —
(kind, env, deviceId, token) — that differs from the last one the backend accepted (`PushRegistrationRecord`), and
records it only once accepted, so a failed publish is re-sent at the next delivery. A join (`AfterJoin`) and every new
device credential (`OnCredentialChanged`, followed from `AttestationStatus.tokenChanged` on every cold start,
background included) publish whatever the record holds. Host assembly is foreground-only.

## Device-token copies

**Device-token copies.** Each process may serve the device token from memory. Its own writes drop the copy. The app
re-reads the Keychain at every attestation decision (every wake), the extension at every `process()`, and both after a
`401`. A `401` on a metadata call is recovered IN the call: the app's authenticated backend waits for the
re-attestation and retries once, so the call's caller is answered by the retry (this costs the wake a challenge, an
Apple attestation or a local assertion, and a mint — only when the backend has actually rejected the token). The
extension drops the rejected token and defers to the app's next wake. A retry's request is built through
`UploadRequests.retry`, which reads the store of record.

## The upload extension has no cooperative stop

**The upload extension has no cooperative stop.** Measured (SE2, iOS 26.6): its only end is assetsd's 60.0 s
timer (SIGKILL), `notifyTermination` follows only normal returns, `performExpiringActivity` never fires, and its
memory limit is 32 MB (an overrun is a jetsam kill loop). A `process()` measured 0.6–1.4 s, and every unit is a
safe retry. It walks afresh every call and holds no memo.
