# What the app holds and does

The device's credential, the membership, receiving and the event album: what each is, and which layer owns which part of
it. The layers themselves are `docs/architecture.md`, how to write code in them is `docs/patterns.md`, and the api these
concepts talk to is `docs/backend.md`.

## Trust

**What the backend gates on, and how a device holds it.** Every gated request carries the device's bearer token,
minted by the backend over a proof from the platform's integrity service (App Attest on iOS, Keystore key attestation
on Android) and renewed with an assertion by the same key a week before it expires. The concept lives in the layers:

- **domain** decides — `BearerToken` (a secret type, rendering masked, carrying the expiry it was minted with),
  `RenewalVerdict` (due a week early, so every wake the app gets is a chance to renew), `UsabilityVerdict` (authorizes
  until the instant it expires — never collapsed into the renewal verdict, `SNAPSYNC-20`), what an issuer's answer means
  (`RenewalAnswerVerdict`, `MintAnswerVerdict`, `ChallengeVerdict`), and what a backend answer means to a credential and
  to the version gate.
- **data** translates — the issuers' routes and the integrity port (`AttestationIssuer`), the two `SecureStore` slots
  (`SecureCredentialStore`) and the in-memory copy each process keeps in front of them (`CachedCredentialStore`: every
  in-process write drops it, and it is re-read at every wake, every extension invocation and every rejection), the
  device id (`DeviceIdentity`), and the read-model cells the screen and the report read (`AttestationStatus`).
- **application** runs it at every wake: `RefreshAttestation`, the step every wake's `Prelude` calls.

**The credential loop runs in both processes, and each holds its own kind** — separate types, not flags:

| | app | upload extension |
|---|---|---|
| identity | `MintingDeviceIdentity` — mints when the shared slot is genuinely empty (`@AppProcessOnly`) | `StoredDeviceIdentity` — reads the slot, never writes |
| credential | `AttestingCredential` — drops a rejected token (compare-and-clear, under the refresh lock) and recovers it now: renew, else attest afresh (`@AppProcessOnly`) | `DropOnlyCredential` — drops a rejected token and nothing else; never recovers, never retries |
| version gate | `AppVersionGate` | `VersionIgnored` — no screen to tell |

**A rejected token is invalidated only if it is still the one held**: a late rejection of a token another request's
recovery — or the other process — already replaced must not erase its successor. Refreshes are serialized, so a burst
of `401`s costs one renewal. The extension cannot attest (App Attest is unavailable in an app extension, measured), so
dropping the token is what heals a device whose token the backend rejected while the app sat unopened: the app's next
wake finds none and obtains one.

**Test hosts attest too.** No backend serves a gated request without a token — the dev server and the backend mock
refuse one exactly as deployed. Every test host attests as a device does: a simulator rig build, the JVM rig host over
the real `api/`, the Backend contract's setup and client and the journeys' second member with a software Android key
the local deployment's `androidAttestationTrust: any` accepts (`SoftwareKeyAttestation`, `SoftwareKeyIntegrity`,
`DeviceTokens` in `:test:contracts`); the backend mock with its own in-memory proofs. The mock checks a token as the
real gate does: minted there, unexpired on the device's clock (30 days), for the device the route names — on the byte
routes too.

## The membership

**What this device is a member of, and how it changes.** One membership at a time (capability `manage-membership`): the
event as the server last served it and the member's own share of it. The concept lives in the layers:

