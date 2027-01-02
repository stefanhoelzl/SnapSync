# Manifest and storage layout

The manifest, the stored bytes, resumable uploads, the encrypted file format and the files on the device. The tables and
routes are `docs/backend.md`.

None of these is a user contract. The manifest is re-derived from the ledger every pass, and a
re-upload after an app update is acceptable. They are still the data real devices and the backend hold
today. Change them knowingly: a renamed on-device identifier strands state in the field
(`RuntimeIdentityTest` is there to make that loud).

## The device manifest (wire format)

The body of `PUT /api/v2/events/<eventId>/devices/<deviceId>/manifest`, one full-state document per
(event, device), recorded relationally (no manifest object in storage):

```json
{ "deviceId": "<uuid>", "version": 42, "final": false,
  "assets": [ { "assetId": "<canonical AssetId>", "creationDate": "<ISO-8601>",
                "resources": [ { "role": "primary", "contentType": "image/heic" } ] } ] }
```

- **`assetId`** is the device's canonical `AssetId` (`docs/ports.md`, "The ports and the state"), sent and stored
  as it is. The iOS form is the PhotoKit identifier with `/` mapped to `_`; changing it would strand every stored row,
  object name and ledger key.
- **Roles** are platform-neutral: `primary` (exactly one: the original still or video) and `live`
  (at most one: a Live Photo's paired video). Originals only, never edits. Image vs video is carried by
  `contentType`.
- **It declares intent, not completion.** It projects the upload ledger's rows **whatever their
  upload state** (a failed upload is still owed), filtered only by the membership's one selection
  policy. The union's role-set comparison is what hides an incomplete asset.
- The projection applies no filter of its own. Date bounds apply at projection, so a narrow or widen changes the
  manifest without re-uploading. Origin exclusions (screenshots, and so on) apply before a ledger row exists, so an
  excluded photo never reaches any manifest — and only to a library walk: a partial grant's selection is judged by the
  range and echo suppression alone (inside `SelectionPolicy.admit`, by the case of the read, `Walked` or `Selected`).
  A row carries no origin facts, so the projection cannot re-apply them; a full walk that sees a recorded photo and
  refuses it for what it is (a screenshot shared under a partial grant, after access widens) deletes its row, as it
  would a deleted photo's (`changes/archive/2026-10-15-limited-selection-decides`, D2). A bare row (loaded at join
  from the file listing, no capture date yet) is excluded fail-closed by the policy until a walk backfills it. Every
  walk backfills every bare row it covers.
- **Deletion and de-selection** remove ledger rows on the next authoritative walk, so that pass's
  manifest retracts the asset, even if its upload is in flight. Under a partial grant, a read selection
  snapshot counts as an authoritative walk.
- **An empty manifest is valid and published.** A manifest is **suppressed** (the previous one stays) whenever the
  pass cannot trust the ledger — its gate stopped it, or `PublishManifest` could not read the rows. Suppression and
  "empty" are logged differently.
