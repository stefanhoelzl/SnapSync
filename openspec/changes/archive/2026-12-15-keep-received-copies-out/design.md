# Design

## Context

See proposal.md (Why) for the incident. The state of the code that shapes the approach:

- **Echo suppression is ids only.** `NotEcho` (`core/domain/.../sharing/SelectionRule.kt`) refuses an asset whose id is
  in `SelectionInputs.received`. `OwnPhotos` (`core/data/.../sharing/OwnPhotos.kt`) fills that set from
  `ReceivedPhotosRead.handles()`, which is the `createdLocalId` of every `downloadAsset` row. That set is recorded at
  import (`MediaStoreImport.kt` `onPlaceholder`, `IosPhotoLibraryImporter`'s change block). `NotEcho` is a
  `RecordedRule` and `judgesWhatItIs = false`, so it judges a walk, a selection, and a ledger row.
- **The mark is read in two places only.** `RecognizeReceivedPhotos` and `WithholdRecognition` read it
  (`core/application/.../receiving/Recognition.kt`, through `MarkedPhotos`), and only adopt refs the store has not
  settled. `adoptImported` is `INSERT OR IGNORE`, so a settled ref never gains a second id.
- **The mark's token is a stored format.** `ReceivedPhotoName.token(ref)` is FNV-1a 64 over
  `"<sourceDeviceId>/<sourceAssetId>"`, its low 50 bits as base32, pinned by golden values. `tokenOf(name)` parses
  it back and tolerates Android's ` (1)` suffix.
- **Where a photo's name is available:**
  - Android's facts read already queries `DISPLAY_NAME` (`AndroidGalleryReader.kt` projection), but `GalleryAsset`
    does not carry it.
  - A selection snapshot holds `GalleryAssetResources`, names included, on both platforms.
  - An iPhone's library read (`PHAsset`) has no name. A name is a resource read, about 3.45 ms per photo (measured on
    the SE2, `MarkedPhotos` KDoc).
- **Everything counts by one read.** The status total (`CountOwnPhotos`), the join preview, and the walk all count
  through `OwnPhotos.discover`. A rule judged in the walk and not in `discover` pegs the status below 100%. So the mark
  has to be judged where facts are admitted, not only at the walk's resource stage.
- **A walk retracts.** `WalkDiff.of` departs a row that the rows' own admission (`admitRecorded`) still holds but the
  walk did not admit. That is how a screenshot or a below-floor photo leaves, and it is how a copy shared back by an
  earlier build will leave.
- **Who writes the stores.** The upload extension opens the download store read-only (`ReceivedPhotosReader`) and the
  ledger read-write.

## Goals / Non-Goals

**Goals:**
- One rule of the one policy refuses a photo carrying the mark of a ref this device received. It applies on every read
  that admits facts: walk, selection, preview and count. It applies on both platforms and both grants.
- On iPhone under full access, a photo's name is read at most once. It is read only for a photo every cheaper rule
  already admits.
- A copy already in the ledger leaves the contribution through the existing departure, with no special clean-up.

**Non-Goals:**
- Adopting the copy into the download store as a second handle of its ref. See D1.
- Recognising a copy whose name lost the mark. This is the accepted gap in the spec delta.
- Changing the token, the mark's shape, or the download store's schema.
- A rule on ledger rows for the mark. Rows carry no name, and the walk's departure covers them (D4).

## Decisions

### D1. The mark is judged by the policy, not adopted into the store

A photo whose mark's token belongs to a ref this device received is refused by a new facts rule, `NotReceivedCopy`.
It sits beside `NotEcho`, with `judgesWhatItIs = false`, so it applies to a hand-picked selection too. It is not a
`RecordedRule`.

- *Rejected: adopt copies as extra handles.* A recognition step on every read would record the copy's id against its
  ref. Suppression would stay ids only, and `SelectionPolicy` facts-only. But this puts a write inside every own-photo
  read. `OwnPhotos` is read-only today, and the upload extension cannot write the download store (it opens it
  read-only because it may run before an updated app). It would also make two mechanisms decide one question, which is
  what the "one policy at one place" rule forbids.
- *Rejected: judge the mark only at the walk's resource stage*, where the walk already reads the names of new photos.
  That is free on both platforms, but the count and the preview would still count the copy (Context: everything
  counts by one read).

This reverses `mark-received-photos` D6 and its non-goal "a filename-based selection rule". That record's concern was
a marked photo reaching a member some other way, such as AirDrop. The concern still holds, because only tokens of
refs **this device** received count (D2). A marked photo matching one of them is the very photo this device received,
and the event holds it already.

### D2. Received tokens come from the download store's keys

The received-photos read (`ReceivedPhotosRead`) answers, alongside the handles, the tokens of every `downloadAsset`
row that holds or held a library photo: `state = 'IMPORTED'` or `createdLocalId IS NOT NULL`. That is the same
predicate the handles use. A row still planned, staged, or `UNIMPORTABLE` has no photo in the library to copy.

- The tokens are computed in the data layer with `ReceivedPhotoName.token(ref)` over a new key query.
  `downloadAsset` rows outlive their event, so a copy of a photo received in an earlier event stays out of a later one,
  exactly as its original does today.
