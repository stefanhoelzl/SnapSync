# Backend (`api/`)

The api: its state, its pipeline, its HTTP interface, its code and its tests. What it logs is `docs/request-log.md`, how
it is configured and deployed is `docs/deployment.md`, and the formats it stores are `docs/storage.md`.

A **streaming proxy** in Deno/TypeScript with **Hono** on **bunny Edge Scripting**. The device-facing
origin is `snapsync.stho.net`, a CNAME in our Bunny DNS zone to the pull zone that fronts the script.
Owning the name means a runtime swap is a DNS repoint, never an iOS build. It mints events, streams
upload bytes into a bunny native Storage zone, records facts in a relational store (bunny Database,
libsql), and serves listings. Downloads are **presigned S3 GET URLs** fetched straight from bunny's S3
endpoint (no proxy, no on-device SigV4). bunny is load-bearing: there is no standby, and the client
retries forever, so an outage delays uploads but loses none.

> A CDN pull zone sits between every device and the script. Anything the device relies on must hold
> **as observed through the pull zone**. The pull zone may answer `OPTIONS` itself, and it caches on
> the origin's `Cache-Control`. That is why listings send `no-store, no-cache, max-age=0` (bunny
> documents `no-cache`).

**The HTTP API is not a user contract.** It is bounded by the minimum app version (`426`, below),
and each version is frozen only while builds that speak it are served. Only `/api/v2` is served: every device runs 0.4
or later. `/api/v2` is frozen for **compatible changes only** since 0.4, its first App Store build: an addition 0.4
ignores (a new route, a new optional response field) is fine, and anything 0.4 would misread is breaking. A breaking
change goes to `/api/v3`, or ships with a deliberate `MIN_APP_VERSION` bump that sends 0.4 to the update notice.
`v2.test.ts`'s existing tests must pass unedited; new ones may be added.

## Where state lives

**The database holds the facts. Storage holds the bytes.** Every row is **rebuildable** by a device
round-trip (a manifest republish or a re-attestation), and no user-visible fact exists only in the
database. That is what makes the platform's public-preview limits acceptable (1 GB per database, a
10 s data-loss window on failover, 32,766 bound parameters per statement). One gap is stated: under v2,
a lost `resources` row is repaired only by a re-upload, which happens only if the device does not
believe the upload landed.

```
events        id, name? (NULL exactly for a sealed event, migration 0017), created_at, starts_at, ends_at,
              capacity (a placeholder nothing reads), lifetime_seconds,
              closed_at?, completed_at?, last_landed_at?, zone? (migration 0009),
              key_id? (migration 0011: an encrypted event's key id; NULL = plain),
              open_until? (migration 0014: backfilled; NULL only for a row the previous bundle wrote),
              sealed_meta? (migration 0017: an encrypted event's sealed metadata record; CHECK: plain = name only,
              sealed = key_id + sealed_meta, legacy encrypted = key_id + name)
memberships   (event_id -> events CASCADE, device_id), state in {sharing, settled, done, left} (CHECK),
              joined_at, manifest_version?, received_position? (migration 0014), receives_nothing (0016)
event_assets  (event_id, device_id -> memberships CASCADE), asset_id, creation_date, roles (JSON array)
              + index (device_id, asset_id)
resources     (event_id, device_id -> memberships CASCADE), asset_id, role, path (the full storage
              path), content_type, filename, landed_at? (NULL: under way, migration 0015), sha256?,
              the upload under way (all nullable): upload_id, upload_sha256, upload_size, upload_part_size,
              tail_key, tail_start, tail_bytes, claim;
              PK (event_id, device_id, asset_id, role) (migration 0010)
devices       device_id, created_at, attest_* (NOT NULL; attest_platform ios|android, what proved the
              key), push_* (nullable together)
union_log     seq AUTOINCREMENT, (event_id -> events CASCADE), kind = gained, device_id?, asset_id?
              + index (event_id, seq)
```

The generated snapshot is `api/schema.sql` (section "Database" below).

- **Existence is a row.** An event exists iff its `events` row does. No route deletes on touch, and
  only the nightly sweep deletes. So a `404` is a real deletion, and a client may use it as a witness
  that the event is gone — past its own deadline, the app marks the membership deleted and keeps it. A **completed**
  event (below) keeps its row until its deadline precisely so it can answer "completed" instead of `404`.
- **Completion, with no close** (`changes/early-event-completion`, `changes/back-dated-events`). Every event is **open
  until** a date fixed at its create (`open_until`): its range end, or — for an event created after its end — the date
  its host chose, at most the window maximum after the later of the end and now. Once the member's own range has ended
  and its device has looked at what it shares since then (or shares nothing, so has nothing to look at) the device
  publishes its manifest with `final: true` — its membership becomes `settled`; the bytes may still be uploading — and
  reports the union position up to which it holds every photo of the others (`PUT …/received`, monotonic,
  `received_position`) — a share-only device says instead, at once and whenever, that it receives nothing
  (`receivesNothing`, `receives_nothing`; any later report without it clears it). Nothing closes and nothing is
  stamped: a member is **done** when it is `settled`, every role it declares has landed and it receives nothing or its
  `received_position` reaches the event's union head; an event is **finished** when it is past `open_until`, someone
  joined it, and every member still in it is done. Both are SQL predicates in `src/db.ts`, read on every use (the
  sweep, the event read), so a late join, a new own photo or another member's gain makes them false again by itself.
  Joining, renaming and changing an asset set keep working until the photos are deleted. A completed event refuses a
  join, a rename and a manifest (`410 {error:"closed"}`); the event read serves builds that predate open-until dates a
  **derived** `closedAt` — the stored stamp, else `open_until` once it has passed and every member still in it has
  shared everything — which is when such a build may leave without missing a photo (`PENDING_CLEANUPS.md`). A leave is
  recorded before it is sent (`PendingLeaves`) and re-sent by every wake until the backend confirms it — which is what
  makes EMPTY dependable. The byte route stamps `last_landed_at`; the **clock** is
  `max(open_until, last joined_at, last_landed_at) + 3 days`.