- **Writer**: `PublishManifest` (`application/sharing`), the step a pass's walk ends with (`WalkAndPublish`, the
  extension's `ExtensionUploads`), in whichever process runs it (app on every iOS version, the extension on iOS
  26.1+), carrying the `version` the pass's gate read first. Two concurrent publishes are ordered by `version` (the
  ledger's manifest counter, which advances on any change that could alter the projection, including a
  reconfigure save, a join — the backend's join forgets the version and `final` — and the join-time load). A pass
  skips the publish only when event id, version and snapshot all match the last **successful** write (the shared
  database's `uploadedManifest`, which never moves to an older version of its event). A refused (older) publish counts
  as published.
- **Settling is evidence** (`changes/settling-needs-a-real-look`): `final` is set only from `SettledShare`, minted by
  `ShareDeclaration.of` from a look that succeeded and began after the member's own range ended, or from a policy that
  shares nothing. Once the range has ended and a settled share was sent, a publish whose look proves nothing (it could
  not read, or began earlier) is skipped rather than sent as sharing, which would only take the settlement back. The end
  of a wake (`SettleShare`) walks and publishes while no settled share was sent. Under a partial grant the selection
  the app holds is the look: its observer keeps it current, so a read of it is as of now — as a walk the memo answers
  is, the library being unchanged since.
- The job-creation limit never withholds the manifest.

## Byte store (bunny Storage zone)

```
files/<eventId>/<sha256>                          one object per resource of an event; the name is the hex
                                                  SHA-256 of "<eventId>/<deviceId>/<assetId>/<role>"
                                                  (`eventBytePath`), so a re-upload overwrites it and one
                                                  photo in two events has two unrelated names. Deleted as
                                                  one folder by the sweep
files/<eventId>/<sha256>.tail-<claim>             what a dropped resumable upload received past its last
                                                  stored part; deleted once used, or with the folder
site/index.html · site/join/index.html · site/_astro/*   the Astro build (mirror-deployed, public)
```

Keys are percent-encoded per segment, so they stay flat. The storage `host` must be the zone's **main**
region (read-after-write). Replicas are asynchronous. There is exactly one zone (`snap-sync-dev`),
shared with real users. **Never add a whole-zone reset.** Clean up targeted only.

Besides objects, the zone holds **open S3 multipart uploads** — the parts of resources still uploading. They
are not objects: no listing shows them and a folder's recursive DELETE leaves them behind (measured), and
completing one afterwards puts its object back. So the sweep aborts the open uploads of every event that no
longer lives (`ListMultipartUploads` on `files/`) before it deletes folders.

## Resumable uploads

On a slow link the pull zone ends a request after 60 s without progress, and a retry that starts again from byte 0 may
never finish (Bugsink SNAPSYNC-54: one video retried seven times, 40 MB sent, nothing kept). So the byte route keeps
what arrives (`api/src/routes/resumable-upload.ts`, `api/src/s3.ts`):

- **Parts.** The body is cut into parts of `max(5 MiB, size ÷ 40)` (S3's floor; about 40 parts at most,
  since each part is an edge subrequest), and each full part is stored as an S3 multipart part as soon as it
  fills, one in flight while the next fills. A body under one part is one plain write. Complete joins them
  (~2.3 s, measured) and only then is the resource recorded.
- **The session** lives on the resource's row (migration 0015): `landed_at` (NULL while a first upload is
  under way — such a row is in no union, listing or completeness check, the `landed()` filter in `db.ts`), the
  declared SHA-256 and size, the S3 upload id, the part size, the tail, and the **claim** of the request
  writing it. Only a request that declares its file's SHA-256 (`x-snapsync-sha256`) has one; an older build's
  or the PhotoKit extension's upload is stored the same way but keeps nothing when it drops.
- **The tail.** When the client drops, the script keeps running (≥10 s, measured) and writes what it received
  past the last stored part as `<path>.tail-<claim>`. It counts only while it starts where the stored parts
  end, so the offset never overstates what is there.
- **The retry** asks `GET …/upload` first — the device cannot know: after a network cut its own count runs
  0.7–1.1 MB ahead of what arrived (its socket buffer, at every speed, measured) — and sends the rest as a
  partial PUT. A newer request for the same bytes claims the row; every later write of the older one is
  conditional on the claim, so it stops and lands nothing. Bytes whose row is gone when they complete (the member
  left, the event was completed or deleted) are deleted again.
- **The app** (`data/upload`'s `SessionTier`, `FileUploads`): a platform that uploads from a FILE (the iOS app's
  URLSession; Android for an encrypted event, sealed into a file) declares each staged file's SHA-256, hashed once as
  it is staged (`Crypto.sha256`, `StagedDigests`) and kept beside it (`<staged>.sha256`). A FAILED upload keeps both,
  and the staging sweep (`StagingSweep`) spares them while the file's upload row still needs it. The retry asks
  `Routes.UploadState` (`UploadStandings`, over the `BackendGateway`) and creates the transfer with
  `TransferSource.File(path, from)` and `Content-Range`; a fresh upload never asks. Bytes the backend already holds
  are finished by resending the last one. The platform sends the rest: iOS copies it into a file of its own in Caches
  (a background session uploads only whole files), Android skips to it. The PhotoKit extension and Android in a plain
  event send the library's own bytes and restart from byte 0. ⚠️ A photo edited in place between a failed attempt and
  its retry resumes the pre-edit bytes (Android, encrypted events only): the kept staged file is not checked against
  the library.
