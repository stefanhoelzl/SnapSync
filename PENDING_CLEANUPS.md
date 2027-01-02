# Pending cleanups

Backwards-compatibility and legacy shims that are still here, and what lets each one go. Entries are grouped
by the condition that unlocks them. Any PR that adds a shim adds its entry here (`AGENTS.md`, "Workflow"). The
PR that removes a shim deletes its entry. Anchors name files and symbols rather than line numbers.

**An app shim that reads what an older build left on the device is unlocked by the nightly sweep, not by the floor
alone.** A phone the version gate refuses keeps its event, and it updates later ("Photos wait for the update",
capability `app-update-required`), so its old state must stay readable for as long as an event of that era can live.
The request log's device count (`deno task logs --devices --since 30d`: each device once, at the app version it last
declared, per platform) showing no device below the version is what proves no such phone remains: a phone in a live
event is woken daily, so one silent for 30 days is the accepted gap (decision record
`openspec/changes/archive/2026-11-11-delivery-record`, D9).

**An app shim's entry names what covers it**: `AppUpdateIntegrationTest` updates a device from every version the
migration chain still builds, over the state `older-install.installedAt` writes (`test/rig/.../OlderInstalls.kt`,
one layer per thing an older build wrote). Removing a shim removes its layer, and squashes the chain past the versions
whose devices needed it, or those versions' cases fail — which is the point.

## The floor raise: `MIN_APP_VERSION` → 0.7

There is one floor raise, straight to 0.7, the next release. There is no separate raise to 0.5 or 0.6. 0.7 is the
first release with the encryption additions that every build must have before encrypted creation comes back:
photo names stored only sealed (`openspec/changes/archive/2026-11-09-seal-file-names`) and event names stored only
sealed (`openspec/changes/archive/2026-11-09-seal-event-name`). Builds 0.5 and 0.6 read a sealed event's invite
`/join/<id>?n=…#k=…` as damaged and cannot name a sealed event, just as 0.4 cannot read the keyed path form.

**Unlock condition:**
- 0.7 is live in both stores, and
- `deno task logs --devices --since 30d` shows no device below 0.7. (2026-11-11: 4 devices on 0.4, 5 sending no
  version, 5 on 0.5, 28 on 0.6, 6 on 0.7.)

Before that, an older phone still talks to the backend. It may also update straight to a newer build in the
middle of an event.

**Everything under "≥ 0.5", "≥ 0.6", the Android library-change job and "≥ 0.7" below unlocks with this one raise.**

**How to ship it:**
- Use one OpenSpec change (proposed name: `require-0.7`). The token requirement changes `privacy-security`'s
  closed list, and the share form changes the invite link.
- The api half deploys when the PR merges. The app half ships with the next store release.

### The floor itself
- **What:** `MIN_APP_VERSION` in `api/src/config.ts`.
- **Deadline: before the release that re-enables encrypted creation** (below). That release creates encrypted
  events with sealed names. No build before 0.7 can open their invites: 0.4 reports a damaged invite, and 0.5 and
  0.6 cannot read the sealed name. The floor turns each of these into the update screen instead. Records:
  `openspec/changes/archive/2026-10-08-encrypt-events-by-default` (design, Migration Plan),
  `openspec/changes/archive/2026-10-12-defer-encrypt-by-default`,
  `openspec/changes/archive/2026-11-09-seal-event-name` (design D7).
- **Extra check before raising it:** no member of an open event is below 0.7, so nobody is cut off mid-event. The
  device row keeps no version, so this check reads the request log. Take the open-event members
  (`memberships` with `state IN ('sharing', 'settled')` whose event has `closed_at IS NULL AND completed_at IS NULL`),
  look up the version each one last declared in `deno task logs --devices --since 30d`, and treat a member that
  sent no request as below 0.7. Expect none below 0.7. History: 2026-10-12, 5 devices on 0.4 in 2 open events, which
  is why 0.6 deferred encrypted creation. 2026-11-11, 9 members in 3 open events, all on 0.6.
- **Raise it together with** the `MARKETING_VERSION` floor in `iosApp/Configuration/Config.xcconfig`, otherwise
  `api/test/min-app-version-floor.test.ts` fails and dev builds get `426`.
- **Also touches:** `api/test/config.test.ts`, `api/test/version.test.ts` and the comment in
  `app/android/build.gradle.kts`.
- **Raising it is also what allows editing `api/test/v2.test.ts`'s frozen tests** for the backend items below.

## Once `MIN_APP_VERSION` ≥ 0.5

What 0.4 still needs. It unlocks with the floor raise above.