- **domain** decides — `Membership.Active` / `Deleted` (`event: Event`, `share: Share`: the server's facts and the
  member's choice, each replaced only by what owns it), what a join or a settings change may choose (`JoinChoice`,
  `ShareChoice`, `CaptureRange`'s rule), what the server's word means (`DeletionVerdict`, `MembershipUpdate`), whether a
  switch may leave without asking (`SwitchVerdict`), and when a wake reads the event again (`CheckCadence`). Its
  evidence types (`docs/patterns.md`, "Evidence types") make the order structural: no entry without `Enrolled`, no
  deletion mark without `ConfirmedDeletion`, no sweep of a leave's leftovers without `ConfirmedNotJoined`. A
  deletion is confirmed by the server's positive word only: an event read as completed, a write it refused because
  the photos are deleted (`DeletionVerdict.answeredOver` — a rename, the shared set's publish), or a "not found" past
  the membership's own deadline; a lone "not found" is no witness.
- **data** translates — the membership row (`MembershipRepository`: `MembershipRead` is `Joined`, `NotJoined` with
  its evidence, or `Unavailable`, never one for another), the leaves owed (`PendingLeaves`), the check times
  (`EventCheckRecord`), and the backend's routes (`EventDirectory`, `EventRename`, `EventJoin`, `LeaveNotifier`).
  Every write after the entry is compare-and-set against the membership it was decided for; a leave (the row gone,
  the leave owed, the checks forgotten) and a share change (the share and the manifest version) are each ONE
  transaction, so the member is either fully joined or fully left.
- **application** runs each operation: `EnrollDevice` (the server admits the device, refused while joined elsewhere),
  `EnterMembership`, `LeaveEvent`, `RefreshMembership`, `ReconfigureEvent`, `RenameEvent`, `DeliverPendingLeaves`,
  `ClaimStateCheck`.
- **query** answers the screen: the membership, an invite's event (`JoinDetailsLookup`), the server's word on the
  joined one when another invite opens (`SwitchLookup`), and each request's status.
- **entrypoints** order it (`MembershipEntryPoints.kt`): a join is admitted → keep the key → enrol → load the share
  set → adopt what an earlier install received → enter → what follows a join; a leave ends the membership first and
  then stops what it held, and a leave that cannot be written tells the backend nothing; another event's invite loads
  first and only then asks whether to switch, so an invite that cannot be joined never leaves the joined event.

The membership is the layers' whole: its row, its use cases (the join-time share-set load, `LoadShareSet`, among them)
and its queries.

**A member's request answers on its status** (`docs/patterns.md`, "Queries and requests"): the join, a settings
change, a rename and a switch's question cross the door with a `RequestId` and are answered on `MembershipStatuses`;
the leave answers nothing but the membership itself. A failure the service caused carries how it failed
(`ServiceFault`, decision record `changes/tell-service-faults`) from the data layer's reading of the reply up to the
answer — `JoinCommit.Failed`, `RenameAnswer.Failed`, an invite's `JoinDetails.Unanswered` with the wait an update
suggested — so the screen tells it in its own words.

**The screen reads the membership** through `MembershipQuery.shown` — held, none, or unreadable while nothing has been
read since the process started (a row this build refuses reads as none: a join is the way back) — and the diagnostic
dump reads the repository itself.

## Receiving

**The others' photos, from the event's union to this device's library** (capabilities `photo-sharing`,
`event-lifetime`, `sync-status`). Every foreign photo travels one typestate — planned → `StagedDownload` (its bytes
staged) → `ImportedAsset` (in the library, its marker confirmed) → released (its staged bytes freed) — and every
transition is a compare-and-set against the state the step was decided from, so a relaunch, a prune or a second
process can never move a photo twice. The concept lives in the layers:

- **domain** decides (`domain/receiving/`) — the union's values (`AssetRef`, `UnionPage`, `ForeignPhotos`: what of a
  page is the others' and still open), which read a trigger makes (`UnionReadPlan`: the whole union, a delta from the
  stored position, or nothing for a push whose position is read), what a finished transfer is worth
  (`TransferVerdict`: an HTTP error delivered as a "successful" body is never staged) and where it stages
  (`StagedPath`, `StagingFolder`), what an interrupted import came to (`InterruptedImportVerdict`), the received
  photo's library name (`ReceivedPhotoName`), the recognition window and match (`RecognitionWindow`,
  `RecognitionMatch`), what is still awaited (`OthersDeclared`, `AwaitedPhotos`) and when a position is reported
  (`HeldPosition`, `ReportDue`). Its evidence types make the order structural: no plan or import without
  `ReceivingMembership` (an active membership that receives and holds its key — `ReceivingVerdict`), no import
  without `Recognised` (the membership's received photos were recognised against its union), and the typestate's
  `StagedDownload` / `ImportedAsset`, minted only by the store that recorded them.
- **data** translates (`data/receiving/`) — the `downloads.db` store (`DownloadStore`, one lock for every write, and
  the transfer queue it drives, `DownloadTransfers`), the plan of a union page (`ReceivingPlans`), the import queue
  and its releases (`ImportQueue`, `ImportedReleases`, `InterruptedImports`), the recognition's records
  (`RecognitionRecords`), the counts (`ReceivingCounts`), the staging area (`StagingArea`), the library import with
  its marker writes (`LibraryImport`, `ImportMarkerWrites`), the union read (`EventUnion`, which nets the declared
  total by this device's own, `ManifestRecord`) and the reported position (`ReceivedTelling` over
  `ReceivedReporting`). What was received is read by `ReceivedPhotos` — and by the upload extension through
  `ReceivedPhotosReader`, which opens the store read-only and can write nothing. `OwnPhotos` reads it itself
  (`ReceivedPhotosRead.handles`): no caller passes the echo-suppression set in. A read of the member's photos is
  admitted by what was received **after** that read (`OwnPhotos.discover`): an import stores its handle before its
  photo can be seen, in any process, so only that order covers an import landing during the read.
- **application** runs each operation (`application/receiving/`): `PlanReceiving` (and `PlanIfDue`, the hourly
  bound), `StageDownload` (inline, on the delivering thread), `RecordStaged`, `FreeTransfer`, `ImportNextStaged`,
  `ReleaseImported`, `SweepUnclaimedStaging`, `SettleInterruptedImports`, `RecognizeReceivedPhotos` (single-flight;
  `RecognitionNeeded`, `WithholdRecognition`), `ForgetOtherEvents`, `ImportReady`, `HoldsEverything`,
  the received report (`ReceivedReportDue`, `ReportHeldPosition`, `ReportUntoldFacts`, `ReportReceivingAgain`),
  `StopReceiving` and `ReceivingOf`.
- **query** answers the screen: `ReceivingProgressQuery`, the joined event's download counts.
- **entrypoints** order it (`ReceivingEntryPoints.kt`): a join forgets the other events' union, recognises, enters and
  then plans from the union the recognition read — one union read per join; a foreground, a push and a wake plan
  (`PlanJoined`, `PhotoCheck`); the session's deliveries stage, record and free (`OnDownloadFinished`,
  `OnDownloadCompleted`), and its drain report awaits the records they started (`OnDownloadSessionEvents`); the import
  drains one staged photo at a time (`ImportReceived`, a `Sequence`), each import outliving its run; a selection
  change withholds the recognition before it is published (`OnSelectionRead`) and recognises after; a leave, a
  deletion, a share-only change and a sweep of leftovers stop it (`StopReceiving`).