- **The host's zone is a label, beside the instants** (migration 0009). `starts_at`/`ends_at` stay canonical
  `…Z` instants, because they are compared lexicographically as capture cutoffs and installed apps parse that
  shape. `zone` is the host's IANA name (`Europe/Berlin`), sent with the create, which only the event page
  reads, to name the dates as the host chose them. An absent or unusable zone stores NULL (rendered in UTC)
  and never refuses the create; it is never on the wire.
- **Membership is one state column** (migration 0008), never inferred from objects: `sharing` (joined,
  not settled), `settled` (its last publish declared its share settled; it follows each
  publish both ways), `done` (left having everything: settled, every declared role landed, and the
  device's `?received=true` — it holds every photo of the others), `left` (left with anything missing).
  `sharing`/`settled` are PRESENT (pushed, counted in the waiting line, they hold an event unfinished);
  `done`/`left` are GONE, and are told apart for observability only — nothing decides on the difference.
  A manual leave and the app's own leave are the same request. A gone member's assets stay in the
  union; a join puts any state back to `sharing`.
- **A resource belongs to one event** (migration 0010, `changes/per-event-storage-layout`): a child of its membership,
  so completion and a dropped event take it. Its `path` is where the bytes are — `files/<eventId>/<sha256>` — and
  every reader follows it; none composes a layout. A photo in two events is two resources and two objects. The wire's
  `key` (`<assetId>-<role>.<ext>`, the union's) is derived from `asset_id`/`role`/`filename` (`objectNameFor`), so
  installed clients see the string they always did. It hangs off the membership, not `event_assets`: a publish deletes
  and re-inserts those, and a byte may land before its declaration.
- **`landed_at` is the upload record** (migration 0015): NULL while a first upload is under way, and the backend
  records only bytes it watched arrive. "Pending" = declared by a manifest with no landed `resources` row.
- **The union log is what makes a union read incremental** (`changes/incremental-union`). Its `seq` is
  the cursor a client reads from. A `gained` row is written exactly where the server already learns that
  the union gained an asset, which is also where the push fires: the v2 byte route (the events
  `eventsCompletedBy` answered, committed in ONE batch with the `resources` row) and the v2 publish (the
  `gained` set of `publishUnionChanges`, inside the publish batch under its version and closed-event
  gates). A delta is the `gained` rows past the cursor, put through the union's own
  declaration and completeness filter. What a publish withdraws and who read the union are the delivery
  record's (`withdrawn=`, `reader=`; `docs/request-log.md`, "The request log"), never rows here: nothing would read them
  (migration 0018). The log is deleted when an event completes (with the photos, capability `privacy-security`), and
  cascades with the event row. Assets a v1 build wrote before v1's retirement are in no `gained` row; they reach readers
  through full reads.
- **A `devices` row exists iff the device attested.** Push registration is an `UPDATE` and never
  creates a row.
- **Bounds** (policy in `deployments/components/policy.json`): capture window `[startsAt, endsAt]` of
  at most 30 days, which bounds uploads only and closes nothing. Lifetime `lifetime_seconds` (30 days)
  is stamped as a duration. The delete-by is derived per read as the earlier of `max(createdAt, openUntil) +
  lifetime` and `max(createdAt, startsAt) + eventStorageMaxSeconds` (60 days, read live, never stamped)
  (`src/lifecycle.ts`, shared with the sweep): 30 days after the event stops being open, so a 30-day event is not
  cut off on its last day and a back-dated one is not born expired — but never more than 60 days after it starts,
  so a long event kept open long does not hold its photos 30 days past its open-until date
  (`changes/open-until-for-every-event`, D7). An event admits any number of devices; the
  `capacity` column is a placeholder kept for a rollback and for released apps (`PENDING_CLEANUPS.md`). What
  grows with the member count is bounded per wake instead: one wake reaches at most `FANOUT_MAX_RECIPIENTS`
  members, chosen at random (`docs/deployment.md`, "Edge Scripting limits worth knowing").
- The **nightly sweep** (`src/scripts/sweep.ts`, a GitHub Actions workflow, since Edge caps requests at
  50 subrequests / 30 s CPU) gives each event one `sweepVerdict` (`src/lifecycle.ts`): **drop** the row
  past its delete-by; **complete** an ever-joined event that is finished, empty (no member present) or past
  its clock — memberships (and so `event_assets`) and the union log deleted, `closed_at`/`completed_at` stamped, the row
  kept — then deletes the byte folder `files/<eventId>/` of every event that no longer lives (one recursive
  DELETE; any such folder it finds, so a crash or a byte that landed after the completion is healed by the next
  run), and collects a `devices` row only once no token minted for it can still verify. Its delete decision,
  and the read of which events live, run in an interactive transaction (primary), not an ordinary read.
  Details are in `docs/deployment.md`, "Scheduled jobs: the nightly sweep".

## The request pipeline

Top-level Hono middleware in `src/app.ts`, in this order:

0. **Request log** (`src/request-log.ts`; `docs/request-log.md`, "The request log"). First, so every request writes its
   record, a gate's refusal included.
1. **Maintenance gate.** While the bundle carries the maintenance flag, everything under the `/api/`
   and `/web/` **prefixes** answers `503` with `Retry-After` and no-cache, touching no store. It runs before
   authentication. The other root routes keep serving.
2. **Version gate** (v2 only). The `x-snapsync-app-version` header must be at least `minAppVersion`
   (in source, `src/config.ts`, pinned by `min-app-version-floor.test.ts`, deliberately not config).
   Absent, unparseable and too old all get `426 {error, minAppVersion}`.
3. **Token gate.** Every route requires a device token: a backend-minted, HMAC-signed bearer that can only be obtained
   through App Attest or an Android key attestation. **Verifying touches nothing** (one HMAC compare, no store read,
   no Apple call), because it sits on the streaming upload hot path. A route that needs the device record reads it
   itself afterwards. The **closed list** of exceptions: the three `/api/vN/attest/*` issuers; `OPTIONS` anywhere;
   `GET`/`HEAD` on `/`, `/join`, `/join/<one segment>` (the event's own page), `/_astro/*`,
   `/.well-known/apple-app-site-association`, `/.well-known/assetlinks.json`, `/health`; `GET`/`HEAD` on exactly
   `/web/events/<id>/photos` (the event page's own read, below — a browser cannot attest, so possession of the event
   id is its read capability, `changes/separate-event-page-from-device-api` D1); `GET`/`HEAD` on `/api/vN/events/<id>`
   and `/api/vN/events/<id>/files` (read by app builds that send no token; the event page no longer reads them); and
   `GET`/`HEAD` on the download redirect `/api/vN/events/<id>/files/devices/<d>/<asset>/<role>` (`isDownloadRedirect`,
   which the version gate exempts too: the OS's download transports fetch it with no app header). The gate normalizes
   the `/api/vN` prefix before matching. The two event reads check a token **themselves** when one is sent (`401` for
   a bad one), so their `401` is a verdict on that token although the gate never runs; the app sends one on both. The
   client keeps no copy of this list: each route's type (`GatedRequest`, `OpenRequest`) is generated from the
   description's `security`.

4. **Device binding** (per route, `actsFor` in `src/routes/support.ts`). The token names the device it was minted for,
   and every route that names a device in its path (join, leave, manifest, byte upload, device listing, push
   registration) refuses any other id with `403 not this device`, before reading or
   writing anything. It is `403`, not `401`: the credential is valid, and a `401` from a gated route makes
   the client drop its token and re-attest, which would loop. Device ids are not secret (the ungated union
   lists every member's), so without this any genuine install could act as any member. The binding judges
   the router's DECODED parameter, so a percent-encoded id cannot slip past it.

What the binding does not close: `/attest/token` mints for whatever `deviceId` its body names, so a genuine
install can still attest AS a known id (overwriting that device's key) and then hold a token bound to it.
Refusing a re-attestation for a known id would also refuse the legitimate one after a reinstall, which
keeps the Keychain device id but loses the App Attest key.

## The backend boundary

**`api/openapi.yaml` is the ONE source of the wire format** (OpenAPI 3.1.2, hand-written, linted by Redocly in
`api-test`'s `OpenAPI lint`). Everything else is generated from it at build time and never committed, on both sides:

- **The backend's half** — `api/src/gen/wire.ts` (`deno task gen`, `src/scripts/generate-wire.ts`): every device
  operation mounted at the description's own method and path, its input validated by zod schemas generated from the
  description before its handler runs, and a `Handlers` type that makes a missing handler a type error. A route the
  description does not declare cannot exist, nor take a shape it does not declare.
- **The app's half** — `:core:wire` (build-logic's `snapsync.wire`): Fabrikt's DTOs (`app.snapsync.wire.models`)
  and our own generator's routes, replies and limits (`app.snapsync.wire.api`). Each operation gets a `Routes.<Op>`
  object — its `ID`, `METHOD`, `TEMPLATE`, `path(…)`, and, for one the app sends itself, a typed `request(…)` and the
  `decide` that reads an answer — and one sealed `<Op>Reply`.

**Validation lives in the description**, through a closed `x-snapsync-*` vocabulary (`outcome`, `instant`, `after`,
`max-span`, `check`, `gate`, `export`, `transport`, `refusals`, `on-invalid`, `trim`), read by both generators; a name
outside it fails both builds. `x-snapsync-export` hands a constraint to the app as a constant
(`Limits.EVENT_NAME_MAX_LENGTH`), so the screen and the route bound a name by one value.

**Every declared response names its outcome** (`x-snapsync-outcome`), and an outcome is a type: a route's own is
nested in its reply (`CreateEventReply.InvalidName`), one defined once under `components/responses` is ONE type every
reply that references it implements (`EventNotFound`, `Unauthorized`, `AppTooOld`, …). Each outcome belongs to one
group by its status — `Success` (2xx–3xx), `ClientError` (4xx — a refused build is the client's), `ServerIssue` (5xx)
— and every reply also answers `NoAnswer`: `Unreachable` (nothing came back) or `Malformed` (an answer outside the
description: an undeclared status, a text it does not name, a body that does not decode — and a body on a success that
declares none: the backend sends those empty, so a body there came from something in its place, a Wi-Fi login page or
a proxy, and is never a done write). A status declares one media type; it may name several outcomes by the body's text
(an annotated enumeration, `oneOf` + `const`).

**What a member is told of a failing service** is one reading of the reply, made once (`faultOf`, over
`domain.service.ServiceFault`): `NoAnswer` — no answer, or one the app cannot read — is *cannot be reached*, a
`ServerIssue` is *having trouble*, and `Maintenance` is *being updated*; every other answer is a working service.
Each need-shaped service carries it in its outcome, and every answer also reaches `ServiceConditions`, the cell the
joined screen's service line reads (decision record `changes/tell-service-faults`).

**The layers, app side:**

| layer | owns | where |
|---|---|---|
| `HttpTransport` (port) | send one request, answer what came back — never throws | `ports/`; `KtorHttpTransport` in `:adapter:generic:app` |
| `:core:wire` (generated) | routes, request shapes, replies — the description, in Kotlin | `core/wire`, from `api/openapi.yaml` |
| `BackendExchange` / `BackendGateway` | the protocol: the build's base and version header on every request (`BackendTarget`), the bearer on a `GatedRequest` only, `Unauthorized` → recover → retry once, `AppTooOld`/`Success` → the version gate, every answer → the service's condition (`data/service/ServiceConditions`) | `data/backend/` |
| need-shaped services | what a reply MEANS to the app (`EventNotFound` is "gone" to the directory, "nothing to leave" to the leave) | `data/event/`, `data/membership/`, `data/push/` (built in `BackendGraph`) |

**Two kinds of route.** An operation whose `security` admits no token is `OpenRequest` (the `/attest/…` issuers);
every other one is `GatedRequest`, which alone can carry the token — the two legacy optional reads (`getEvent`,
`eventFiles`) included: the app always sends its token there (`PENDING_CLEANUPS.md`, "Anonymous event reads").

**The byte routes** are performed by the OS transfer services (`x-snapsync-transport: os`): the app builds them — the
data layer's `UploadRequests` (the upload's address and headers) and the union source (each download's address)
through the same exchange, so they carry the version header too — and decodes no reply. The download redirect serves a
request without the header (builds that predate it) until a minimum app version retires them (`PENDING_CLEANUPS.md`,
"Header-less download redirects").

**Instants are one shape** — whole-second UTC (`2026-07-01T00:00:00Z`), compared as text on the backend, so the
description's `Timestamp` pattern is the contract (migration `0013` truncated the stored ones).

**Held by:** `BackendContract` — the production gateway against the real `api/` (`Live`) and against the backend
mock's HTTP face (`Fake`, which also plays a failing store and a maintenance window through its fault lever); its
cells are the replies' outcomes (`Backend.<operationId> → <Outcome>`, one `Backend.* → <Outcome>` for a shared one),
derived by the port grid from `:core:wire`. `HttpTransportContract` holds each platform's engine.

## HTTP API (v2, current)

**`api/openapi.yaml` is the authority**; this table is the reading guide, not a second definition.

All device routes are under `/api/v2`. `<eventId>`/`<deviceId>` are UUIDs (`400` otherwise), and a
`<deviceId>` other than the one the token was minted for is `403` on every route that names one. Anything
not listed is `404` (no `405`) and makes no upstream request.

| method | path | does | answers |
|---|---|---|---|
| `GET` | `/attest/challenge` | stateless HMAC-signed, time-bounded nonce, writes nothing | `200 {challenge}` |
| `POST` | `/attest/token` `{deviceId, challenge, proof}`, `proof` = `{format:"apple-appattest", keyId, attestation}` or `{format:"android-key", chain:[DER b64, leaf first]}` | the format only CHOOSES the verifier. App Attest: chain to Apple root, nonce, app-id hash, counter, aaguid. Android key attestation (`src/android-attest.ts`): chain to a pinned Google root (by key), its provisioning shape, one extension in the leaf, validity (expiry ignored on factory chains), revocation (Google's public status list, cached per `max-age`), the challenge's SHA-256, the package and signing digest, TEE/StrongBox and a locked, verified boot — the last three per `androidAttestationTrust`. **Persists the device row with the platform that proved it, then mints** | `201 {token}` · `400` body (the retired flat v1 body too) · `401` failed check, its body `attestation rejected: <reason>` with the reason one of `device-modified` (software key, unlocked or unverified boot, or a chain ending at a software-only root) · `app-not-genuine` (package, signing digest, App Attest app-id hash) · `device-unverifiable` (every other check — the default, which never accuses the user), suffixed ` (certificate)` when a certificate check failed (the chain's root, shape, signatures or validity, or a revoked certificate), or — with `device-modified` — ` (software-root)` / ` (emulator-root)` when the chain ends at AOSP's software attestation root or an emulator's self-signed test root, what Play's automated testing presents (the suffix is diagnostics only, never told to the user) · `409` stale challenge · `502` write failed, or Android's status list unreachable |
| `POST` | `/attest/renew` `{deviceId, assertion, challenge}` | verifies by the STORED row's `attest_platform`: an App Attest assertion, or an Android ECDSA-P256 signature over the challenge's UTF-8 bytes, against the stored key (no vendor call); advances expiry, then mints | `201 {token}` · `401` no attestation / refused · `409` stale challenge · `502` read/write failure (never `401`: that would force a throttled re-attestation) |
| `POST` | `/events` `{name?, sealedMeta?, startsAt, endsAt?, openUntil?, zone?, keyId?}` | a plain event carries `name` (trimmed, non-empty, ≤100 chars), an encrypted one (`keyId`) `sealedMeta` instead — the sealed metadata record, shape-checked only (unpadded base64url, a known version byte, ≤1 KiB, else `400 invalid sealedMeta`) — and never `name`; either mismatch is `400 invalid name` (`changes/seal-event-name` D4); window rules; `openUntil` (absent → `endsAt`) at least `endsAt` and at most the window maximum after the later of `endsAt` and now (plus an hour for a creating phone whose clock runs ahead), else `400 invalid openUntil`; `zone` stored when usable, else NULL (never a `400`); `keyId` (16 lowercase hex — the encrypted file format's key id) makes the event **encrypted**, and a present invalid one is a `400`, never a plain event; backend mints the id | `201 {eventId, name?, sealedMeta?, createdAt, startsAt, endsAt, openUntil, capacity, deletesAt, closedAt, completedAt, keyId?}` (`keyId` only on an encrypted event, in every event body; `name` exactly when the row holds one — a plain event, or an encrypted one created before names were sealed — and `sealedMeta` otherwise; `capacity` a placeholder released apps require) · `400` · `502` |
| `GET`/`HEAD` | `/events/<eventId>` (ungated; an optional bearer token is verified, `changes/separate-event-page-from-device-api` D7) | metadata; `deletesAt` derived per response; `openUntil`; `closedAt` (the stored stamp, else derived for builds that predate open-until dates), `completedAt`, `members {active, final, waiting}` (`waiting`: present members not settled or with a declared role not landed), `keyId`, and `name` or `sealedMeta` as the create answers them | `200` (a completed event too, with `completedAt`) · `401` a sent token that does not verify · `404` sealed absence · `502` read failure |
| `PATCH` | `/events/<eventId>` `{name}` or `{sealedMeta}` (`changeEvent`) | the only write to an existing event row, and it writes the name alone: a plain event takes `name`, a sealed one `sealedMeta`, a legacy encrypted one either — and `sealedMeta` moves it to the sealed shape, clearing `name`; any other pairing is `400 invalid name`; last-write-wins; no ownership check | `200` (metadata shape) · `400` · `404` · `410` a completed event · `502` |
| `PUT` | `/events/<eventId>/devices/<deviceId>` | **join**: the only route that creates or reactivates a membership; one conditional insert, admitting any device; clears `manifest_version` and `final`; idempotent | `200` · `404` · `410` a completed event · `502` |
| `DELETE` | `/events/<eventId>/devices/<deviceId>` | **leave** (`?received=true\|false`): a present membership becomes `done` or `left`; closes nothing and wakes nobody; idempotent, a repeated leave keeps the first state (a completed event answers `200` too); assets retained; frees no slot | `200` · `404` · `502` |
| `PUT` | `/events/<eventId>/devices/<deviceId>/manifest` | **contribution**: full-state replace of the membership's asset set in one transaction, ordered by `version`; `final` → `settled` (both required: absent is `400`), stored whenever it arrives, only for a present membership, and a later non-final reverts it; closes nothing; writes no resource rows; enrols nobody; each resource is its `role` and `contentType` — the `key` and `filename` builds before `seal-file-names` still send are ignored | `200` (applied, or refused as older with nothing written) · `400` · `404` · `409` not a member · `410` completed · `502` |
| `PUT` | `/events/<eventId>/devices/<deviceId>/received` `{position, receivesNothing?}` | the union-log position up to which the device holds every photo of the others (`received_position`, monotonic: a lower one changes nothing), or that it receives nothing at all (`receives_nothing`, as the latest report says); only a present member | `200` · `400 invalid position` · `404` · `409` not a member · `502` |
| `PUT` | `/events/<eventId>/files/devices/<deviceId>/<assetId>/<role>?filename=<name>` (the download redirect's path; the PUT is gated) | accepted only from a **present** member (`sharing`/`settled` — an ended event still takes its members' bytes, a completed one has none); stores bytes at `files/<eventId>/<sha256 of event/device/asset/role>` — one write when under one part, S3 multipart parts otherwise ([Resumable uploads](#resumable-uploads)) — then records the `resources` row. With `x-snapsync-sha256` (the file's SHA-256) a dropped upload keeps what arrived, and a **partial PUT** (`Content-Range: bytes X-(N-1)/N`, RFC 9110 §14.5) continues it: a lower `X` discards the overlap, a higher one is `409` + `Upload-Offset`. **A failed record fails the request.** If this completed the asset, wakes the event's other members. **An encrypted event takes only encrypted files** (`routes/encrypted-upload.ts`, read in the same statement as the membership): a body whose 9-byte prefix names the event's key id passes untouched; with the iOS extension's `x-snapsync-file-key` + `x-snapsync-file-head` (ONE file's key and opening bytes, never the event key; never logged) the edge seals the plaintext itself, byte for byte as a device would; anything else is refused before a byte is stored. **An encrypted event takes a file's name only sealed** (`admitFilename`): a `filename` that is not a sealed metadata envelope is `400 invalid filename`, before a byte is stored. A plain event refuses those headers | `201` · `400` bad role / missing filename / an encrypted event's unsealed filename / file-key headers on a plain event or malformed / a malformed `x-snapsync-sha256` or `Content-Range`, a range without the sha256, or the body broke off mid-upload (`upload aborted`) · `403` not a present member, or a file head of another key · `409` + `Upload-Offset` a resume from past what is stored, or one a newer request took over · `422` an encrypted event's body that is not a file of its key · `502` (`OPTIONS` → `204`) |
| `GET` | `/events/<eventId>/files/devices/<deviceId>/<assetId>/<role>/upload` with `x-snapsync-sha256` | **where an upload stands**, asked before a device retries one ([Resumable uploads](#resumable-uploads)); gated like the PUT; `Cache-Control: no-store, no-cache, max-age=0` | `204` these bytes landed · `200` + `Upload-Offset: X` — send from `X` · `404` nothing stored for these bytes · `400` · `403` not a present member · `502` |
| `PUT` | `/files/devices/<deviceId>/<assetId>/<role>?filename=<name>` | the **event-less** upload of builds before `per-event-storage-layout`: the same write, filed under the device's one present membership — and the same encrypted-event rule, so a build that predates encryption cannot put plaintext into one | as above, `409` with no present membership |
| `GET` | `/events/<eventId>/files/devices/<deviceId>` | what the backend holds for me **in this event**, from the DB — never another event's | `200 [{assetId, role, filename}]` · `502` |
| `GET` | `/files/devices/<deviceId>` | the event-less listing: the same answer for the device's present membership, `[]` with none | `200 [{assetId, role, filename}]` · `502` |
| `GET`/`HEAD` | `/events/<eventId>/files[?cursor=<n>][&urls=false]` (ungated; an optional bearer token is verified) | the event union: one query over every membership, present or gone; an asset is included only when **every declared role** has a resource (a set comparison, not a count). `cursor` serves only assets the union log says were gained after it (`changes/incremental-union`); `urls=false` omits `url`, which is otherwise the download redirect's absolute address. Every answer carries `SnapSync-Cursor: <n>`, the position it covers. Every answer also carries `SnapSync-Declared: <n>`, the event's declared total — every asset the whole union serves plus every not-yet-complete asset a present member declares, the same on a full and a delta read; a member's received total is it minus the member's own published declaration as it stood at that read (`changes/count-declared-photos`). The `SnapSync-Trigger` header (`push`·`wake`·`foreground`·`join`·`grant`·`reconfigure`·`leave-check`·`received-check`), the verified device, if any, and the `x-snapsync-notified`/`-announced` facts go into the read's delivery record | `200 [{deviceId, assetId, creationDate, resources:[{role, contentType, key, filename, url?}]}]` · `400` bad cursor · `401` a sent token that does not verify · `404` · `502` |
| `GET`/`HEAD` | `/events/<eventId>/files/devices/<deviceId>/<assetId>/<role>` (ungated; behind the version gate, but a request with no version header is served — legacy builds) | the **download redirect**: the stored path of that role, when the event still declares the asset with it and its bytes are recorded; each segment percent-encoded | `302` to a 7-day presign, `Cache-Control: no-store, no-cache, max-age=0` · `404` · `502` |
| `PUT` | `/devices/<deviceId>` `{pushToken: {kind, token, env}}` (`kind` is the push adapter's — `apns` or `fcm`) or explicit absence | updates the push columns | `201` · `400` · **`401` when no row was affected** (device never attested; the client re-attests and re-sends) · `502` |

Served at the root under no version: `OPTIONS` on any path (`204`, no resumable upload advertised, so the iOS uploader
uses a plain `PUT`); `GET`/`HEAD` `/`, `/_astro/*` (the Astro build proxied from the storage `site/` prefix), the
event page and its read (below), the AASA (claiming `/join` and `/join/*`) and `/.well-known/assetlinks.json`
(Android's: the package and the `androidSigningCertDigests` the attestation policy accepts, `[]` while none is named
or under trust `any`); `GET /health` (`200 {sha, maintenance?}` after `SELECT 1` and a storage listing succeed, `503`
otherwise; `maintenance` absent means closed).

**The event page is the one per-request page** (`src/routes/site.ts` + `src/routes/event-page.ts`, capability
`event-site`). The build emits ONE `site/join/index.html` carrying `%%TOKEN%%` placeholders (title, og tags,
view, status pill, heading, facts), and the api reads it as a template and fills it, HTML-escaping every
value. `/join` (a fragment invite: the server cannot see which) fills it generically, and the page's island
moves the browser to `/join/<eventId>`. `/join/<eventId>` reads the event row and its member counts and
renders its name, dates in the event's `zone` (UTC when NULL), phase and counts, so link previews and
script-less browsers see the event: `404` unknown or malformed, `410` completed (both the invalid view,
naming no event), an event past its range end renders as ended, a read failure `502`. Both answer `NO_CACHE` (a cached
copy would key the CDN cache on the event's identity) and `Referrer-Policy: no-referrer`. Per view: one storage GET
and one row read plus one count. The page also carries the event's key id (`%%KEY_ID%%`, empty for a plain event), so
an encrypted event's page checks the invite's `#k=` with no further request.

**The event page's read** is `GET`/`HEAD /web/events/<eventId>/photos` (`src/routes/web.ts`): the page's only
call, at the root and under no version, so no device-API version can break the page
(`changes/separate-event-page-from-device-api`). It lists the union's complete assets (the same
`completeAssets` the device union uses) in the page's own shape,
`200 [{deviceId, assetId, resources:[{role, filename, url}]}]`, each `url` a presign living **1 hour**. It
reads no token (an `Authorization` header is ignored, not checked), leaves one anonymous delivery record, and
answers `NO_CACHE`; `404` for an absent or malformed event, `502` on a read failure. A zip that outlasts the
hour reads the list once more (the page matches files by device, asset and role).

The event's identity reaching `/join/<eventId>` is a decision
(`changes/server-rendered-event-page`), not a leak: it supersedes the fragment-only rule of
`migrate-to-universal-links` D1.

**Conventions that hold on every route:**

- **Faithful outcome.** A write returns `2xx` only when the store confirmed it. A read returns an array
  only when every query succeeded, otherwise `502`, never a partial list (a short list looks like a
  complete one, and a photo vanishes silently). A zero-row conditional write with two causes (completed or absent) is
  disambiguated by a follow-up read (`410` vs `404`).
- **Presigned URLs.** SigV4 query-signed S3 `GET`, path-style
  `https://<s3-host>/<zone>/<the resource's path, each segment percent-encoded>`, signed with the zone name as access
  key id and the storage password as secret. Minted by one builder: by the download redirect, one per download
  started, with a 7-day expiry; and by the event page's read, with a **1-hour** expiry. The 7 days stay on purpose: an
  iOS background session resumes from the redirect target and never revisits the redirect (measured,
  `changes/incremental-union` D2). A browser uses its links at once, so the page's hour bounds how long a photo
  withdrawn after the page loaded stays reachable (`changes/separate-event-page-from-device-api` D3).
- **The device-facing origin** of a redirect URL comes from the deployment's `domain` (`deviceOrigin`:
  `http` for a loopback literal, `https` otherwise), never from the request, which behind the pull zone
  promises nothing.
- **Wakes are best-effort and bounded.** The recipient set (present members with a push token) is one query, and the
  push happens **after** the transaction commits. A wake for a gain carries the union position (`seq`: top-level on
  APNs, a string `data` field on FCM) read after the commit, so a device whose cursor is already there reads nothing;
  one whose position read failed carries none. A failed, skipped or timed-out push never changes the response. The
  byte upload wakes when its resource was the last missing declared role. The manifest publish wakes only when it made
  an asset **newly** fetchable (a widening that re-admits stored bytes). Otherwise nobody is woken (iOS allows only a
  few background pushes an hour).
- **Manifest ordering.** `version` (required, a non-negative safe integer): at least the stored version, or none
  stored, applies and records it; strictly older changes nothing and answers `200`; absent is `400`. The comparison is
  inside the transaction, and every chunk of a chunked replace carries it.
- **Object writes are last-write-wins.** The response never distinguishes create from overwrite. The
  filename is a query parameter, so no caller bytes reach the storage key. It is metadata only, not
  identity.

## Database

- **Schema = ordered migrations** (`api/migrations/NNNN_*.sql`, checksummed, applied once, recorded in
  the store). **`api/schema.sql` is generated** (`deno task schema`) by replaying them, and CI fails if
  it is stale. Read a migration's effect in that file's diff, especially its deletions (a rebuild that
  forgets an index shows up only there).
- **Every `TEXT` primary key is explicitly `NOT NULL`** (SQLite only implies it for `INTEGER`). Tables
  are `STRICT`.
- **Foreign keys are trusted**: the platform defaults `PRAGMA foreign_keys = 1`, as measured. If the
  store is re-provisioned or its engine changes, re-measure.
- **One writer per table** on the current version: `events` by create (and rename, name only; the
  byte route stamps only `last_landed_at`, the sweep `closed_at` and `completed_at`; `open_until` is written
  once, by create), `memberships` by join/leave (the publish writes only `manifest_version` and `state`'s
  settled half, the received report only `received_position` and `receives_nothing`, and join only clears the
  version), `event_assets` by the manifest publish, `resources` by the byte upload, `union_log` by the byte upload and
  the publish (`gained`), and `devices` by attestation and the config write, each naming only its own column group.
  The version a device runs is the request log's (`app_version`), never a device column. The sweep otherwise only
  deletes, and records what it completed and deleted in the request log. **review** (plus route tests).
- **Enrolment is one conditional insert**, never read-then-write: racing requests can all pass a check that is read
  before the write (measured).
- **A manifest publish is one transaction**, chunked within it if needed, never across transactions.
  Out-of-DB work (push) happens after commit.
- Migration safety (carry data rather than dropping it, in-file SQL preconditions, no `SELECT *`, FK
  enforcement genuinely off while applying, one migration per deploy) is in `docs/deployment.md`, "Schema migrations and
  their safety rules", and gated by `api/test/migrations.test.ts`.
- A one-time data cutover is never committed. It runs from a scratchpad.

**Accepted limitations** (decided 2026-09-25, spec diet follow-ups; no user promise either way):
- **A lost upload record is not repaired.** If a database failover loses a `resources` row after the
  bytes landed, the uploader believes the photo is shared, but it never appears in the event union for
  others. The photo stays in the uploader's own library. Rare infrastructure event, deliberately no
  device-side reconciliation.
- **A reinstall forgets what was received.** The download memory lives in the App-Group container,
  which a reinstall deletes. With full photo access, the next join recognises the received photos still in the library
  by their mark (`RecognizeReceivedPhotos`), so they are neither received again nor shared back. Received photos the
  member deleted may arrive again, and under limited access so may the others (capability `receiving-photos`).
  Accepted: reinstalling mid-event is rare and events are short.

Decision records: `changes/archive/2026-08-25-record-uploads-in-database`,
`changes/archive/2026-09-07-adopt-bunny-cli-migrations`, `changes/archive/2026-09-22-manifest-versions`.

## Layout

```
src/app.ts         createApp({config, db, fetch}): the three gates and the composition of the routers
src/routes/        site.ts (site proxy + AASA + assetlinks.json) and web.ts (the event page's read), as
                   `(deps) => Hono` factories; attest.ts, shared.ts and v2.ts, the handlers of the routes
                   generated from openapi.yaml; event-page.ts (what `/join/<eventId>` is filled with),
                   encrypted-upload.ts (what is stored, sealed or plain), resumable-upload.ts (a dropped
                   upload resumes) and support.ts (actsFor, presignDownloadUrl, the shared refusals)
src/route-security.ts  which operation a request names, and whether it is gated
src/wire-runtime.ts    the one interpreter the generated routes run on
src/refusal.ts     a failure reply, thrown
src/request-log.ts     one record per request; request-log-store.ts keeps it, delivery-context.ts reads
                   the device's facts for it, preview-name.ts keeps an invite's name out of it
src/error-report.ts    an uncaught exception, reported to Bugsink
src/db.ts          the one narrow `Db` port and every statement (the enrollment, atomic publish, union,
                   sweep queries). No schema here
src/db-libsql.ts   the deployed `Db` (bunny Database)
src/encrypted-file.ts  the encrypted file format, over WebCrypto; sealed-meta.ts, an event's sealed metadata
src/s3.ts          the multipart subset of bunny's S3 API
src/storage.ts     byte-store and site-prefix key builders + LIST/GET/PUT/DELETE, shared with the sweep
src/attest.ts      App Attest verification, the stateless challenge, the device token (mint, verify, the
                   one expiry derivation)
src/android-attest.ts  Android Keystore key attestation (Google's verifier's rules, pinned roots, the
                   cached revocation list) and the renewal signature check
src/attest-proofs.ts   the mint/renew proofs the routes accept and which verifier each goes to
src/lifecycle.ts   deleteByMs / clockMs / sweepVerdict, shared with the sweep
src/push.ts        the silent-wake fan-out's one sender: each token through the service its kind names
src/push-send.ts   the push senders' shared POST-and-report tail and the PushToken type
src/apns.ts        ES256 provider JWT + silent push per token, per-token best-effort
src/fcm.ts         service-account RS256 assertion → OAuth access token + HIGH-priority data message
                   (`eventId` and `seq`, collapsed per event) per token; sends only under the configured
                   Firebase project; no key → every FCM token skipped, the backend still boots
src/validators.ts  UUID / canonical instants / known zone: what openapi.yaml cannot state
src/object-names.ts  a resource's wire object name (the union's `key`) and the role vocabulary
src/config.ts      readConfig over the resolved deployment (non-secrets) + env secrets; throws on a
                   missing secret (the optional FCM key excepted); minAppVersion
src/deployment.ts  GENERATED by scripts/resolve-deployment.py; never committed
src/version.ts     /api/vN splitting, version compare
src/main.ts        Edge entry: read config, serve createApp
src/lint/          the complexity deno-lint plugin
src/scripts/       out-of-edge programs, never bundled (sweep, schema generation, migration plan, probe)
src/dev/           dev-only local rig (fs storage shim, node:sqlite Db, serve.ts, replay.ts, tunnel);
                   unreachable from main.ts, so it cannot ship
migrations/        ordered schema history; schema.sql = its generated snapshot
test/              Deno tests over app.request() with fetch/db/config injected, --allow-net absent
```

Configuration, secrets, deploy, maintenance windows and Edge limits: `docs/deployment.md`. Tests and
the local rig: "Backend tests (`api/`)", and the `local-backend` skill.

## Backend tests (`api/`)

```bash
cd api
deno task test     # full suite, offline
deno task lint     # includes the complexity ceiling (src/lint/complexity.ts)
deno task check    # type-checks src/, src/dev/, src/scripts/, src/lint/
deno fmt --check
deno task schema:check   # the generated schema.sql is fresh
```

- Tests (`api/test/*.test.ts`) drive the Hono app through `app.request()`, with upstream `fetch`, the
  database and config injected. The database is a migrated in-memory SQLite (`test/support/db.ts`, with
  `enrolDevice` for the attestation row every device-scoped write needs).
- **`deno task test` has no `--allow-net`, on purpose.** That missing flag is what guarantees no test
  reaches the real bunny zone or database: a network call fails as a permission error instead of becoming
  a live request. Never add it.
- `test/dev/` pins the filesystem storage shim to the same bunny assumptions the mocks encode. It proves
  shim ≡ mocks, **not** that either matches bunny.
- Migration safety (migrate, don't drop; refuse when narrowing; name columns in row copies) is gated by
  `migrations.test.ts`. The rules themselves are in `docs/deployment.md`, "Schema migrations and their safety rules".
- Every task resolves a deployment first (`deno task config`), and there is no default.
- **A test claims the scenarios the api or a page decides**, with the annotation as a one-line comment directly
  above its `Deno.test` — more comment lines may follow, such as the one saying which part of a split scenario it
  proves. `VerifiesGateTest` reads these as it reads the Kotlin claims (`docs/architecture.md`, "Tests verify
  requirements"). The site's tests (`site/scripts/*.test.ts`) run in CI's `site-build` job through `npm run
  check:unit`, which runs every test file in `scripts/`.

  ```ts
  // @Verifies(spec = "event-site", requirement = "The zip holds every photo the members have shared", scenario = "Two photos with the same name")
  Deno.test("two photos with the same name get distinct entries", () => { … });
  ```

**The Kotlin side also tests the backend.** The `Backend` contract's Live binding in `build` runs the
real `api/` through `:test:edge` (`serve.ts --ephemeral`: loopback only, fresh filesystem store). The
journeys run it too. A backend change that breaks a client contract therefore fails `./gradlew build`, not
only `deno task test`.

### The local rig

`deno task dev:local` (127.0.0.1:8080) and `deno task dev:tunnel` (adds a cloudflared quick tunnel for a
physical device). This is dev infrastructure and does not gate anything. It composes the **same**
`createApp({ config, db, fetch })` as the deployed edge, over:
- a filesystem `fetch` in place of bunny storage. Keys map 1:1 to `api/.localstore/objects/<key>`, so
  `find` is the oracle for bytes.
- a real SQLite file at `api/.localstore/api.db`, running the same statements production runs. It
  migrates on start.

Facts worth knowing:
- **Reset is `rm -rf api/.localstore`**, which clears both halves. Deleting only the objects leaves events
  whose photos are gone, and that looks like "downloads are broken" with no error.
- A `filesystem` deployment declares **no database credentials**, so a dev run structurally cannot reach
  the production store.
- The attestation gate is the deployed one: a gated request with **no** token is `401`. Every caller attests — a
  phone for real; a simulator rig build, an emulator, the JVM rig host and the journeys' second member with a
  software Android key the local deployment's `androidAttestationTrust: any` accepts (`SoftwareKeyAttestation`,
  `SoftwareKeyIntegrity`, `DeviceTokens` in `:test:contracts`). A device crossing backends recovers by itself: the
  `401` drops its token and it attests anew.
- `src/dev/` cannot ship: the bundle is rooted at `src/main.ts`, which imports nothing under it. Running
  `src/main.ts` directly targets the **real** zone and database.
- Crossing backends with a device build requires uninstalling the app first
  (`docs/control-channel.md`, "The control channel (`:test:rig`, `:test:control`)").

Pointing a device or simulator build at the rig, and the step whose omission fails silently, are in
`.claude/skills/local-backend`.