### Anonymous event reads (api + app)
- **What:** `GET`/`HEAD` `/api/v2/events/<id>` and `/api/v2/events/<id>/files` pass the token gate with no token.
  - `api/openapi.yaml`: the `{}` alternative in `getEvent`'s and `eventFiles`' `security` — what the token gate
    reads (`api/src/route-security.ts`, `isUngatedOperation`).
  - `api/src/routes/shared.ts`: `optionalReader` on the event read and on the union.
  - The app needs nothing removed: its generated routes type both reads as gated, so it always sends its token.
- **Why:** 0.4 calls both reads with no token. The event page no longer needs them; it reads
  `/web/events/<id>/photos`.
- **Remove:**
  - Require the token on both reads: drop the `{}` from both operations' `security` in `api/openapi.yaml`, and
    `optionalReader`.
  - Update `BackendMock`, the Backend contract, `api/test/attest.test.ts` and `api/test/v2.test.ts`
    (the anonymous-read cases), `docs/backend.md`, "The request pipeline", and `privacy-security`'s closed list.
  - Decide how the join preview fails when attestation fails (design D7, last bullet).
- **Record:** `openspec/changes/archive/2026-10-07-separate-event-page-from-device-api` (design D6/D7,
  proposal).

### The union's default shape with `url` (api)
- **What:** `api/src/routes/shared.ts` adds a `url` to every resource unless `?urls=false` is passed
  (`withUrls`). Related pieces:
  - `api/src/routes/support.ts`: `downloadPath`.
  - The `version` lookup in the union handler, which exists only to build that URL.
- **Why:** 0.4 decodes `url` as a required field. 0.5 always sends `urls=false` and builds the URL itself.
- **Remove:**
  - Always omit `url`; accept and ignore `urls=`.
  - Update `api/test/union-read.test.ts` and `api/test/shared-routes.test.ts`.
  - Keep `key`, `contentType` and `creationDate`, which 0.5 requires.
- **Record:** `openspec/changes/archive/2026-10-05-incremental-union` (design).

### Byte routes with no event in the path (api + app)
- **What:** the routes in `api/src/routes/v2.ts` that carry no event:
  - `PUT /files/devices/:deviceId/:assetId/:role` and its `OPTIONS`
  - `GET /files/devices/:deviceId`
  - Helpers in `api/src/db.ts`: `presentUploadMembership` and `presentMembership`. Check for other callers before
    deleting them.
- **Why:** 0.4 uploads and lists there. An OS upload job that 0.4 enqueued also survives the update to a newer
  build and still targets the old route.
  - Once the floor is 0.5, such a job carries 0.4's version header and is refused `426` anyway.
  - The app then re-creates the job on the new route (`OsQueueDrain` returns it, the top-up re-creates it). This costs a
    re-upload, never a lost photo.
- **Remove:**
  - Delete both routes.
  - Fix the `db.ts` header.
  - Update `docs/backend.md`, "HTTP API (v2, current)", and the api tests that use the old path (`v2`, `app`,
    `completion`, `encrypted-upload`, `union-log`, …).
  - In the app:
    - `BackendMock`'s and `BackendRouter`'s event-less routes.
    - `OlderInstalls.kt`'s `startedByZeroFour`, the 0.4 upload in flight the update test's ledger.db v12 case lands
      there (with the ledger chain squashed to a v13 baseline, as the parked rows above need).
    - `test/rig/.../MockWorld.kt`.
    - `OwnUploadRowsTest`'s case "a row is found by the destination its own request carried, across a route
      change".
- **Also blocks:** concurrent multi-event membership.
- **Record:** `openspec/changes/archive/2026-10-06-per-event-storage-layout` (design D4/D5).

### Share `/join/<uuid>` instead of the fragment form (app)
- **What:** a plain event's invite is still shared, and QR-encoded, in the fragment form `/join#v=3&d=…`
  (`InviteLinkText.format`, `core/format/`).
- **Why:** builds older than 0.5 cannot decode the path form.
- **Remove:** switch the shared form and the QR to `/join/<uuid>`.
- **Keep forever:**
  - the fragment decoder (a printed QR opens forever)
  - the backend's `/join` page and the AASA's `/join` claim
- **Record:** `openspec/changes/archive/2026-10-06-server-rendered-event-page` (design: phase 2).

