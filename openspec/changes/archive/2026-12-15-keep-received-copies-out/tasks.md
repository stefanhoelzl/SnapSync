# Tasks

## 1. Measure what the platforms keep

- [x] 1.1 Measure whether a copy keeps the marked name. Photos' Duplicate is a UI action with no API, so no port
      contract can drive it; it was measured by hand. Measured 2026-12-15 on the SE2 (iOS 26.6, rig build):
      `gallery add-moving` created `IMG_9901.snapsync-q7eqrqa2qe.JPG` (id `D2B9A913-…`); a person chose Duplicate in
      Photos; `gallery read --resources` then listed a second asset (`91483E76-…`, same capture date, not edited) whose
      original filename is the same `IMG_9901.snapsync-q7eqrqa2qe.JPG`. The duplicate keeps the mark under a new id, so
      the iPhone part of the design stands. Android needs no measurement: the incident's copy arrived with its marked
      `DISPLAY_NAME`. Recorded in `adapter/ios/AGENTS.md` as a measured platform fact (task 4.2).

## 2. Domain: the mark is a fact, the copy a refused candidate

- [x] 2.1 Add `ReceivedMark` (`Unmarked`, `Marked(token)`, `Unread`) and `AssetFacts.mark`. Fill it in every
      `AssetFacts` construction (`GalleryTranslation.facts()` and the fixtures). Verify: `./gradlew
      compileIosMainKotlinMetadata` and the domain tests compile.
- [x] 2.2 Make `SelectionInputs.received` carry handles and received tokens, add the facts rule `NotReceivedCopy`
      (`judgesWhatItIs = false`, not a `RecordedRule`; never admits `Unread`), and add `SelectionPolicy.needingMark`
      (candidates every other rule admits whose mark is `Unread`). Verify: new `SelectionPolicyTest` cases. A marked
      copy of a received token is refused in a walk and in a selection. A marked photo of a token not received is
      admitted. An `Unread` mark is refused and reported by `needingMark` only when every other rule admits it. Rows
      are judged by id alone.
- [x] 2.3 Update the KDoc of `ReceivedPhotoName` ("Why the mark": it is now also a sharing input, scoped to this
      device's refs) and of `NotEcho`/`SelectionPolicy`. Verify: `./gradlew build` detekt tiers pass with no ceiling
      raised.

## 3. Data: received tokens, the mark record, the ladder

- [x] 3.1 Add the download-store query for received refs (the same predicate as `suppressedLocalIds`). Replace
      `HandlesRead` in the sharing read with `ReceivedRead.Ok(handles, tokens)` / `Unavailable` in both
      `ReceivedPhotos` and `ReceivedPhotosReader`, leaving recognition on the handles. Verify: `test/data` receiving
      tests extended. Tokens cover IMPORTED rows and marker-carrying rows of every event, not planned or UNIMPORTABLE
      ones, and a missing store answers no tokens.
- [x] 3.2 Add ledger migration `21.sqm` creating `assetMark`, its queries (read by ids, upsert, clear), and the clear in
      the join's event-scoped purge. Verify: `./gradlew build` (schema derived from migrations) and a ledger test that
      a join clears it.
- [x] 3.3 Add `GalleryAsset.primaryFilename` to the port. Fill it in the mock gallery
      (`adapter/generic/mock`) and in selection snapshots from the resources in hand. Map it to
      `ReceivedMark` in `GalleryTranslation`. Verify: `test/data` selection tests read a marked selection as `Marked`.
- [x] 3.4 In `OwnPhotos.discover` (through the new `EchoSuppression`, which holds the received read and the mark record), resolve `needingMark`: mark record, then one batched `resources` read for
      what is missing, written back batch by batch, then admit. An unreadable name read answers `NotReadable`. Log the
      refused copies (design D6). Verify: `OwnPhotosTest` cases. A copy under a new id is refused on a walk, a
      selection, the preview and the count. A second read makes no resource request. An unreadable name read admits
      nothing.
- [x] 3.5 Verify the departure path. A service-backed `test/data` (or `test/integration`) case seeds a ledger row for a
      marked copy (as build 2671 left it) and runs a walk. Verify: the row departs, the next manifest omits the asset,
      and no upload job runs for it.

## 4. Adapters

- [x] 4.1 Android: report `DISPLAY_NAME` as `GalleryAsset.primaryFilename` in `AndroidGalleryReader`'s facts mapping.
      Verify: an Android `GalleryReaderContract` clause, "facts carry the primary's name", passes on the emulator host.
- [ ] 4.2 iOS: leave the library facts' name `null` and keep the selection's names. Verify: the same clause passes on
      the iOS simulator host, declaring the library read's name as absent, and `./gradlew
      compileIosMainKotlinMetadata` passes. Add task 1.1's measurement to `adapter/ios/AGENTS.md`'s measured traps.

## 5. End to end

- [x] 5.1 Add an integration test beside `EchoDuringImportIntegrationTest`: a received photo is imported, the mock
      library then holds a second item with the same marked name under a new id inside the capture range, and a pass
      runs. Verify: no upload of the copy, the status total excludes it, and the manifest omits it.
- [x] 5.2 On the Android emulator (`snapsync-android`, rig build): receive a photo from a second member, copy it into
      another DCIM folder with `cp` plus a media scan, and wake the app. The real MediaStore and stores, the backend and
      transfers mocked (a second member needs `public-backend`, which a real backend refuses). Done 2026-12-15, API 36:
      the import landed as `_id=149` `IMG_8201.snapsync-e2pi5ecu2f.JPG.heic`; its copy `DCIM/Copies/…e2pi5ecu2f.jpg`
      scanned as `_id=151`, dated inside the range; an unmarked copy of the same bytes, `OWN_0001.jpg` (`_id=152`),
      was the control. After a foreground: the session's only transfer and the manifest's only asset were `152`, and
      logcat showed `kept copies of received photos out copies=1 assets=[151=e2pi5ecu2f]` on the foreground and the
      scheduled wake.
- [x] 5.3 Run `./gradlew build` and confirm the tree is clean (generated `architecture/` diagrams committed).