- **What the delivery record keeps of it** (`docs/request-log.md`, "The request log"): each attempt's `kind`
  (`fresh`/`resume`), `from` and `size`, and the probe's `offset` — what a drop kept. Attempts per photo and the bytes
  sent twice are joins over those records; a restart from byte 0 is a second `fresh` attempt for the same path.
- **Why the wire looks like this:** URLSession's own resumable uploads (the IETF resumable-upload draft)
  need a `104` interim response and `HEAD`, and the pull zone forwards neither — it drops 1xx and sends a
  HEAD to the origin as a GET (measured, bunny ticket open). So the status read is a GET on its own path
  (GET on the upload's path is the download redirect), the resume a standard partial PUT, and the answer
  carries the draft's `Upload-Offset`. An early answer is impossible too: a reply sent before the body ends
  reaches the client as a `502`, so a `409` comes after the body was read.

## The encrypted file format

The stored bytes of an **encrypted** event's resource. An event is encrypted when it was created with a key; the
key travels only inside the invite link's fragment and the server holds nothing but its `key_id`. A shipped build
creates PLAIN events for now (every build from 0.5 reads encrypted ones), so every invite it shares opens on 0.4; a rig
build creates encrypted events by default and can still create a plain one. Encrypted creation returns to shipped
builds once the minimum app version is 0.5 (`PENDING_CLEANUPS.md`, "Re-enable encrypted creation"), and a later change
retires plain events.

```
prefix    version (1 byte, 0x01) ‖ key id (8 bytes)                       SnapSync's own
header    header length (1 byte, 40) ‖ salt (32 bytes) ‖ nonce prefix (7)   ┐ Google Tink's
segments  AES-256-GCM, 64 KiB ciphertext each (the first shorter by the     │ AesGcmHkdfStreaming
          header, the last shorter still); nonce = nonce prefix ‖           │ (HmacSha256, 32, 65536, 0),
          segment number (u32 BE) ‖ last (0|1)                              ┘ byte for byte
```

- **Segment key** = HKDF-SHA256(event key, salt, `snapsync/v1/<eventId>/<deviceId>/<assetId>/<role>`): a file
  moved to another event, device, asset or role fails to authenticate.
- **Key id** = HKDF-SHA256(event key, no salt, `snapsync/key-id/v1`), first 8 bytes: what the event row holds.
- **The last-segment flag** makes a truncation at a segment boundary fail, and a decryption writes nothing until
  every segment authenticated.
- **Reference vectors**: `test/vectors/encrypted-file.json`, regenerated by `scripts/encrypted-file-vectors.py`
  (an implementation independent of both halves). Plain events' bytes are raw, with no prefix.

**The sealed metadata record** (decision record `changes/seal-event-name`): what an encrypted event row holds of the
event's own description — today its name — instead of the readable `name` column. It is an encrypted record, not
AEAD associated data (which would be authenticated but readable).

```
envelope  version (1 byte, 0x01) ‖ nonce (12 bytes, random per seal) ‖ AES-256-GCM ciphertext ‖ tag (16 bytes),
          unpadded base64url — the same text on the wire (`sealedMeta`) and in the column; at most 1 KiB of text
key       HKDF-SHA256(event key, no salt, "snapsync/meta/v1"), 32 bytes; GCM carries no associated data
plaintext a UTF-8 JSON object, today {"name": "…"}
```

- **The binding is the derivation's label**, as a file's is its HKDF info. The key id needs none of its own: it is
  derived from the very key the record opens under.
- **The JSON grows by adding keys only.** A reader ignores the keys it does not know, and a re-seal keeps them
  (`MetaRecord.named`), so a newer build's field survives a rename by an older one. A change that is not additive is
  a new version byte, never a version key inside the JSON.
- **A photo's file name** in an encrypted event is the same envelope and record (decision record
  `changes/seal-file-names`), under a key derived PER PHOTO — `HKDF-SHA256(event key, no salt,
  "snapsync/file-name/v1/<eventId>/<deviceId>/<assetId>/<role>")` — so a record moved onto another photo opens under
  no key there. It travels where the readable name does in a plain event — the upload's `?filename=`, then
  `resources.filename`, the union's and the web list's `filename` — so in an encrypted event `filename` is always a
  sealed record: the uploader seals it (`UploadRequests`, from the upload's `SealOrder`), the edge checks its shape
  (`admitFilename`), and the readers open it with the joined event's key (`ServedNames`, for `EventUnion` and
  `DeviceListing`; the event page's `openedNames`). A photo whose name does not open is never received and is left
  out of the zip. Each phone derives a resource's key (`<assetId>-<role>.<ext>`) from the readable name it holds; the
  union's `key` is kept only for builds before that change (`PENDING_CLEANUPS.md`).
- **Halves**: `SealedMetaFormat` (`:core:format`, the layout) and `MetaCipher` and `FileNameCipher` over their shared
  `SealedRecords` (`data/crypto`, over the `Crypto` port); `api/src/sealed-meta.ts` (the edge only checks an
  envelope's shape, `envelopeShape`; the event page opens it).
- **Reference vectors**: `test/vectors/sealed-meta.json`, regenerated by `scripts/sealed-meta-vectors.py`, held by
  `SealedMetaFormatTest` (JVM, over the real JCA) and `api/test/sealed-meta.test.ts`.

**Where each step runs in the app** (the core's layers, over the `Crypto`, `SecureStore` and `Files` ports):

- **The key** is the domain's `EventKey`, a secret type: its bytes are read only behind `@KeyMaterial` (its text form
  `EventKeyText`, its id's derivation `EventKeyIds`, the cipher) and made from bytes only behind `@MakesEventKey`
  (`EventKeyText`, `EventKeyIds.mint`); `IdentifiedKey` is the evidence that its id was derived. A new event's key is
  minted by the creating device (`NewEventKeys`, where `BuildInfo.newEvents` says `ENCRYPTED` — every shipped build says
  `PLAIN` until encrypted creation is re-enabled (`ShippedNewEventsTest`); a rig build says it unless its launch chose
  `new-events=plain`),
  sent as its id alone (`POST /events {keyId}`), and kept on every member's device by `EventKeyStore` in the secure
  store's shared slot `EncryptionSlots.EVENT_KEY` — kept by the join (its `KeptKey` is what `EnrollDevice` requires),
  forgotten with the evidence that it may be: a leave (`LeftMembership`), a sweep of a failed leave's leftovers
  (`ConfirmedNotJoined`). Its `state` (`KeyRead`: kept · absent · invalid — something
  that is no key, warned once — · unreadable) is re-read at every entry, as the membership is. The event row holds
  only its `Encryption` (`Plain | Encrypted(keyId)`).
- **The link decides, never the backend** (`Encryption.openedBy`, asked by the join screen's lookup and again by
  `EnrollDevice`): a link whose `#k=` does not name the event's `key_id`, or that lacks one for an encrypted event,
  never enrols — the gate shows `JoinPhase.WrongLink` at load, and the commit refuses it again. An invite for an
  encrypted event is the path form `/join/<id>#k=…`; a plain event's stays the fragment form every installed build
  reads.
- **A lost key** (`KeyPresence.of` → `Lost`: the event is encrypted and the slot holds no key of its id — an
  unencrypted backup restored onto a new phone, an invalidated Android Keystore key) stops both directions at their
  admission: the upload pass's gate answers `UploadGate.Withheld` in the app and the extension alike (nothing walked,
  staged or published), and no plan starts a download (`ReceivingVerdict.KeyLost` mints no `ReceivingMembership`, and
  unlike `ReceivingVerdict.SharesOnly` it never reads as "nothing to receive"). A store that cannot be read is
  `Unknown`, never `Lost`, so a locked wake runs as before and withholds at the seal. The query's
  `EventKeyQuery.presence` is the joined screen's `SyncHealth.KeyLost`, and its held key the invite's — one read, so
  the screen never offers an invite without its key: `Layer.Joined.inviteUrl` is `null` while an encrypted event's key
  cannot be read (lost or locked), which hides Share and QR. Reopening the joined event's whole invite restores it in
  place: the screen's same-event rung requests `UserCommands.restoreKey`, `OnKeyRestoreRequested` runs
  `RestoreEventKey` (a `RestoreVerdict`: only the event's own key, only while it is lost), answers on
  `MembershipStatuses.restore`, and then the foreground's work resumes.
- **The files** (`FileCipher`, data): sealed and opened a segment at a time, each bound to its `FileBinding`; the
  file and nonce keys the port is handed are of the format's lengths, checked where they are built.
- **Uploads** (`UploadSealing` inside `SessionTier` and `OsQueueTier`): a `SealVerdict` judged for the event
  the upload goes to (`sealFor(event, asset, role)`), so a pass that outlived its membership — a leave or a switch
  mid-pass — seals nothing and sends nothing. The app's session (`TransferSession`: the iOS app's `URLSession`,
  Android's — which takes a file too) exports, seals into the staged file and deletes the export at once; the OS's
  queue (`OsUploadQueue`, PhotoKit), which sends the library's own bytes, carries `x-snapsync-file-key` +
  `x-snapsync-file-head` for that one file (`EdgeSeal`) and the edge seals it. A key that is unreadable, absent or not
  the event's withholds the job — never plaintext.
- **Downloads** (`DownloadOpening`, asked by `RecordStaged`): an `OpenVerdict` over the joined event and the event the
  transfer fetched for; the finished file is adopted beside its staging path (`Landing.Sealed`) and opened into it off
  the delegate queue; only a fully authenticated file is staged. One that does not open is discarded and downloaded
  again by the next plan, and its fourth consecutive failure (`OpenFailures`) is reported once at `Error` (the
  crash channel).
- **No key reaches a log or a report** by type, not by scrub: an event key prints masked (`EventKey`), an invite's
  text prints masked (`InviteText`, `ShownInvite` — only what shows or shares it reads it, `OptInPinsTest`), and
  `LinkReading` logs what a link opened, never its text.
- **The event page** (`site/src/lib/event-key.ts`, over the edge's own `api/src/encrypted-file.ts`) reads the key
  from its address's `#k=`, checks it against the event's `keyId` before fetching anything, and opens each file of
  the zip in the browser; without the whole invite it says so and offers nothing. The page is served with a
  `Content-Security-Policy` (`eventPagePolicy`) that runs only the site's own scripts and talks only to this origin
  and the storage host. Google Play's install referrer carries the key too (`v=3&d=…&k=…`, appended only once the
  page checked the key against the event; `InviteLinkText.fromInstallReferrer` answers the keyed path form), so an
  Android install from the page opens the whole invite. A build before 0.6 reads such a referrer as an organic
  install.

## On-device layout (iOS)

App Group `group.app.snapsync`, shared by the app and the extension, at the default data-protection
class (readable after first unlock; see `DataProtectionEntitlementTest`):

| path / key | what | owner |
|---|---|---|
| `ledger.db` | the shared database (SQLDelight, `SharedDatabase`): the upload ledger — the membership's share set + manifest version; every row names its event and every read is scoped to the joined one, so another event's rows are inert until the next join purges them — and the records both processes share: the membership (`membership`; no row **is** "left the event"), the uploaded manifest (`uploadedManifest`: event id, version, snapshot), the pending leaves, the event albums (album + filled mark per event) and the event checks. Either process opens it read-write and migrates it; the app copies the records' legacy homes into it at its first open after the update, and the extension pauses until it has (`LegacyRecords`) | the upload rows (`OwnUploadRows`, `WalkRecord`, `RowTransitions`, `UploadRowsReset`, `UploadProgress`), `MembershipRepository`, `ManifestRecord`, `PendingLeaves`, `AlbumMap`, `EventCheckRecord` over `IosDatabases` |
| `downloads.db` | the download store: one record per received photo (its state and import marker, across events), which event's union each photo belongs to (`eventRef`, purged at the next join), which membership's received photos have been recognised (`recognised`, purged with `eventRef`), and each planned resource with the event whose bytes it fetches. The app writes and migrates it; the extension opens it read-only. It dies with the app; a join rebuilds its imported rows from the SnapSync mark each received photo's library name carries (`ReceivedPhotoName`, `RecognizeReceivedPhotos`), which is a second record, never the store's replacement | `DownloadStore` / `ReceivedPhotosReader` over `IosDatabases` |
| `upload-staging/` | bytes staged for the app's background `URLSession` uploads, each at a path that is a function of its key, with its `.sha256` digest beside it | `StagedFiles`, `StagedDigests`, `StagingSweep` over `IosFiles` |
| `download-staging/` | downloaded bytes awaiting import, under `<eventId>/<sourceDeviceId>/` (a transfer an earlier build started stages without the event folder). The download store keeps each path **relative** to the container (schema 4 rewrote the absolute ones) | `StagingArea` over `IosFiles` |
| `ext-debug.log` (+ `.1`) | the extension's verbatim log (the app's is `Documents/debug.log` in its own container) | log writers; read by `DeviceLogTails` |
| defaults `app.snapsync.settings.mobileData` | the device's mobile-data choice | `MobileDataStore` over `IosPreferences` (`AndroidPreferences` on Android) |
| defaults `app.snapsync.push.lastRegistered` | the last push registration the backend accepted (token, env, device id); dies with the install, so a reinstall publishes | `PushRegistrationRecord` over `IosPreferences` |
| legacy: `eventconfig.json`, `device-manifest/last-uploaded.json`, `membership/pending-leaves.txt`, `push-registration/last-registered.txt`, defaults `app.snapsync.album.map` / `.filled` / `app.snapsync.check.*` | where the shared records lived before they moved; an updated device's app copies each once and deletes it (`PENDING_CLEANUPS.md`) | `LegacyRecords`, `PushRegistrationRecord` |

Keychain (only in `:adapter:ios:ext-safe`, as `IosSecureStore`; every item is readable after first unlock). Every item
is a `SecureSlot` in its owner's slots object (`TrustSlots`, `EncryptionSlots`); `shared = true` names the access
group, `false` searches unscoped:

| (service, account) | what | access group |
|---|---|---|
| (`app.snapsync.deviceid`, `deviceid`) | the per-install device id | shared group `<TEAM_ID>.<group>`, cross-checked against both signing entitlements |
| (`app.snapsync.attest`, `token`), (`app.snapsync.attest`, `keyid`) | device token, App Attest key id | unscoped (pinned set) |

`simulator.entitlements` carries the App Group only and **must not** declare `keychain-access-groups`,
because that makes an ad-hoc simulator build unlaunchable.

OS-registered identifiers: the heartbeat's two BGTasks — `app.snapsync.upload.heartbeat` (busy, a processing task) and
`app.snapsync.heartbeat.idle` (idle, an app refresh) — (Kotlin and `Info.plist` must agree: `RuntimeIdentityTest`
asserts `BGTaskSchedulerPermittedIdentifiers` lists **exactly** the pinned set, the wake adapter registers exactly
that set in its `inbound`, and the Swift shell registers none, so a retired id such as
`app.snapsync.download.backstop` left in the plist fails the build); background `URLSession`s
`app.snapsync.upload.session` and `app.snapsync.download.bg` (the OS reattaches transfers by these); framework base
names `SnapSyncKit` and `SnapSyncUploadKit`. The pinned inventory, including retired names kept for recognition, is
`DOCUMENTED_INVENTORY` in `RuntimeIdentityTest`.