### Leftovers from events joined under ≤0.4 (app)
A 0.4 phone that updates straight to a newer build in the middle of an event still needs these — including one the
version gate refused, which updates later. Once the sweep shows no kept device below 0.5 (this section's unlock), no
such membership is live.

**Covered by** `AppUpdateIntegrationTest`'s cases at ledger.db v12 and downloads.db v3–v6, over `OlderInstalls.kt`'s
`LEDGER_BASELINE` and `DOWNLOADS_BASELINE` layers.

- **Parked ledger rows.**
  - **What:** 12.sqm moved every row under the empty event `''`; the membership's legacy copy adopts them into the
    event it copies, or drops them when there is none (`LegacyMembershipCopy`, `Ledger.sq` `adoptParked` /
    `dropParked`).
  - **Remove:** both queries, their calls in `LegacyMembershipCopy`, and `LedgerMigrationTest`'s parked-row cases.
    Squash the ledger chain to a v13 baseline in the same PR: a v12 device's rows would stay parked, and the update
    test's v12 case re-uploads them.
  - **Also owns** `Stored.Empty` (`core/data/.../store/DomainColumnAdapters.kt`) with the download rows below: the empty
    event is the one text an id column holds that spells no id. Once both shims are gone, `Stored` is the id alone —
    delete `Empty`, its `''` decoding, and every reader's `Empty` arm.
  - **Keep:** 12.sqm itself, until the migration chain is squashed again.
- **3-field download task tags.**
  - **What:** `TransferTagText.parse` (`core/format/.../TransferTagText.kt`, `FIELDS` from three) reads tags
    written by a transfer that ≤0.4 started.
  - **Covered by:** the update test's downloads.db v3–v6 cases, whose received photo in flight finishes under 0.4's tag
    (`OlderInstalls.kt`, `startedWithNoEvent`).
  - **Remove:** it and its cases in `StagedTransferTextTest`, and `startedWithNoEvent`. Squash the downloads chain to
    a v7 baseline in the same PR, or the v3–v6 cases lose that photo.
- **Download rows with an empty event.**
  - **What:** rows planned before 6.sqm, handled in:
    - `StagingFolder.Legacy` (`core/domain/.../receiving/Transfers.kt`), which `StagedPathText.of` stages in the root,
      and the empty event `StagedPathText.folderOf` reads as it (`core/format/.../StagedPathText.kt`)
    - `landings` in `core/data/.../receiving/PathStatements.kt` (the root path kept in use) and `fetchedFor` in
      `core/application/.../receiving/Staging.kt` (a legacy folder names no event to open with)
    - `core/domain/.../event/SealVerdicts.kt` (`OpenVerdict.of`'s `fetchedFor: null`: the event joined then is the
      one joined now)
    - the `download-staging/` row of `docs/storage.md`, "On-device layout (iOS)"
  - **Covered only in part:** the update test stages a 0.4 transfer with no event (`StagingFolder.Legacy`'s root),
    but seeds no row planned with no event: 0.4 tagged every row it planned
    (`v0.4:domain/services/src/commonMain/sqldelight/download/app/snapsync/services/downloads/db/DownloadStore.sq:49`),
    so only an install older than 0.4 left one.
  - **Remove:** add a downloads migration that deletes the `eventId = ''` rows, then drop the tolerance. With
    the parked ledger rows gone too, delete `Stored.Empty` (see that entry).

### Phones last opened before 0.4 (app)
A phone installs updates nobody opens, so its databases can be older than every release it skipped. The version gate
never sees such a phone, and the request log only once it is opened. Builds 0.6 to 0.8 assumed none was left: such a
phone could neither receive nor share after the update (SNAPSYNC-83, one phone, December 2026).

- **What:**
  - `downloads.db`: the chain starts at v3 (`2.sqm`, `3.sqm`, `4.sqm` in
    `core/data/src/commonMain/sqldelight/download/`), what 0.1 to 0.3 created.
  - `ledger.db`: `11.sqm` first drops the upload rows a ledger older than v12 holds, which starts over.
- **Covered by:** `PreZeroFourUpdateTest` (both databases as 0.3 created them) and `AppUpdateIntegrationTest`'s
  downloads.db v3–v4 cases, over `OlderInstalls.kt`'s `DOWNLOADS_BASELINE` layer.
- **Unlock condition:** this section's, and no phone can be expected to still hold such a database. The request log
  cannot show that, so removing it accepts that a phone unopened since before 0.4 must reinstall.
- **Remove:** squash the downloads chain to its next baseline (the entry above names v7), drop `DROP TABLE IF EXISTS`
  from the ledger's baseline, and delete `PreZeroFourUpdateTest` and the layer.

### Leave without `?received` (api, optional)
- **What:** `api/src/routes/shared.ts` reads an absent `received` as "no", so a 0.4 leave always records `left`,
  never `done`. From the release built from phase 4.2 ("membership") on, no app sends it: a leave owes the backend
  only the event, and what this device received is reported by the end of a wake while it is still a member.
- **Value:** the default is harmless. Once the floor is at or above that release, the parameter can be dropped from
  `api/openapi.yaml` and `shared.ts` — optional.

## Re-enable encrypted creation

**Unlock condition:** the floor raise to 0.7 (above) is merged and deployed (decision record
`openspec/changes/archive/2026-11-09-seal-event-name`, D7). An encrypted event created from then on stores its name
only sealed, and its shared invite carries a `?n=` preview name.

**Order:** floor raise to 0.7 merged → this re-enable merged → the privacy claim (next section) merged → promote
that release. The floor can only reach 0.7 once every device runs 0.7, so encrypted creation comes back in a
release after 0.7.

### Shipped builds create encrypted events again (app + site + spec)
- **What:** 0.6 ships with encrypted creation switched off in production, so every invite it shares opens on 0.4
  (`openspec/changes/archive/2026-10-12-defer-encrypt-by-default`). Every encrypted-event path stays built and tested;
  only creation is off. A rig build already encrypts by default.
  - The production adapter sets say `NewEvents.PLAIN`: `app/ios/src/prod/.../ProdPlatformAdapters.kt`,
    `app/ios/extension/src/entries/.../ExtensionAdapters.kt` and `app/android/src/prod/.../ProdPlatformAdapters.kt`,
    pinned by `ShippedNewEventsTest`.
  - The KDoc of `BuildInfo.newEvents` (`core/ports`) and of `BuildLevers.newEvents` (`test/levers`).
  - The `invite-link` spec: "Every invite form opens in every future version" says every event this version creates
    is plain with the fragment form, and "Only the whole invite opens an event's photos" speaks of "an encrypted
    event".
  - The Privacy Policy in `site/src/pages/index.astro` ("What we process, and why", "Photos you share") lost its
    encryption paragraph.
  - `docs/storage.md` ("The encrypted file format"),
    `.claude/skills/rig-channel/SKILL.md` (`new-events=plain`), and the KDoc of
    `EncryptedEventIntegrationTest`.
- **Why:** 0.4 cannot open an encrypted event's invite, and the floor could not rise before the 0.6 promote.
- **Re-enable:** one OpenSpec change. It MODIFIES both `invite-link` requirements back: every event this version
  creates is encrypted, with the keyed path form as its QR code and shared link, and the scenario "A new event's
  invite carries its key" (re-point `EncryptedEventIntegrationTest`'s `@Verifies` to it). In the code:
  - the three production adapter sets say `NewEvents.ENCRYPTED`, with `ShippedNewEventsTest` and the KDoc;
  - reword the docs and the skill.
  - Put the policy paragraph back after "…deleted with the event (see below).", with `<version>` the release's own:
    > In an event created with SnapSync `<version>` or later, every photo is stored encrypted, with a key that exists
    > only on the phones in the event and in the event's invite link; our service is never given that key, so it
    > cannot open the stored photos. The one exception is an iPhone that uploads photos in the background through the
    > system's own photo uploader: there, each photo reaches our service unencrypted together with a key that opens
    > only that photo, and our service encrypts it as it arrives and keeps neither the key nor the unencrypted photo.
    > The event's name, and the name each photo had on its phone, are stored encrypted the same way. So that a chat
    > app can show the event's name in a link preview, the invite
    > link a member shares also carries the name readable; our service reads it there only to show that page or
    > preview, and keeps it in no record or log. The event's QR code does not carry it.
  - Staged here, not published, until this release: before it no shipped build seals a name
    (`openspec/changes/archive/2026-11-09-seal-event-name`, task 7.3;
    `openspec/changes/archive/2026-11-09-seal-file-names`).
- **Record:** `openspec/changes/archive/2026-10-12-defer-encrypt-by-default` (design D1–D5),
  `openspec/changes/archive/2026-10-08-encrypt-events-by-default`,
  `openspec/changes/archive/2026-11-09-seal-event-name` (design D7),
  `openspec/changes/archive/2026-11-09-seal-file-names` (design, Migration Plan).

### The delivery record's retention rises to 12 months (api + site + spec)
- **What:** the request log — the delivery record — is kept 30 days (`REQUEST_LOG_RETENTION_DAYS` in
  `api/src/request-log-store.ts`). 12 months is decided, but waits for encrypted creation: while shipped builds create
  plain events, a device id in the record ties to photos the operator could read (decision record
  `openspec/changes/archive/2026-11-11-delivery-record`, D11).
- **Raise it:** in the same release as the re-enable above, one OpenSpec change MODIFYING `privacy-security`'s "The
  service records how photos are delivered" (30 days → 12 months, and its scenario "The record outlives the event's
  photos"), with `REQUEST_LOG_RETENTION_DAYS`, the Privacy Policy's two mentions of 30 days in
  `site/src/pages/index.astro`, `docs/request-log.md` ("The request log") and `metadata/play/declarations.md`.
- **Record:** `openspec/changes/archive/2026-11-11-delivery-record` (design, D11).

## At the promote that re-enables encrypted creation

### The privacy claim on the site and the store listing (site + metadata)
- **What:** "Private by design" gains a concrete line, true on every upload path: photos are stored so only your
  group can open them. Wording rule: `metadata/messaging.md` (no "encrypted", "secure" or "safe").
  - the `privacy-story` section of `site/src/pages/index.astro`
  - `metadata/listing/en-US.json` (the description), which both stores render from at the promote
- **Why not earlier:** the site deploys on every merge, and before that release no shipped build creates an encrypted
  event (0.6 creates plain ones, `openspec/changes/archive/2026-10-12-defer-encrypt-by-default`). It stays untrue for
  the plain events 0.5 and 0.6 create until those are retired (below); accepted.
- **Ship:** merge just before dispatching that release's promote, after the floor and the re-enable above.
- **Record:** `openspec/changes/archive/2026-10-08-encrypt-events-by-default` (design D7).

## Once `MIN_APP_VERSION` ≥ 0.6

What 0.5 still needs. It unlocks with the floor raise to 0.7 (above).

0.6 is the first release that carries the shared database's records (`13.sqm`), the first that stopped events
closing (`back-dated-events`: open-until dates; the app never leaves an event on its own), and the first built from
`remove-event-device-cap` (`Event.capacity` optional), so every entry below unlocks here.

### Header-less download redirects (api)
- **What:** the version gate lets the download redirect through with no `x-snapsync-app-version` header.
  - `api/src/app.ts`, the version gate: `isDownloadRedirect` (`api/src/route-security.ts`).
- **Why:** builds before 0.6 hand the redirect to the OS download services without the header. From 0.6 the app
  sends it on every request, downloads included (`api/openapi.yaml`, `downloadResource`).
- **Remove:** drop the `isDownloadRedirect` exemption from the version gate, and `isDownloadRedirect` with it.
  `api/test/union-read.test.ts` (the download redirect) gains the header on its redirect requests.

### Legacy homes of the shared records (app)
- **What:** an updated device holds the records the app and the extension share in their pre-database homes. The app
  copies each into `ledger.db` once, at its first open, and deletes it; the extension pauses until it has.
  - `core/data/.../legacy/`: the copy (`LegacyRecords` and its per-source copies `LegacyMembershipCopy`,
    `LegacyTextCopy`, `LegacyAlbumCopy`, `LegacyChecksCopy`, `LegacyHomes`) — `eventconfig.json`,
    `device-manifest/last-uploaded.json`, `membership/pending-leaves.txt`, the Preferences keys
    `app.snapsync.album.map` / `.filled` and `app.snapsync.check.*`.
  - `SharedDatabase.readiness`, the `legacyImport` table (`13.sqm`, `LegacyImport.sq`), and the
    membership read's "still in its legacy file" answer (`MembershipRepository.read`, `core/data/.../membership/`).
  - `UploadPause.LEGACY_RECORDS` and its check at the head of `UploadGateRead.read` (`core/data/.../upload/`).
  - `PushRegistrationRecord.legacy` / `moved` (`core/data/.../push/`: `push-registration/last-registered.txt` into the
    Preferences key) and its `files` parameter.
  - `LegacyMembershipText`, `LegacyManifestText`, `LegacyLeavesText` and `LegacyAlbumText` (`core/format/`, the 0.4
    files' decoders and their values), read only by the copy; and `LegacyProgress` (`core/domain/.../store/`), read by
    the copy, by `readiness` and by the membership read.
- **Why:** a device that updated mid-event must keep its membership, its pending leaves and its albums — one the version
  gate refused too, which updates later.
- **Covered by:** `AppUpdateIntegrationTest`'s cases at ledger.db v12–v13: the extension waits
  (`UploadPause.LEGACY_RECORDS`) until the app's first open copies every record, then shares; nothing is shared twice,
  the album is kept, the pending leave reaches the backend. Their state is `OlderInstalls.kt`'s `writeLegacyRecords`
  (0.4's formats, each citing its source) and `forgetLegacyRecords` (what 0.6's copy left).
- **Remove:** `data/legacy/` and its tests (`LegacyRecordsTest`, `LegacyFailuresTest`, `LegacyFiles`);
  `SharedDatabase`'s `legacy` parameter (and the `LegacyCopy` interface and `NoLegacyCopy` beside it,
  `core/data/.../store/SharedDatabase.kt`), `readiness`; the pause reason and its gate branch; the membership read's
  legacy answer; the push record's legacy copy and its two tests; the four `Legacy…Text` decoders and their tests
  (`LegacyMembershipTextTest`, `LegacyRecordsTextTest`), `LegacyProgress`; `writeLegacyRecords`, `forgetLegacyRecords`
  and the `RECORDS_MOVED` layer in `OlderInstalls.kt`. Squash the ledger chain to a v14 baseline, or the update test's
  v12–v13 cases lose their membership. Add a migration that drops `legacyImport`. Then the `Files` adapter's not-found
  classification is no longer load-bearing for the leave decision (`FileAbsence.kt`, `docs/ios.md`,
  "Entitlements & Info.plist (the cross-process glue)").
- **Record:** this file's PR (phase 2b, "ports: sql + shared records").

### Derived `closedAt` for builds that predate open-until dates (api)
- **What:** events no longer close, but the event read still serves `closedAt`, because a build before 0.6 treats a
  non-null value as "closed" and leaves once it holds everything.
  - `api/src/routes/support.ts`: `closedForOldBuilds` — the stored stamp, else the open-until date once it has
    passed and everyone still in the event has shared everything.
  - `api/src/db.ts`: `sharedByEveryone`, read only by it; `memberCounts`' `final`, read only by those builds' waiting
    line.
  - `api/openapi.yaml`: `Event.closedAt` and `MemberCounts.final`.
- **Unlocks with the floor itself:** a build the gate refuses never reads `closedAt`, and every build that can still
  talk to the backend from 0.6 on reads `openUntil` and `members.waiting`, reports what it received, and ignores
  `closedAt`.
- **Why:** without it such a build would never leave a finished event, and its membership would hold the fast
  deletion back until the 3-day clock.
- **Remove:** `closedForOldBuilds` (serve the stored stamp, or drop the field with a `/api/v3`), `sharedByEveryone`,
  `MemberCounts.final`, and their tests in `api/test/completion.test.ts`.
- **Record:** `openspec/changes/archive/2026-10-12-back-dated-events` (design, D5).

### The event's `capacity` on the wire (api + app)
- **What:** every event body still carries `capacity`, as `CAPACITY_PLACEHOLDER` (`api/src/config.ts`). It
  carries no meaning, because an event admits any number of devices.
  - `api/openapi.yaml`, `Event`: `capacity` in `properties` (already not `required`).
  - `api/src/routes/support.ts`, `publicEvent`: overrides the row's value with the placeholder.
  - `adapter/generic/mock/src/commonMain/kotlin/app/snapsync/mock/BackendRouter.kt`, `onWire`:
    `BackendMock.CAPACITY_PLACEHOLDER`.
- **Why:** builds before 0.6 generate `Event.capacity` as a non-null property, so a body without it fails to decode
  on create and lookup. From 0.6 on it is nullable and nothing reads it. A build the gate refuses decodes no event,
  so this unlocks with the floor itself. Record:
  `openspec/changes/archive/2026-10-12-remove-event-device-cap` (design D4).
- **Remove:** drop `capacity` from `Event`'s `properties` in `openapi.yaml` and its override from `publicEvent`,
  and drop the mock's `CAPACITY_PLACEHOLDER` and its `onWire` field. `api/test/shared-routes.test.ts`
  re-expresses its key list and its two placeholder assertions. Then ship the column's removal below.

### The `events.capacity` column (api, its own deploy)
- **What:** `events.capacity` (`NOT NULL`) is still written on create, with `CAPACITY_PLACEHOLDER`, and read by
  nothing.
  - `api/src/db.ts`: `EventRow.capacity`, `readEvent`, `insertEvent`.
- **Why:** a failed deploy republishes the previous bundle, and that bundle's join reads the column and its
  create writes it. The large placeholder keeps that bundle's capacity gate admitting on events created
  since. Dropping the column in the same deploy that stopped reading it would break join and create on a
  rollback.
- **Unlock:** the wire entry above has shipped, so no rollback candidate reads the column.
- **Remove:** a migration dropping `events.capacity` (one migration per deploy; `docs/deployment.md`, "Schema
  migrations and their safety rules"). Remove `capacity` and `CAPACITY_PLACEHOLDER` from `db.ts`, `config.ts` and
  `shared.ts`. Drop `capacity` from the test fixtures that stamp it (`api/test/support/harness.ts` `EVENT`, and every
  `INSERT INTO events` naming it). Regenerate `schema.sql`. Update `docs/backend.md`, "Where state lives": the events
  table.

## Once no Android install predates the library-change job (0.7)

0.7 is the first release with `WakeJobService`. This unlocks with the floor raise to 0.7 (above).

### The library-change wake an older build left on WorkManager (app)
- **What:** `AndroidWake.forgetLegacyWatch` (`adapter/android/.../work/AndroidWake.kt`) cancels the unique WorkManager
  work `wake.LibraryChanged` whenever the library-change wake is armed or cancelled. `WakeWorker` still delivers a
  `LibraryChanged` id it is handed, so a leftover that fires before this build first arms still wakes the app.
- **Why:** builds up to 0.6 carried the library-change wake as WorkManager work, which an update leaves pending.
  This build carries it as its own JobScheduler job (`WakeJobService`). Without the cancel, the leftover would fire
  beside the job for the same photo. A WorkManager request is the OS's job queue, not a stored format, so
  `older-install.installedAt` has no layer for it: `AndroidLibraryWakeTest`, "arming the library-change wake
  withdraws the WorkManager request an older build left", enqueues an older build's request on the emulator and
  covers the cancel.
- **Remove:** delete `forgetLegacyWatch` and its two calls, that test, and this entry. `WakeWorker` then reads only
  the heartbeat, and may drop the id it no longer gets.

## Once every Android phone registers a Firebase installation id

### FCM messages addressed by `token` (api)
- **What:** `fcmBody` (`api/src/fcm.ts`) addresses every Android phone in the message's `token` field, which takes both
  a Firebase installation id and an FCM registration token. Google deprecates the field in favour of `fid`, which takes
  the id alone.
- **Why:** builds up to 0.8 register an FCM registration token. A later build registers the installation id, but on a
  phone whose Google Play services are older than version 26.12 the same call still hands it a token
  (read from the library, firebase-messaging 26.0.0), so the app cannot say which of the two it holds.
- **Unlock condition:** the floor is above 0.8, and Google has dropped that fallback from the messaging library — or
  has named the day `token` stops working, whichever is first.
- **Remove:** send `fid` instead of `token` in `fcmBody`, its comment, and its tests (`api/test/fcm.test.ts`).

## Once `MIN_APP_VERSION` ≥ 0.7

0.7 is the first release with `seal-file-names`. This unlocks with the floor raise to 0.7 (above): from then on every
build in use keys a photo by the name it holds, and puts no names in its manifest.

### The union's `key` and the manifest's `key`/`filename` (api + wire + mock)
- **What:** fields only builds before `seal-file-names` read or send.
  - The union's `key` (`<assetId>-<role>.<ext>`), still derived from the stored `filename`:
    `api/src/db.ts`, `unionRows` (`objectNameFor`, and `api/src/object-names.ts` itself); `api/src/routes/shared.ts`,
    the union's `key`; `UnionResource.key` in `api/openapi.yaml`; the mock's `storedKey` in `BackendRouter.union`.
    For an encrypted event it is meaningless (`.bin`, derived from a sealed name), which no such build meets once the
    floor passes it.
  - The manifest resource's optional `key` and `filename` in `api/openapi.yaml` (`ManifestResource`), which the
    service ignores, and `SeededAsset.asOlderBuilds` with its contract clause (`test/contracts`).
- **Why:** 0.5 and 0.6 key their download records by the union's `key`, and send both manifest fields as required.
- **Remove:** drop `key` from `UnionResource` and its derivation (with `object-names.ts` and its test), and
  `key`/`filename` from `ManifestResource`; regenerate the wire; drop the older-builds contract clause.
- **Record:** `openspec/changes/archive/2026-11-09-seal-file-names` (design D4, D5).

### Received resources of a role no build names (app)
- **What:** the two statements of downloads.db's `14.sqm` that judge a photo of such resources alone `UNIMPORTABLE`, and
  the `role IN ('primary', 'live')` its copy of `downloadResource` keeps. `ResourceRoleColumnAdapter`
  (`core/data/.../store/DomainColumnAdapters.kt`) reads a role column as total because of them.
- **Why:** builds up to 0.6 planned a received resource with whatever role text the event's union served. 0.7 is the
  first that refuses a role it cannot name, so an update from 0.6 or older may find such a row.
- **Covered by:** the update test's downloads.db v3–v5 cases, which hold one beside every resource still to download
  (`OlderInstalls.kt`, `resourcesOfAnUnknownRole`), and `DownloadMigrationTest`, v14 to v15.
- **Remove:** squash the downloads chain to a v15 baseline, which drops `14.sqm`; then delete
  `resourcesOfAnUnknownRole`, that migration test, and this entry. The adapter stays: this build writes only roles it
  names.

## Once `MIN_APP_VERSION` ≥ the release that re-enables encrypted creation, and no plain event is open

**Unlock condition:**
- the floor is at or above the release that re-enables encrypted creation (above) — 0.5 and 0.6 still create plain
  (unencrypted) events, and
- no open event is plain. Run against the database and expect `0`:
  ```sql
  SELECT count(*) FROM events WHERE key_id IS NULL AND closed_at IS NULL AND completed_at IS NULL;
  ```

**How to ship it:** its own OpenSpec change — every event a member meets is then encrypted, which touches
`join-event`, `event-site` and `privacy-security`.

### Plain events (api + app + site)
- **What:** everything that still creates, joins, uploads to, downloads from or shows an event without a key:
  - the rig's plain create: `BuildInfo.newEvents` with `NewEvents` (nothing is left to say), the adapters file's
    `new-events` line, `build.newEvents`, the tests that use it (`EncryptedEventIntegrationTest`,
    `PathFormLinkIntegrationTest`)
  - the api's keyless `POST /events` (`keyId` optional in `api/src/routes/shared.ts`, `key_id` NULL in
    `api/src/db.ts`) and the plain branch of `api/src/routes/encrypted-upload.ts`
  - the app's plain branches: `Encryption.Plain` (`openedBy`), `InviteLinkText.format`'s fragment form,
    `SealVerdict.Plain` and `Landing.Plain` for a plain event, `KeyPresence.NotNeeded` for a joined event
  - the event page's plain path (`site/src/pages/join.astro`, `encryptionOf`)
- **Remove:** require a key on create; refuse every keyless event in the app and on the page; drop the rig switch.
- **Keep forever:** the fragment-form decoder (a printed QR opens forever) — a plain invite then opens the
  incomplete-invite screen.
- **Record:** `openspec/changes/archive/2026-10-08-encrypt-events-by-default` (proposal, design Non-Goals).

## Once no encrypted event keeps a readable name

**Unlock condition:** no event row is encrypted with a readable name — the shape only rows written before
`seal-event-name` take (rig builds created them; a shipped build created none). Check with
`SELECT count(*) FROM events WHERE key_id IS NOT NULL AND name IS NOT NULL` (expect `0`), and no earlier than 30 days
plus the event lifetime after that change was deployed: the sweep drops every such row at its deadline, and a sealed
rename moves one to the sealed shape before then.

### Legacy readable names of encrypted events (api + app + mock)
- **What:** an encrypted event created before names were sealed keeps its name readable, and every reader still takes
  it.
  - `api/migrations/0017_sealed_event_meta.sql`: the third arm of the `events` CHECK (`key_id` + `name`, no
    `sealed_meta`); and `api/src/routes/shared.ts`, `renamedTo`: a legacy row taking a readable `name`.
  - `core/data/.../crypto/MetaCipher.kt`, `nameRead`: a served `name` read as the name whatever the event's
    encryption; `core/data/.../event/EventRename.kt`, `currentRecord`: a fresh record made from a readable name.
  - `adapter/generic/mock/.../BackendRouter.kt`, `change`: the legacy branch, as the real route's.
  - `api/src/routes/event-page.ts`, `shownName`: the row's own name winning for an encrypted event.
- **Why:** those events' members must keep seeing and renaming them, and a build that predates sealed names (0.6)
  still renames one readably until the floor passes it.
- **Remove:** a new migration rebuilding `events` with the CHECK's two remaining arms (encrypted ⇔ `sealed_meta`, plain
  ⇔ `name`); refuse a readable `name` for any encrypted row in `renamedTo` and the mock's `change`; in `nameRead`, read
  a served `name` only for a plain event; drop `currentRecord`'s readable branch and `shownName`'s encrypted case; and
  the `legacy` cases of `api/test/sealed-event-name.test.ts`, `sealed-meta-migration.test.ts` and `EventDirectoryTest`.
- **Record:** `openspec/changes/archive/2026-11-09-seal-event-name` (design D4).

## Once Kover filters Kotlin 2.5's dead `when` arm

**Unlock condition:** a Kover release whose coverage engine filters a call of `throwNoWhenBranchMatchedException`
([kotlinx-kover#845](https://github.com/Kotlin/kotlinx-kover/issues/845), proposed as
[intellij-coverage#68](https://github.com/JetBrains/intellij-coverage/pull/68)). Kover 0.9.11 does not. Nothing
fails when it arrives, so look at each Kover bump: `coverageZero` then prints no excused "dead when arm" any more.

### The dead `when` arm the coverage gates excuse themselves (build)
- **What:** Kotlin 2.5 ends an exhaustive `when` with a call of `throwNoWhenBranchMatchedException(subject)` in place of
  `new NoWhenBranchMatchedException`. Kover filters only the old form, so it counts the unreachable block as missed.
- **Where:** `DeadWhenArmGlue` and `DeadWhenArmGlueTest` in `build-logic`; its two uses in `CoveragePlugin` and
  `IntegrationCoverage`.
- **Remove:** delete both files and both uses, its bullet in `CoverageZero`'s KDoc, and its paragraph in
  `docs/build.md` ("Coverage"). Move `isNoWhenBranchCall` to `ComposeGlue`, which still needs it: the group calls
  around a composable's dead arm are Compose's. Re-measure that shape and `InvalidProgramStateGlue.onlyHopsInto`
  against the new Kover.