**Reset is a reinstall.** No production code voids receiving's state: a rig build crossing backends is uninstalled and
installed again, and the photos it received are recognised by their mark at the next join.

## The event album

**The album in the member's library that holds the event's photos** (capability `event-album`): made by the app — its
one creator — when the member wants one and the grant allows it, reused across a rejoin, recreated after the member
deleted it only on their opt-in; the member's own photos placed as their uploads are first queued, received ones filed
in at import, and what the device already holds gathered in when the album is turned on. The concept lives in the
layers:

- **domain** decides (`domain/album/`) — the choice (`AlbumChoice`), what the phone's album holds (`AlbumContents`: a
  collection that takes any photo, or a folder that holds received ones only, decision record
  `2026-09-30-android-event-album`), who asks (`AlbumAsk`: only an opt-in recreates a deleted album) and the verdicts
  (`AlbumVerdicts.kt`).
- **data** translates (`data/album/`) — `AlbumMap`, each event's album with its fill mark in `ledger.db`, read fresh at
  every call so the other process is current; `AlbumFiling`, what both processes may do with the library's albums;
  `AlbumCreation`, the app's alone (`@AppProcessOnly`); and `PhotoAccessChanges`, the grant with the one before it.
- **application** runs each operation (`application/album/`): `EnsureEventAlbum`, `PlaceOwnPhotos`,
  `PlaceReceivedPhotos`, `AlbumForImport`, `MarkAlbumFilled`, `OwnAlbumPhotos`, `ReceivedAlbumPhotos`.
- **entrypoints** order it: a join and a Save ensure, then request a gather (`EventAlbum`); the photo grant is followed
  (`OnPhotoAccessChanged`, installed only from the UI launch) — ensured whenever access is usable, gathered into once
  it became usable while the app runs; the gather is a single-flight `Sequence` (`AlbumGatherPass`), started detached
  (`AlbumGathering`); the import pass reads its album once (`AlbumForImport`) and marks it filled; an own photo is
  placed before its job (`AlbumPlacement`).

**The extension only places.** Its composition holds `PlaceOwnPhotos` and nothing else of the album: making an album
and gathering are `@AppProcessOnly`, built in one place (`AlbumGraph`, `:core:composition:app`).