- The answer is one value, so a read that could not be made stays "could not look" for both. `HandlesRead` becomes
  `ReceivedRead.Ok(handles, tokens)` / `Unavailable`, and `SelectionInputs.received` becomes that pair. Recognition
  keeps reading the handles alone.
- Cost: one FNV hash per received ref per read, for a few hundred refs at most. No cache.

### D3. The mark is an asset fact, read by the cost ladder

`AssetFacts` gains `mark: ReceivedMark`, one of `Unmarked`, `Marked(token)` or `Unread`.

- The port's `GalleryAsset` gains `originalFilename: String?`: the primary resource's name when the platform holds it
  with the facts, `null` when only a resource read gives it. Android fills it from `DISPLAY_NAME`, which it already
  queries. A selection's facts take it from the resources in hand. An iPhone's library read leaves it `null`, so its
  mark is `Unread`.
- **The ladder.** `OwnPhotos`, through a new `EchoSuppression` (the received read and the mark record together,
  which keeps `OwnPhotos` within its parameter ceiling), resolves `Unread` marks only for the candidates that every
  other rule admits.
  `SelectionPolicy` exposes which candidates those are (`needingMark`), so no rule is restated outside the policy.
  For those candidates it:
  1. reads the **mark record** (D5);
  2. reads the names still missing, in one batched `GalleryReader.resources` request;
  3. writes the answers back to the record;
  4. then admits with the full rule set.
- `NotReceivedCopy` never admits a candidate whose mark is still `Unread`. If the names could not be read, the read
  answers `NotReadable`. That matches "a record that cannot be read lets nothing be read": "could not look" never
  shares a received copy.
- On iOS, the first walk after the update reads the names of the member's already-admitted photos once. After that,
  only new photos are read, and the walk reads their resources anyway.

### D4. Rows need no mark: the walk departs them

Ledger rows are judged by `RecordedRule`s only, and `NotReceivedCopy` is not one. The upload ledger row recorded for
`1000370290` by build 2671 stays inside the rows' own admission. The next walk does not admit the photo, so `WalkDiff`
departs it, and the photo leaves the manifest and is withdrawn (the spec scenario "shared back by an earlier
version"). This is the existing path for screenshots and below-floor photos. A top-up or publish between two walks
judges rows by id only, which can delay a withdrawal or a first upload by at most one pass.

- *Rejected: a mark column on ledger rows.* It would need the name at every row write and a migration of the rows,
  and it would buy only that one-pass window.

### D5. The mark record: one ledger table, purged at join

`assetMark(assetId TEXT PRIMARY KEY, token TEXT)` in the ledger database. `token` is `NULL` for an unmarked photo.

- An asset's primary name never changes for its id. An Android `_ID` is never reused, and an iOS `localIdentifier` is
  unique. So a recorded answer stays true for that id.
- Both processes write it, and the ledger is already read-write in the extension.
- It is cleared at every join, alongside the event-scoped ledger rows, so it holds at most one event window's photos.
  The next event re-reads once.
- Android never consults it, because its facts carry the name.
- The migration is `21.sqm`, which creates the table. It is not a compatibility shim: no older build's state is read
  differently, so there is no `PENDING_CLEANUPS.md` entry and no older-install layer.

### D6. Logging

`OwnPhotos` logs one structured line per read that refuses received copies: the count, plus the asset ids and tokens
(ids only, as every gallery line does). A recurrence then shows up in the diagnostic dump with the id the library gave
the copy, and future reports do not depend on the server log.

## Risks / Trade-offs

- **[iOS Duplicate keeps the name — measured]** A Photos "Duplicate" creates a new asset whose original filename is
  the source's, mark included (SE2, iOS 26.6, 2026-12-15; tasks.md 1.1). So the iPhone ladder and record (D3, D5)
  protect a real copy path. Duplicate is a UI action with no API, so this fact cannot be a port-contract clause; it is
  kept in `adapter/ios/AGENTS.md`'s measured traps.
- **[First iOS walk after the update costs ~3.45 ms per admitted photo]** A member sharing 500 photos pays about 1.7 s
  once, possibly in the extension. → The read is batched, and an extension cut short writes nothing. The record is
  filled incrementally: the batch is written as it is read, so the next run continues.
- **[A token collision refuses a genuine own photo]** It would take a 50-bit hash collision between the member's own
  photo's *mark* and a received ref. The member's own photos carry no mark at all, so this cannot happen unless a
  marked photo arrived another way. → Accepted. A collision needs a marked photo in the first place.
- **[A one-pass window between walks]** See D4. → Accepted. It is the same window every facts-only rule has.
- **[The cause on the A54 stays unknown]** The fix does not depend on how the copy came about. → The D6 log line
  identifies the next occurrence.

## Migration Plan

- Ships as an ordinary build. Ledger `21.sqm` adds `assetMark`. There is no download-store, backend or wire change.
- On the first walk, copies an earlier build shared are departed and withdrawn (D4). Members who received them keep
  them, per `photo-sharing`.
- Rollback: a later build that stops reading `assetMark` goes back to id-only suppression. Builds only move forward,
  so the table stays and is harmless.
