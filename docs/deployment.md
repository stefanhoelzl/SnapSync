# Deployment and release

How SnapSync's backend (`api/`), site (`site/`) and iOS app are configured, deployed, released and kept
tidy. This is an engineering doc, not a contract: the user-facing promises live in `openspec/specs/`, and
the reasons behind each choice live in the decision records cited per section
(`openspec/changes/archive/<id>`). If this doc and a workflow file disagree, the workflow is right; fix
this doc.

Architecture (state, the token gate, the HTTP contract, the code layout) is in
[`architecture.md`](architecture.md). Running things locally (the rig, tests, simulators) is in
[`testing.md`](testing.md).

---

## 1. Deployment configuration

### What a deployment is

Four toolchains (Deno, Gradle, Xcode, Astro) and the App Store listing all need the same facts: which
domain, which storage zone, which Apple team and bundle id, which build channel. None of them can import
another's source, so a **deployment** declares these facts once and one resolver renders them for
everyone.

```
deployments/prod.json                  production: extends the components below
deployments/maintenance.json           prod + "maintenance": true (only difference; see §2)
deployments/local.json                 the local rig: filesystem storage, domain 127.0.0.1:8080
deployments/components/build.json      build-scope values: sha (GITHUB_SHA), channel (SNAPSYNC_CHANNEL)
deployments/components/policy.json     eventWindowMaxSeconds, eventLifetimeSeconds, attestTokenTtlSeconds
deployments/components/apple.json      bundleId, teamId, apnsKeyId, appStoreUrl, appAttestRootCa
deployments/components/android.json    androidPackageName, playStoreUrl, the attestation roots/trust/digests,
                                       the Firebase values
deployments/components/storage-*.json  storage kind / zone / host / s3Region + the access-key env reference
deployments/components/prod-core.json  domain + the env references for every secret, shared by prod and
                                       maintenance
```

Rules the resolver (`scripts/resolve-deployment.py`) enforces:

- **Composition is a shallow merge** of top-level keys, in `extends` order, the deployment's own keys
  last. Components may not `extends`. No deep merge, no interpolation, no conditionals. Two deployments
  that must agree share a component; one deployment never extends another.
- **The key inventory in the resolver is the reference** for every key: which renderings it reaches, its
  scope, when it is required, its default, and why it exists. An unknown key, a missing required key, a
  missing component, a nested `extends`, or an unknown storage kind fails resolution and names the file
  and key. A failed resolution writes **nothing**.
- **A value is a literal or an env reference** `{ "env": "NAME", "scope"?: "build" | "runtime" }`.
  `runtime` is the default: the rendering carries the variable's *name* and the consuming program reads
  it when it runs. `build` means the resolver reads the variable now and bakes the value. Baking always
  has to be asked for.
- **The rendering set is the whole containment rule.** A key appears only in the renderings its
  inventory entry lists. A runtime-scope key may not name a baked rendering. A value taken from the
  environment may not go into a rendering that has no escaping (the xcconfig).
- **Storage is a sealed kind.** Which secrets are required follows from the kind. A filesystem-kind
  deployment declares no storage or database credentials, so a dev run *cannot* address the production
  store. It also fails to boot on the Edge runtime.
- **Every call site names its deployment.** There is no default; an unknown name fails.
- **Renderings are generated and never committed.** A consumer run without the resolver fails on a
  missing file rather than using a stale value.

Renderings, all emitted by one invocation (`python3 scripts/resolve-deployment.py <name>`):

| Rendering | Path | Read by |
|---|---|---|
| json | `api/src/deployment.ts` | the Deno bundle, the sweep, the migration scripts |
| properties | `build/deployment.properties` | Gradle; also the deploy workflow reads `domain=` from it. **Literals only** |
| gradle-json | `build/deployment.json` | Gradle, for the Android build's values nobody reviewed (the crash-reporting DSN and environment), in a grammar that escapes |
| xcconfig | `iosApp/Configuration/Deployment.xcconfig` | Xcode build settings, entitlements, `Info.plist` substitutions. **Literals only** |
| plist | `iosApp/Configuration/Deployment.plist` | copied into **both** the app and the extension bundle |
| metadata | `build/metadata/**` | both stores' listings, rendered from `metadata/listing/` (§6) |
| site | `site/src/deployment.json` | the Astro site |

`scripts/resolve_deployment_test.py` runs in `ci.yml`'s `build` gate, on every push.

Decision record: `changes/archive/2026-08-25-add-deployment-resolver-and-boot-probe`.

### Why config lives in the bundle, not in platform env vars

Bunny has **no scoped API key**. Writing an Edge Script's environment needs the account key, and that
key also owns the storage zone with every user's photos and the `stho.net` DNS zone. So CI holds only
the script-scoped **deploy key**. CI can ship code, but it cannot ship platform config. This once left
the backend unable to boot for two weeks while CI stayed green.

Resolving config into the bundle means every non-secret value ships with the code that reads it. The
backend **never** reads a non-secret value from the environment, so a stale platform variable cannot
override it. **Do not "fix" config drift by giving CI the account key.** That would put every user's
photos within reach of CI.

Decision record: `changes/archive/2026-07-14-migrate-runtime-to-bunny`.

### Secrets

The deployment declares the **names**. Values come from the environment of whichever program runs.

| Env secret | Where it is set | Meaning |
|---|---|---|
| `BUNNY_STORAGE_ACCESS_KEY` | Edge Script env; GH secret for `nightly-cleanup` and the `site` deploy job | storage-zone **password** (the `AccessKey`; also the S3 secret for presigned URLs). **Not** the account key |
| `APNS_PRIVATE_KEY` | Edge Script env | APNs Auth Key `.p8` **PEM contents** (not a path) |
| `ATTEST_TOKEN_KEY` | Edge Script env | HMAC key for device tokens and attest challenges |
| `BUNNY_DATABASE_URL` / `BUNNY_DATABASE_AUTH_TOKEN` | Edge Script env; GH secrets for the `api` deploy job and `nightly-cleanup` | the relational store |
| `FCM_SERVICE_ACCOUNT_KEY` | Edge Script env | the Firebase service account's **JSON key file contents** (not a path), role *Firebase Cloud Messaging API Admin*. **Optional**: absent, the backend boots and the FCM sender skips every Android token |
| `SENTRY_DSN` | GH secret, `ci.yml` (`ios-release`, `android-release`), `deploy.yml` (`api`'s resolving steps) | build-scope; baked only into distributed builds (§5), on both platforms, and into the api's `prod` and `maintenance` bundles |

- The backend validates every declared runtime secret **once at startup**. A missing or blank one throws,
  and the script does not boot. The one exception is `FCM_SERVICE_ACCOUNT_KEY`: without it Android members
  get no silent wake (their photos arrive on the next opening), and nothing else changes. Then the post-publish probe (§2) fails the deploy. The required set is
  derived from the deployment's declaration, not from a second list in code.
- ⚠️ **Order matters when you add a secret**: set it in the Edge Script environment **before** merging the
  code that reads it. If you merge first, the next deploy produces a bundle that cannot boot. Removing a
  secret is safe in either order.
- There is **no admin or bypass credential** anywhere in the backend.
- FCM: the Firebase project's public values — `firebaseProjectId`, `firebaseApplicationId`, `firebaseApiKey`,
  `firebaseSenderId` — live in `deployments/components/android.json`. The project id reaches the api (the FCM
  sender addresses `projects/<id>/messages:send` and sends only to tokens registered under it) and the Android
  build; the other three reach only the Android build, which starts Firebase from them (there is no
  `google-services.json` and no google-services plugin). Empty values start no Firebase and send no FCM push.
  Set the service-account key **before** merging code that depends on it, like any secret.
- APNs: `apnsKeyId` / `teamId` / `bundleId` live in `deployments/components/apple.json`. Update that
  file if the key is rotated. The APNs topic is derived from the bundle id. The key is a one-time
  provisioning for team `E9Z8BADH58`. Decision record: `changes/archive/2026-07-05-push-notification-infra`.
- Store pages: `appStoreUrl` (`apple.json`) and `playStoreUrl` (`android.json`) reach the site and their
  platform's build — the site's two badges and each platform's update notice (capability `app-update-required`).
  `playStoreUrl` is **required**: exactly `https://play.google.com/store/apps/details?id=<androidPackageName>`,
  which the resolver enforces because the event page appends `&referrer=<invite>` (the install referrer). Both
  pages always show the Play badge. Decision record: `changes/archive/2026-10-01-play-badge-and-install-referrer`.
- The Play closed test is over. Until Google granted production access, the site offered Google Play as three
  tester steps (`changes/archive/2026-10-02-advertise-play-closed-test`). The production launch came in 2026-11: the
  first production release, 0.6 (2421), was promoted from the closed track by hand in the Play Console, its tag
  having been spent on `alpha`, and `promote.yml` releases to `production` since ("Promote a build you already
  tested"). The tester steps, their `playTestGroupUrl` key and the site's "no Google Play" state were removed
  afterwards (`changes/archive/2026-11-17-drop-play-closed-test`).

### iOS: the baked values

- `Deployment.plist` carries what the app and extension read at runtime: the device-facing upload base
  (`uploadBase`, with exactly **one** `/api/vN` prefix), the APNs environment, the crash-reporting
  environment and DSN, and the App Store URL shown on the update-required screen. It is a property list
  because it escapes `//`. The xcconfig grammar treats `//` as the start of a comment, which once
  truncated the DSN to `https:` and shipped four silent TestFlight builds (644–673).
- `BackgroundUploadURLBase` is **also** authored in each bundle's own `Info.plist`, because iOS reads it
  from there to validate the background-upload registration. The resolver's `DEVICE_API_PREFIX` pins
  both. The `ios-archive` action checks that the two are **exactly equal** in both bundles (§4). Moving
  the API version means changing both carriers together.
- The URL scheme is derived from the host: `http` for a loopback IP literal, `https` for everything else.
  No ATS exception ships.
- **Pointing a dev build at another backend** means selecting or editing a deployment and re-running the
  resolver. For a cloudflared tunnel, write the minted host into `deployments/local.json` and re-resolve.
  No `xcodebuild` override can reach a bundled resource, and CI has no input for it. Runbooks:
  `local-backend` and `ssh-mac-build` skills.

---

## 2. Backend deploy

### Topology

- **One runtime: bunny Edge Scripting.** No second runtime and no warm standby. A bunny outage is a
  SnapSync outage. Uploads are delayed, not lost, because the app retries forever.
- The device-facing origin is **`snapsync.stho.net`**, a `CNAME` in our Bunny DNS zone pointing to the
  pull zone in front of the Edge Script, with a publicly trusted cert. Because we own that name, **changing
  the runtime is a DNS repoint, never a new iOS build**. That matters because the upload extension allows
  exactly one host, fixed at compile time. Keep it that way: never bake a provider hostname.
  Decision record: `changes/archive/2026-06-30-add-custom-domain`.
- Photo **downloads** skip the runtime entirely. They are presigned S3 GET URLs on bunny's
  `<region>-s3.storage.bunnycdn.com`.
- Anything a device depends on must hold **as seen through the pull zone**. The pull zone may answer
  `OPTIONS` itself, and it caches based on `Cache-Control`. That is why listings and `/health` send
  `no-store, no-cache, max-age=0`.
- Storage `host` must be the zone's **main** region (read-after-write consistent), never a replica.
- Site routing is source code in the bundle (the closed static-path allowlist proxying the storage
  `site/` prefix). There are **no pull-zone edge rules**, so disaster recovery is "redeploy the bundle,
  repoint DNS".

### Gates (pre-merge) and the deploy workflow (post-merge)

- **`ci.yml` → `build`'s api/ steps** run on every push to every branch with **no path filter**, because a
  merge gate that is never posted blocks merges forever. The job resolves `prod`, then runs `deno fmt
  --check`, `deno lint` (with the local plugins declared in `deno.json`, including the complexity rule),
  `deno task check` (type-checks `src/`, `src/dev/`, `src/scripts/`, `src/lint/`), `deno task test`,
  `deno task schema:check`, and a bundle that must carry the commit sha.
  `deno task test` deliberately has **no `--allow-net`**, so no test can reach the real zone.
  Decision record: `changes/archive/2026-08-27-make-api-tests-required`.
- **`ci.yml` → `build`'s migration rehearsal**, its last steps, does work only when `api/migrations/`
  differs from the merge base with `main`. It copies the deployed store into a local `sqld`
  (`src/scripts/rehearsal-copy.ts`: **pseudonymised** by a per-run key, store to store in memory,
  `__bunny_migrations` byte-exact, counts only in the log), runs the deploy's own
  `bunny db migrations apply` against it through a loopback TLS proxy (`src/scripts/tls-proxy.ts` — the CLI
  refuses unencrypted URLs and has no flag to lift it), then `assert-schema.ts`. That catches, before merge,
  the two failures that used to surface only in the deploy's window: **history drift** (an applied file edited
  — c19b6c4b edited comments in 0001–0003 and 0004 then failed three deploys) and **data** (a precondition
  that aborts, a constraint the real rows break). It holds only the **read-only** database token. Drift made
  outside a branch (a hand edit to `__bunny_migrations`, a CLI release changing its checksum) still surfaces
  at the deploy.
- **`deploy.yml`** runs on push to `main` only, in one concurrency group (`deploy`,
  `cancel-in-progress: false`), so every published bundle is probed by the run that published it. Jobs:
  - `changes` decides whether the api changed since the commit that is **live** (read from `/health`),
    not since the previous push. Paths: `api/`, `deployments/`, `scripts/resolve-deployment.py`,
    `.github/workflows/deploy.yml`. It fails open: an unreadable `/health`, or a sha not in history,
    means "deploy". So a pending run that gets displaced loses nothing.
  - `api` publishes the Edge Script (below).
  - `site` builds `site/` and mirror-deploys it to the storage `site/` prefix (upload new files, delete
    stale ones, never clear first). It runs on every push and uses **only** `BUNNY_STORAGE_ACCESS_KEY`.
  - ⚠️ **No job in `deploy.yml` may ever be a required check**: it never runs on a PR, so a required check
    from it would block every merge. Nothing in it re-runs a gate. Merges are rebase-only, so the
    deployed commit is not the exact commit that was checked; what backs it is the strict ruleset plus
    the boot probe.
  Decision record: `changes/archive/2026-09-22-unify-main-deploy-workflow`.

### The `api` job

The job bundles (`deno task bundle` → `dist/main.js`, one self-contained file under the 10 MB limit; the
deploy action uploads the file as-is). It then decides the path with
`src/scripts/migration-plan.ts`, which has **three** outcomes. Exit `0` means none pending. Exit `10`
means pending. Anything else is **fatal**, because treating a crash as "none pending" would publish onto
an un-migrated store.

- **Nothing pending** (the usual case): `assert-schema.ts` compares the live store to `schema.sql` →
  publish → probe (`--maintenance=false`) → archive.
- **A migration is pending**:
  1. Read the live sha from `/health`, and prove its archived `bundle-<sha>` artifact can be retrieved.
     If it cannot, refuse to open the window.
  2. Publish the **maintenance bundle**: the same commit resolved from `deployments/maintenance.json`.
     While it serves, every `/api/` route answers `503` + `Retry-After` before the token gate. Root routes
     (`/`, `/join`, `/join/<eventId>`, the AASA, `/_astro/*`, `/health`) keep serving; the event page reads
     the database, so mid-migration it may answer `502` rather than a stale or invalid page.
  3. Probe that the window is **open**.
  4. `bunny db migrations apply --dir migrations …` (the platform runner).
  5. `assert-schema.ts` again, inside the window.
  6. Re-bundle from `prod` → publish → probe that the window is **closed** → archive `bundle-<sha>`.
  7. **On any failure after the window opened**, republish the archived bundle of the previously live
     commit and probe that the window is lifted.

The maintenance flag is a build-scope key, off by default, rendered only into the backend bundle. It
ships **in the bundle** because CI cannot write the script's env. What code is published is CI's only
lever. Decision record: `changes/archive/2026-08-27-add-deploy-maintenance-mode`.

### Boot probe and `/health`

`POST /code` + `/publish` succeed whether or not the script can boot, so a green publish proves nothing.
`src/scripts/probe.ts` polls `https://<domain>/health` through the **device-facing origin**, so it also
covers DNS, the cert and the pull zone. It passes only when the response names **this** commit's sha
**and** the expected maintenance state. `/health` itself runs `SELECT 1` on the store and a listing on
the storage zone, and answers `503` if either is unreachable. A missing `maintenance` field means the
window is closed. The probe retries causes that time can fix (connection errors, 5xx, 404, a different
sha, the wrong window state) until a deadline, and fails at once on causes that waiting cannot fix.

What it **does not** prove: that a configured value is *correct*. A wrong but present value still boots.

⚠️ **One observation, ~119 points of presence.** The probe sees the one PoP the hostname resolves to, and
bunny publishes no propagation guarantee. The maintenance guarantee is "very likely no request met a
bundle that disagreed with the schema", never "certainly".

### Rollback

- Every green deploy archives `bundle-<sha>` as a GitHub Actions artifact (90 days, the platform
  maximum): `main.js` and its source map `main.js.map`, which the `/bugsink` skill reads to map a reported
  api stack back to `api/src` (a rollback restores `main.js` alone). The archive is **not** in the storage zone: the deploy job must not hold that key, and a
  rollback must still work when bunny is what is failing. Bunny's own release re-publish needs the
  account key (the deploy key gets `401` there).
- Only a **migrating** deploy rolls back automatically. There is **no rebuild fallback**: a missing
  archive fails loudly and names the commit. If a **non**-migrating deploy goes red, the live bundle stays
  live and a human fixes forward.
- ⚠️ **Migration 0018's deploy cannot be rolled back automatically without a forward fix** (decision record
  `changes/delivery-record`, D10): the bundle before it still writes `union_log.at` with every landing (uploads
  answer `502`), `devices.attested_at` with every attestation and `push_updated_at` with every push registration —
  all columns 0018 drops. If that deploy goes red and rolls back, roll forward to a 0018-or-newer bundle at once.
- ⚠️ **A bundle older than migration 0015 running on the migrated store** (that migration's deploy rolled
  back, or any later rollback past it) records each photo it receives without `resources.landed_at`, which
  the newer bundle reads as "still uploading": out of every union, while the phone holds a `201` and never
  sends it again. Once a 0015-or-newer bundle is live again, repair those rows — the newer bundle never leaves
  `landed_at` NULL without an upload under way, so they are exactly these:
  `UPDATE resources SET landed_at = strftime('%Y-%m-%dT%H:%M:%SZ','now') WHERE landed_at IS NULL AND upload_sha256 IS NULL;`

### Credentials the deploy path holds

| Job | Holds | Never holds |
|---|---|---|
| `api` | `BUNNY_SCRIPT_ID`, `BUNNY_DEPLOY_KEY` (script-scoped), `BUNNY_DATABASE_URL`/`_AUTH_TOKEN` (it runs the migrations) | the storage key, the account key |
| `build`'s rehearsal steps (ci.yml, every branch) | `BUNNY_DATABASE_URL`, `BUNNY_DATABASE_READONLY_TOKEN` | any write-capable credential |
| `site` | `BUNNY_STORAGE_ACCESS_KEY` | the account key |
| `nightly-cleanup` | `BUNNY_STORAGE_ACCESS_KEY`, the database pair | the account key, any Edge Script credential |

Do not add the storage key to the `api` job. The database pair is a deliberate, bounded exception,
because CI applies the migrations.

### Schema migrations and their safety rules

Files: `api/migrations/NNNN_*.sql` (ordered, applied at most once, checksummed in the store) and
`api/schema.sql` (**generated** by `deno task schema`, which replays the migrations; committed;
`schema:check` fails CI when it is stale). Read `schema.sql`'s diff to see what a migration did,
including anything it silently **dropped**. A freshness check cannot catch that.

Two runners apply the same files. The deploy uses `bunny db migrations`. Local runs, the rig, the tests and
the schema generator use `api/src/dev/replay.ts`, because the CLI only accepts `libsql://` / `https://` /
`wss://` URLs.

The rules (the checked ones are enforced by `migrations.test.ts`):

- ⚠️ **A migration migrates its data; it never drops it.** A table rebuild copies the rows into its
  replacement. (Checked.)
- ⚠️ **A narrowing migration refuses rather than discarding rows.** Put the precondition **inside the SQL
  file** as a statement that aborts, so it runs where the rows are and inside the migration's
  transaction. The abort message must name the query that lists the offending rows (SQL cannot
  interpolate a count). A refusal fails the deploy while the previous bundle keeps serving. (Checked.)
- ⚠️ **Row copies name their columns on both sides. Never `INSERT … SELECT *`.** It maps columns by
  position, so a reordering rebuild silently swaps same-typed values. (Checked.)
- **Foreign-key enforcement is genuinely OFF for each migration, not deferred.** It is set outside the
  transaction on the same connection. `DROP TABLE` fires `ON DELETE CASCADE`, so rebuilding a referenced
  table would otherwise empty its children and still report success. Both runners must do this the same
  way.
- **Never edit an applied migration — not even a comment.** The checksum refuses it, and
  `build`'s migration rehearsal fails the branch that does.
- **A new TEXT column is pseudonymised in the rehearsal copy by default.** If a migration must match on its
  values (an enum, a timestamp), add it to `VERBATIM` in `rehearsal-copy.ts` — only if it is not secret.
- **Every served API version keeps its behaviour.** That version's wire-contract tests must pass
  **unmodified**. A test that asserts a retired column is re-expressed to assert the same fact and is
  listed in the change.
- **No reverse migrations.** The store holds only rebuildable state (devices republish manifests and
  re-attest), so the recovery from a broken migration is the same as the recovery from a lost store.
- ⚠️ **Atomic per migration, not per run. Ship one migration per deploy.** If a later migration in a run
  fails, the store is left at a version no bundle expects, including the rollback bundle. The only fix is
  rolling forward by hand.
- **The deploy asserts the live shape** (`assert-schema.ts`, which ignores comments, `IF NOT EXISTS`,
  quoting, whitespace and the runner's bookkeeping table). This also catches a hand edit made through
  `bunny db shell`.
- **One-time data cutovers are not committed.** They run once from a scratchpad with credentials from
  secrets-env. The plan and the output go into the change's design record.
- **Destructive decisions read the primary.** The store is a single primary with no replica today. The
  sweep still decides deletions inside an interactive transaction. If replicas ever appear, re-measure
  read-your-writes from the edge before letting anything destructive act on an ordinary read.

Decision records: `changes/archive/2026-08-25-record-uploads-in-database`,
`changes/archive/2026-08-26-migrations-preserve-their-data`,
`changes/archive/2026-09-07-adopt-bunny-cli-migrations`.

### Provisioning (once)

1. With the Bunny **account API key**, outside CI: an **S3-enabled** storage zone (DE), a Database, and
   the Edge Scripting app. Record its **script id** and a **deploy key**. Set the runtime secrets (table
   above) on the Edge Script.
2. GitHub secrets: `BUNNY_SCRIPT_ID`, `BUNNY_DEPLOY_KEY`, `BUNNY_DATABASE_URL`,
   `BUNNY_DATABASE_AUTH_TOKEN`, `BUNNY_STORAGE_ACCESS_KEY`. The account key **never** goes into CI.

### Operator warnings

- ⚠️ **There is no whole-zone storage reset, and there must never be one.** `snap-sync-dev` is the
  *only* zone. The deployed backend uses it, so it holds real TestFlight and App Store users' photos.
  Clean up **targeted only**: a fresh event id, a leave, or deleting one event's or one device's objects.
- Running `src/main.ts` directly targets the **real** zone and database and needs every secret. Use the
  local rig instead (see [`testing.md`](testing.md)).

### Edge Scripting limits worth knowing

- **30 s CPU** per request. CPU, not wall-clock, so moving bytes through is cheap. What would break
  it: buffering a whole body (`request.bytes()` overflows the **128 MB** isolate) or per-byte CPU work. The
  byte route holds at most two upload parts per request (`max(5 MiB, size ÷ 40)` each).
- **No documented wall-clock limit on the script, but the pull zone ends a request after 60 s without
  progress** (a stalled body, or a reply later than 60 s after the body ended — `OriginResponseTimeout`
  has no effect on an Edge Script origin, measured). That is what kills uploads on slow links, and why the
  byte route resumes (`docs/architecture.md`, "Resumable uploads").
- 10 MB script, 500 ms startup, **50 subrequests** per request, 128 env vars. ⚠️ Measured 2026-10-12:
  the 50 is **not enforced** today — 80 subrequests per request to APNs and to storage, sequential and
  parallel, and 150 to storage all succeeded. bunny's docs say a script that keeps exceeding a limit may be
  throttled. A large resumable upload exceeds it by design (one subrequest per part, about 40 at most, plus
  the fan-out below); everything else stays within it.
- **The wake fan-out is bounded by `FANOUT_MAX_RECIPIENTS` (40, `src/routes/support.ts`), not by the event's
  size.** Every libSQL call and every push is a subrequest. A v2 byte upload or manifest publish costs at most
  40 pushes + about 5 (the storage PUT, three or four statements, the token query, sometimes an FCM token
  fetch; the publish one more, recording the app version), whatever the member count. The byte upload records
  no app version for exactly this reason. An event of more than 41 devices wakes a random 40 per photo, and the
  others catch up as from a lost wake. A new call on these paths eats into that headroom. Decision record:
  `changes/archive/2026-10-12-remove-event-device-cap` (the device cap it replaced: `changes/archive/2026-10-05-raise-event-capacity`).
- **An event admits any number of devices, so photo volume is the next ceiling, and it is unmeasured.** A
  full union read (join, foreground, leave check) costs about 0.2 KB per asset. Around 100k assets in one
  event its rows and their JS objects approach the 128 MB isolate, and the phone's full read and planning grow
  with it. Measure before building for events that large.
- The relational store is **public preview**: 1 GB per database, up to **10 s of data loss** on primary
  failover, 32 766 bound parameters per statement. Acceptable because every row can be rebuilt by a
  device round-trip.

### Reading the api's log

bunny keeps only the Edge Script's **last 100 console lines** (a ring, not a time window), so the history is
the store's `request_log` table: one row per request, kept 30 days (`docs/architecture.md`, "The request
log"). `deno task logs` (in `api/`, `src/scripts/logs.ts`) reads it with the read-only token:

```
secrets-env -- deno task logs                              # the last 24 h, oldest first, as console lines
secrets-env -- deno task logs --status 5xx --since 7d      # --method --path --route --event --device --reqid --v --error <tag> --errors --slow <ms> --until
secrets-env -- deno task logs --stats route                # or hour · day · error · status · version
secrets-env -- deno task logs --field network=restricted    # any delivery-record field (`docs/architecture.md`)
secrets-env -- deno task logs --devices --since 30d        # each device once, at its last app version, per platform
secrets-env -- deno task logs --method SWEEP --since 7d    # what the nightly sweep completed and deleted
secrets-env -- deno task logs --live                       # the console itself, streamed (the account key)
deno task logs --db .localstore/api.db                     # a local rig's store
```

`--json` prints rows, `--limit` raises the 1000-line default (statistics read the whole window). The route a
statistic groups by is derived from the URL (ids → `:id`). `--live` reads the dashboard's undocumented
websocket; a 403 or an empty answer is the first sign it changed.

---

## 3. Scheduled jobs: the nightly sweep

The sweep is the only thing that deletes events. It runs outside the Edge Script, because the Edge
runtime has no scheduler and a whole-store walk would exceed 50 subrequests / 30 s CPU.

- **Workflow:** `.github/workflows/nightly-cleanup.yml`, cron `17 3 * * *` (03:17 UTC), plus
  `workflow_dispatch` with `dry_run` (`gh workflow run nightly-cleanup.yml -f dry_run=true`: logs what
  it would delete and deletes nothing) and `date` (the day whose request log is counted and reported,
  `-f date=2026-10-06`; yesterday by default). Concurrency group `nightly-cleanup`, never cancelled.
- **Program:** `api/src/scripts/sweep.ts`, resolved against `prod`. It imports the Edge Script's own
  `db.ts`, `lifecycle.ts`, `storage.ts` and config, so the rules cannot drift. It **marks from the
  database and deletes from storage**. It makes no request to the Edge Script and sends no notification.
  Members find out the event is gone on their next foreground fetch.
- **Event phase:** delete every event past its derived delete-by (the earlier of `max(createdAt, openUntil) +
  lifetimeSeconds` and `max(createdAt, startsAt) + eventStorageMaxSeconds`, the guarantee), and complete one that is **finished** (past its open-until date, every
  member still in it has shared and received everything), **empty** (has memberships and none are present) or
  past its clock (`max(openUntil, last join, last landing) + 3 days`). Emptiness is opportunistic, not promised.
  An event nobody ever joined is none of these. The decision runs inside an interactive transaction against the primary. One `DELETE` cascades
  memberships, assets and resources; a completion deletes the memberships, and with them the same.
- **Byte phase:** an event's bytes are one folder, `files/<eventId>/`. The sweep lists `files/`, then reads
  which events still live (present and not completed) **on the primary**, in that order — a folder listed
  had its event row committed first, and a stale read could delete a live event's photos. Every folder
  named by an event id whose event no longer lives is deleted with **one recursive `DELETE`**, rows having
  gone first by cascade. Any such folder it finds goes, so a crash between the phases, or a byte that
  landed just after the event completed, is healed by the next run. A device with no membership left
  loses its `devices` row **only after its last token has expired**. Deleting it earlier would push the
  device into a re-attestation loop every night.
- **What it did** is in the request log, not in a summary: each event it completes or deletes leaves one record
  in the same transaction (method `SWEEP`, `event=`, `outcome=completed|deleted`; `deno task logs --method SWEEP`),
  and its progress is in the job's log. A dry run writes no record and says what it would do.
- **Request-log phase** (`src/scripts/request-log-report.ts`): deletes `request_log` rows older than 30
  days and — when the previous UTC day (`[00:00, 24:00)`) had **any 5xx** — sends one Bugsink report (project 1, `platform=api`, fixed
  fingerprint `api-5xx-elevated` and fixed message `api: requests answered 5xx` — the day and its counts ride
  as the `day` tag and the extras — so a run of bad days is one issue that alerts on its first event and again
  after it is resolved). The report carries every 5xx row as its console line, newest first, cut at a
  512 KB budget (`omitted` counts the rest) to stay well under Bugsink's 1 MiB event cap. The DSN is the
  deployment's: the resolve step is handed `SENTRY_DSN`. ⚠️ **A report that did not leave fails the run** —
  including a run with no DSN to send with. A dry run prints the report instead.
- **Storage it touches:** only the `files/<eventId>/` folders — a folder not named by an event id is skipped.
  Never `site/`.
- **Failure mode:** best-effort per folder and per device. A single failed delete is logged, and the next night
  retries it; nothing counts it (accepted: decision record `changes/delivery-record`, D9). The run exits non-zero
  only on a systemic failure (auth, or storage cannot be listed at all) or a 5xx report that did not leave.
- **Before raising `minAppVersion`:** `deno task logs --devices --since 30d` counts each device seen once, at the
  app version it last declared, per platform (`PENDING_CLEANUPS.md`).
- ⚠️ The old guard that refused to sweep an empty store is gone. If the database stops describing this
  zone, the sweep would delete every byte in it.

Decision records: `changes/archive/2026-07-21-nightly-cleanup`,
`changes/archive/2026-07-24-decouple-event-window-from-lifetime`,
`changes/archive/2026-08-25-record-uploads-in-database`, `changes/per-event-storage-layout`.

---

## 4. CI

`.github/workflows/ci.yml` holds **every merge gate and every delivery**, as two sets of jobs that never overlap.
Triggers: push to any branch (tags excluded, and **no path filter**, so docs-only merges build and deliver too; `/ship`'s
`ship-gate/**` branches excluded), `workflow_dispatch` on any ref, and `workflow_call`, by which `/ship` runs `build`
alone before a PR exists (`docs/agents.md` §2). A newer push to a branch cancels that branch's older run; `main`'s runs queue instead.
`~/.gradle` and `~/.konan` are cached; signing material is **never** cached.

| Event | Jobs |
|---|---|
| push to a branch (the PR gate) | `build` · `ios` · `android` → `ci` |
| push to `main` | `ios-release` · `android-release` → `deliver`; `build-cache` → `reclaim-gradle-caches` |
| `workflow_dispatch` | `ios-release` · `android-release` → `deliver` (a branch delivery, §5) |

**Main re-tests nothing.** A merge is a rebase onto an up-to-date `main` (`/ship`, the ruleset's strict policy), so the
tree a push to `main` carries is the tree its PR's run passed. Main builds what it delivers, delivers it, and builds the
caches the next PRs restore — GitHub saves caches only from the default branch — in warm-up steps that fail nothing. A
dispatch is a delivery of a branch whose own push already ran the gates; it does not wait for them, and a red one does
not stop it.

**One macOS runner per run.** The account gets about three, and a main run that held two or three of them for 30+ min
queued the PRs behind it. So each platform is ONE job on either side, and both platforms have the same shape: on a PR
its artifact build and then every test on one simulator or emulator; on `main` its release build and the warm-up.

**Required checks: `build`, `ios`, `android`, `ci`, plus `check-label`** (§7, pull-request-triggered, its own file).
`/ship` owns the ruleset (read it with `gh api repos/stefanhoelzl/SnapSync/rulesets`) and requires every check that ran
on a PR, so a new gate joins it on the next ship by having run; a **renamed or removed** gate must be dropped in that
ship (`--drop-context`), because a required context never posted again freezes every merge. The aggregate `ci`
`needs:` every gate, runs `if: always()`, and fails unless each succeeded. None of the main jobs, `deploy.yml`,
`nightly-cleanup`, `screenshots` or `promote` may **ever** be required: none of them runs on a PR push.

**No gate `needs:` another**: each compiles what it needs, so a red gate never skips another's run. The shared
`commonTest` runs once, on the JVM, in `build`; each platform job runs only what its runtime alone can answer
(`docs/testing.md`, "Where each test runs").

| Job | Runner | What it does |
|---|---|---|
| `build` | ubuntu | `./gradlew build` (every target compiled, every JVM test, every architecture gate, every generated committed file written; needs Deno), that it left the tree clean (`git status --porcelain`, untracked files included; the fix is to commit what `./gradlew build` wrote — `docs/architecture.md`, "Generated files are written by the build"), and the checks with no Gradle: `openspec validate --specs --strict` (pinned 1.13.2), that no OpenSpec change is un-archived, the resolver's suite (§1), the listings' offline validation (§6), the api/ set and the migration rehearsal (§2, "Gates"), the site's build and `npm run check`. Each of those runs `if: !cancelled()`, so one red check hides no other's result. |
| `ios` | xcode-27 | The signed **Debug** `xcodebuild` archive of the device (`iosArm64`) app — the app's only device compile before merge (a Release-only failure shows up on `main`, where it stops the delivery; the pre-merge escape is a dispatch) — the archive and weak-link verifications (below), then `./gradlew iosPlatformTest` (every module's `iosTest` on the simulator, host `IOS_SIM_KEXE`), then, with that simulator shut down, the rig app built and the daemons stopped (`scripts/journeys-build ios`), `journeys run --platform ios` on the settled simulator: the in-app port contracts (`IOS_SIM_APP`) and the all-real journeys (below). |
| `android` | ubuntu (KVM) | Builds the device tests' APKs and the rig **release** APK (R8 and resource shrinking as the store build runs them; `local` deployment) with the `journeys` program (`scripts/journeys-build android`), stops the daemons, then on ONE Pixel 6 / API 36 emulator (`.github/actions/android-emulator`, settled before the first test: the cold boot's ANR dialogs answered while nothing runs, the full logcat kept on a failure): `connectedAndroidDeviceTest` for the short-of-full grant modules first, on the clean device, then `:adapter:android` and the crash reporter, with animations on and the transfer fixture served by the build (host `ANDROID_EMU`); then animations off and `journeys run --platform android` (below). |
| `ci` | ubuntu | The aggregate above. |
| `ios-release` | xcode-27 | The signed **Release** archive (the computed marketing version, the build number), the archive and weak-link verifications, the dSYMs parked as `dsyms-<build>` (§5), and the signed IPA exported and handed to `deliver` (1-day retention). On `main`, then the warm-up: the Debug device framework links (`ios-archive`), the simulator test executables (`linkDebugTestIosSimulatorArm64`), the `~/.konan` save, the rig app built as `ios` builds it (`scripts/journeys-build ios`) and its link caches saved, and the settled simulator settled and saved when its key misses. |
| `android-release` | ubuntu | The store **bundle** (`bundleRelease`, channel `release`, the DSN, the computed version, the build number as `versionCode`) and its R8 mapping; asserts the DSN is in the bundle's dex (compared, never printed) and hands the unsigned bundle, mapping and version to `deliver` (1-day retention). |
| `deliver` | ubuntu | Both stores (§5): the bundle signed with the upload key to Play, then — `if: !cancelled()`, so one store's failure does not keep the build from the other — the IPA to TestFlight through the pinned `asc` (no Mac needed). |
| `build-cache` | ubuntu | On `main`: `./gradlew build`, the device tests' APKs and the rig release app, to fill the Linux Gradle cache `android` and `android-release` read. Nothing needs it. |
| `reclaim-gradle-caches` | ubuntu | On `main`, once both writers succeeded: deletes every `gradle-*` cache entry this run neither created nor restored — setup-gradle saves new ones per commit and never deletes the old (~4.7 GB superseded, measured 2026-10-14). |

**The iOS journeys** (`:test:journeys`). `scripts/journeys-build ios` builds the rig app (`-Psnapsync.rig=true`, `local`
deployment), ad-hoc signs it (`scripts/sim-sign`) and installs the `journeys` program, then the daemons stop. **Nothing
overlaps the build**: only after it is the simulator booted (a booting simulator slows the build several-fold, and a
second fresh one's first-boot work tripled the job). The simulator is **one**: the runner image's pre-created iPhone 17
(`journeys find-device`), restored by `.github/actions/settled-simulator` as `journeys settle` left it — booted once,
the daemons nothing tested needs disabled (`device/Settle.kt`, which keys the cache), the photo library migrated, shut
down clean. Then `journeys run --platform ios`: a local `api/` on a fresh filesystem store (warmed with one request),
Photos opened so the library's first-use preparation starts while the app installs, photo access granted (pinned
`applesimutils`), `scripts/transfer-fixture.py` started and the app launched on a free rig port. A timestamped
**photo-library readiness** stage then makes the first library write (an asset dated outside every contract's window),
because a fresh simulator's library takes minutes to accept one and that wait belongs to the platform, not to the first
contract. It then waits for the system library's **background migration** to complete — a system task `assetsd` runs
when the scheduler chooses, which holds every library write while it runs (96–184 s measured) and so failed whichever
clause was writing — on that task's completion event in `assetsd`'s own log (`PhotoMigrations`), never on a timer. It
then checks the vocabulary and the baked backend, runs every registered port contract over the rig (host
`IOS_SIM_APP`), the all-real journeys in the program's own JVM, and the contracts under each grant short of full. Fails
on any `Failed`/`Diverged`/`NotWithin` clause, a refused run, an empty registry, a failed journey (printing its
assertion message), or a fixture, backend or app that never answers (with a screenshot and the app log). Evidence
(`build/ios-journeys/`): the stages, the outcome tables, the fixture's request log, the backend's output with a
per-request log, host memory/CPU samples and the program's own JVM's, host and simulator crash reports. Decision
record: `changes/archive/2026-09-25-one-simulator-journeys`.

**The Android journeys** run on the same emulator as the device tests: a local `api/` reversed into the emulator, the
rig app granted the photo library before its first launch, an adapter choice real for every system Android has an
adapter for (only the crash reporter and the iOS-only upload-job queue and extension registration mocked), the
vocabulary check, then the same journeys in the program's own bare JVM — and last the force-stop journey: the heartbeat
pending, gone after `am force-stop`, a photo taken while stopped, and once the app is opened again the photo shared and
the heartbeat back. Evidence: `build/android-journeys/` (stages, resources, the backend's and the app's logs).

**Caches.** Only `main` writes them. The Kotlin/Native cache is one family, `-device-`: both iOS jobs restore it inside
`.github/actions/ios-archive` (and `screenshots.yml` reads it), and `ios-release` saves it after its simulator warm-up, so it holds the device and the
simulator library caches both (a second family was a ~0.9 GB copy of nearly the same caches). The primary key carries
the run id so it never hits and every save writes fresh, deleting the family's superseded entries. The Gradle caches:
`build-cache` writes the Linux one, read by `android` and `android-release`; `ios-release` writes the macOS one, read
by `ios` (`GRADLE_BUILD_ACTION_CACHE_KEY_JOB`). The rig app's two Kotlin/Native incremental-link caches
(`kotlin.incremental.native`, `gradle.properties`), which no Gradle cache holds, are one `ios-rig-ic-` entry
`ios-release` saves on success (one that names a source file since renamed or moved fails the link;
`scripts/journeys-build` then links once more without it); the settled simulator and the SwiftPM checkout are entries of their own.

**Archive verification** (every archive, in `.github/actions/ios-archive`): read the bundle id, `uploadBase`, APNs environment,
crash-reporting environment and DSN back out of **both** the app and the nested `.appex`, and compare
each to the resolver's output. The DSN is compared without being printed. Also require each bundle's
`Info.plist` `BackgroundUploadURLBase` to be **exactly equal** to its rendered `uploadBase`. It must be
equality, never a prefix test, because an empty string passes a prefix test. A resource that reached only
one bundle, or a value truncated by a grammar, fails the run here instead of producing a silent build.

**Weak-link verification** (every run, `scripts/check-weak-links.py`; also the last step of `.ios-device.yml`'s
build line): neither bundle's executable may **strongly** import an Objective-C class newer than its own
`MinimumOSVersion`. Clang weak-imports such a class by itself; Kotlin/Native does not, because it has no notion of
availability. So a class the app's Kotlin reaches is a strong import, and on an older iOS dyld kills the process
before any of our code runs. The script asks clang itself, per framework and at the bundle's minimum OS, which of the
strongly imported classes it would have weak-imported. Any such class fails the run. The fix is
`-weak_framework <F>` in that target's `OTHER_LDFLAGS`. This is why the app target weak-links **Photos** in both
configurations. A shipped app never reaches the iOS ≥26.1 upload-job classes, because Kotlin/Native's dead-code
elimination drops that path. A rig build does reach them: it links the extension's root and the in-app
upload-job contracts into the app. Before the weak link, it died at launch on the iOS 18 XS with
`Symbol not found: _OBJC_CLASS_$_PHAssetResourceUploadJob` (2026-10-03). The extension's minimum OS is 26.1, so its
strong imports are correct. The check covers classes only: a newer C function or constant would get past it.

---

## 5. TestFlight and Play internal delivery

**Every merge to `main` uploads a signed build to internal TestFlight and to Play's internal testing track**,
automatically, docs-only merges included. It reaches **no external tester**: the builds go to TestFlight's internal
`development` group and Play's internal testers only. Real users get builds only through the store release (§6). A
**branch dispatch** delivers to TestFlight the same way, but on Play it goes out as an internal-app-sharing link and
never reaches the internal track (below).

- **`deliver`** (in `ci.yml`, Linux, `needs:` `ios-release` and `android-release`): uploads to both stores, Play first,
  then TestFlight with `if: !cancelled()`, so one store's failure does not keep the build from the other. The IPA is
  the one `ios-release` exported from its archive; the pinned `asc` (`asc_fetch.sh`) uploads it through the App Store
  Connect API, waits for the build to process and attaches the note (`asc builds upload --test-notes … --wait`), with no
  group assignment and no beta-review submission. **No gate runs on `main`** (§4): the delivered tree is the one its PR
  passed. A release build that fails uploads nothing to either store. The job is **not** required and does **not** use
  `continue-on-error`: a failed delivery shows red and blocks nothing. It replaced the two deliver jobs that waited for
  a re-run of every gate (`changes/archive/2026-09-25-deliver-needs-ios-contracts`).
- **"What to Test" note**: `<PR title> (#<num>, <short sha>)`, resolved through
  `GET repos/{repo}/commits/{sha}/pulls`. It falls back to `<head subject> (<short sha>)`. On a dispatch
  it uses the operator's note, or `<ref> (<short sha>)`. Arbitrary text reaches the shell only through
  environment variables.
- **Branch dispatch = a real TestFlight build of a branch**: `gh workflow run ci.yml --ref <branch>
  [-f what_to_test="…"]`. It follows every rule of a `main` delivery (Release, production APNs, DSN, dSYMs, internal
  group only). Use it for anything only a distributed build can do, for example the hidden
  diagnostic dump.
- **Build numbers**: `CFBundleVersion` = Android's `versionCode` = `ci.yml`'s `github.run_number` +
  `BUILD_NUMBER_OFFSET` (2000; monotonic across refs) — one number names one run's build in both stores, and an
  Android crash report's `dist`. (Play had seen only `versionCode` 1, the manual first upload.) A local Android build
  is `versionCode` 1, set through `-Psnapsync.versionCode`. Earlier builds (all below 2000) were numbered by the retired `ios.yml`'s run number, and App Store Connect refuses
  a build number not above the last one for the same version, so the new workflow's count starts above it. Never
  lower the offset.
  `MARKETING_VERSION` = `max(floor, latest vX.Y tag with minor + 1)`, compared as integer tuples
  (`v0.9 → 0.10`), computed by `scripts/marketing-version.py` in both `ios-release` and
  `android-release` — the iOS `MARKETING_VERSION`, and Android's `versionName` and declared `APP_VERSION`
  (`-Psnapsync.versionName`); every other build declares the floor. The floor is committed in `Config.xcconfig`, so a major jump (`→ 1.0`) is a PR that
  raises the floor.
- **The Play half of `deliver`**: downloads the bundle `android-release` built, keeps its R8 mapping as artifact **`r8-mapping-<build>`** (90 days), signs the bundle with
  `jarsigner` and the **upload key** (Play re-signs it with the Google-held app signing key — the certificate prod's
  `androidSigningCertDigests` pins — and adds its automatic-protection code). On a **push to `main`** it uploads it with
  `.github/scripts/play_release.py deliver`: ONE Play edit that uploads the bundle, makes it the internal track's one
  release (named `<version> (<build>)`, status `completed`, the same note as TestFlight's cut to Play's 500
  characters) and commits — or, on any failure, is deleted, so nothing half-lands. Not required, no
  `continue-on-error`: a failed upload shows red and blocks nothing, and the next delivery carries a higher number.
  The internal track serves only its **latest** release, so a **branch dispatch** never touches it: it uploads the same
  signed bundle through **internal app sharing** (`play_release.py share`; no edit, no track, no listing) and puts the
  install link in the run's summary with the build number, branch and short sha, and a QR code of it (drawn by the
  public api.qrserver.com, since a summary renders no `data:` image; the link opens only for the Console's email list). Play re-signs a sharing build with a
  second Google-held key, and prod's `androidSigningCertDigests` lists that certificate too — a deliberate widening:
  without it a link-installed build cannot attest, so it cannot create or join an event, and uploading one needs Play
  account access anyway. The digest also lands in `/.well-known/assetlinks.json`, so event links open a link-installed
  app as well. `share` fails the step (the link still reaches the summary, marked) when Play signed with a certificate
  `android.json` does not list. Setup, measured 2026-10-02: the internal-app-sharing terms must be accepted once in the
  Console (until then every upload is `400 TOS_NOT_ACCEPTED`), the Console's internal-app-sharing settings restrict
  installs to an email list, and each tester's Play Store needs its "Internal app sharing" toggle (Play Store →
  Settings → About → tap the version seven times → Settings). ⚠️ A sharing build is signed with another key, so it
  cannot update the Play-installed app: over it, Play offers to **uninstall** the installed one and then installs
  the link build (measured 2026-10-02, over the closed-track build), which wipes that install's local state. The
  different key also means a different `ANDROID_ID`, so the backend sees it as a **new device**: switching between the Play build and a link
  build enrols afresh, and each enrolment counts against an event's device capacity. The
  mapping is not uploaded to Play; `/bugsink` retraces against the artifact. `play_release.py status <package>` lists
  every track's releases read-only. No delivery touches the Play **store listing**; a promote writes it (§6, "Google
  Play listing delivery"). Secrets:
  `PLAY_UPLOAD_KEYSTORE_BASE64` / `PLAY_UPLOAD_KEYSTORE_PASSWORD` (PKCS12, alias `upload`, key password = store
  password), `PLAY_SERVICE_ACCOUNT_JSON` (service account `play-ci`; locally `PLAY_SERVICE_ACCOUNT_KEY` through
  secrets-env).
- **Signing**: two persistent certificates imported into an ephemeral keychain by the
  `ios-archive` action, in `ios` and `ios-release` both: Apple Distribution **and** Apple Development. `archive` also provisions a
  development identity, so without the imported Development cert CI would mint a new one every run and
  hit Apple's per-account cap. Provisioning profiles are cloud-managed through the **Admin** App Store
  Connect API key and `-allowProvisioningUpdates`. No fastlane, no `match`.
  Secrets: `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_API_PRIVATE_KEY` (raw `.p8`), `SIGNING_CERT_P12_BASE64`
  / `SIGNING_CERT_PASSWORD`, `SIGNING_DEV_CERT_P12_BASE64` / `SIGNING_DEV_CERT_PASSWORD`. The Team ID is
  committed in `Config.xcconfig`.
- **Uploadability**: a 1024×1024 opaque icon, and `ITSAppUsesNonExemptEncryption = NO` with
  `ExportOptions.plist` `method: app-store-connect`, so nothing waits on a compliance prompt.
- **Channel discriminator.** `SNAPSYNC_CHANNEL` is `release` on delivering runs and `dev` otherwise. The
  resolver derives from it the APNs environment (`production` / `sandbox`, both `APS_ENVIRONMENT` and
  `APNS_ENV`), the crash-reporting environment, and whether a DSN is emitted at all. These values cannot
  disagree. Branch-gate Debug archives and the dev build loop are sandbox with no DSN.

### Crash-reporting DSN and dSYMs

- `SENTRY_DSN` is a GitHub secret, declared as a **build-scope** env reference in `prod-core.json`, and
  rendered **only** into `Deployment.plist` (iOS) and `build/deployment.json` (Android, read into `BuildConfig`
  as escaped string literals) and **only** when the channel is `release`. Never into `deployment.properties`:
  its values are interpolated raw, like the xcconfig's. A stray export on a dev build still produces no DSN.
  No DSN means the SDK never starts, and a bug report is saved on the phone instead of sent. On Android only
  `android-release` resolves `release`. ⚠️ Injecting `SENTRY_DSN` on a dev `xcodebuild` line does nothing, because a build
  setting cannot substitute into a bundled resource. Dispatch the branch instead.
- The **api** carries the same DSN in its `prod` and `maintenance` bundles (`api/src/deployment.ts`), for
  uncaught exceptions only (`docs/architecture.md`, "The request log"; decision record
  `changes/api-request-log`). The nightly sweep resolves `prod` with it too, for its one daily 5xx report
  (§3). Every `deploy.yml` step that resolves (`deno task bundle*` re-resolves) is
  handed the secret on its own; `local` names none, so a dev rig or a test backend reports nothing. A
  reported api frame is a line of the bundle: `bundle-<sha>`'s `main.js.map` maps it back.
- The Bugsink instance ingests no dSYMs. `ios-release` publishes each delivered build's dSYMs as
  artifact **`dsyms-<run_number>`** (= `CFBundleVersion`, 90 days, the platform maximum). The `/bugsink`
  skill symbolicates against it on Linux and fails loudly once it has expired. Copy dSYMs somewhere
  permanent at promote time for any version that must outlive 90 days.
- The Android store build is R8-obfuscated, with line numbers kept (`app/android/proguard-rules.pro`). The
  entry points and tap intents keep their class NAMES, which are the `entry_point` tag, the `[Trigger]` log label and
  the entry events' `entry` (`verifyEntryNames`, on `check`, holds every release's mapping and dex to it).
  `deliver` publishes each delivered build's mapping as artifact **`r8-mapping-<build>`** (= `versionCode`
  = the event's `dist`, 90 days); `/bugsink` retraces against it with R8's own `retrace`, and fails loudly once it
  has expired.

### Crash reports and the diagnostic dump

- **What reports** (capability `privacy-security`): production builds report crashes and `Error`/`Assert`-severity
  lines (lower severities ride as breadcrumbs), in **both** iOS processes, through the `CrashReporter` port that
  `startProcess` starts as every composition's first act. Ids ride **in full** (the operator already holds every
  event's unencrypted data; an encrypted event's key never reaches a line, by type — `InviteText`, `EventKey`), and
  SnapSync's own ids — `event`, `device`, `process` — ride in every report's `snapsync` section, apart from the SDK's
  own `event_id`; the SDK's random per-install `user.id` counts the installs a problem affects. A failed line is
  titled by its event (`ReportedFailure: <event>`, or the event alone with no cause), grouped by its tag and event
  (the fingerprint), never by an id. Triage is the `/bugsink` skill.
- **The diagnostic dump**: double-tap the "SnapSync" label at the top of any screen → a confirm dialog → one dump
  reaches Bugsink: the `snapsync` ids, state, counts and the tail of BOTH processes' logs (~700 KB), sent
  **verbatim**. A fact or a log that could not be read is written `failed (<reason>)`, never left blank. It is
  deliberately invisible: no button, no semantics. On a build with no DSN the sheet says so, and **Save** keeps the
  report on the phone instead: `diagnostic-report.json` in the app's Documents, replaced by each report and pulled
  like `debug.log`. To exercise the sending path, dispatch the branch (§5). Each report is its own issue, titled
  `Bug Report: <what the member wrote>`.
- **The DSN lives in `Deployment.plist`, never `Deployment.xcconfig`**: in an xcconfig `//` opens a comment, which
  silently truncated the DSN to `https:` and shipped four mute TestFlight builds (644–673). The `ios-archive` action reads all four
  deployment values back out of the app **and** the `.appex` after archiving, so a truncated value or a resource that
  missed a bundle fails the run.
- **Bugsink's limits, measured against the hosted instance (2026-07-29)**: it **drops attachments entirely**, caps
  an event at `MAX_EVENT_SIZE` = 1 MiB judged on the decoded body (the gzip wire size says nothing), and stores 340 KB
  context strings byte-identical.
- ⚠️ **An over-cap event is not dropped; it blocks the queue.** sentry-cocoa deletes a cached envelope only on a
  `200` and sends the oldest first, so a rejected one stays in the process's `Caches/io.sentry`, is re-sent on every
  trigger, and blocks every report behind it, across launches, until `maxCacheItems` (30) newer envelopes evict it.
  Nothing on screen says so (`SentryHttpTransport.m` at 8.58.2; M7 in
  `changes/archive/2026-09-23-diagnostics-reporter-contracts`). So every outgoing event is bounded **by
  construction** (the caps sit in the domain's `EventBounds`, `crash/`), and the `CrashReporter` contract's
  `WIRE_WORST_CASE_DUMP_ARRIVES` clause fails `ios`'s platform tests if they stop fitting.

Decision records: `changes/archive/2026-07-14-gate-testflight-on-tests`,
`changes/archive/2026-07-19-remove-alpha-testflight-promotion`,
`changes/archive/2026-07-21-restore-testflight-build-note`,
`changes/archive/2026-07-21-debug-branch-gate-archive`,
`changes/archive/2026-07-21-add-crash-reporting`.

---

## 6. Store release and metadata

### Promote a build you already tested

```
gh workflow run promote.yml -f build_number=2140 -f dry_run=true            # stop after the preflights
gh workflow run promote.yml -f build_number=2140                            # App Store + Google Play (the default)
gh workflow run promote.yml -f build_number=2140 -f android=false           # App Store only
gh workflow run promote.yml -f build_number=2140 -f ios=false               # Google Play only
```

`build_number` is the build's `CFBundleVersion` and its Android `versionCode`: `ci.yml`'s `run_number` + 2000
(`BUILD_NUMBER_OFFSET`), or, for a build at or below 2000, the retired `ios.yml`'s `run_number`.
There is no `version` input: the store version is **derived** from the build's own marketing version, read from
App Store Connect's build N **for either store** (Play's API carries no version name; both platforms build one
version line). The stores are checkboxes: `ios` and `android`, both default on; neither is
refused. Play's target is the workflow constant `PLAY_TRACK`, `production` (it was `alpha`, closed
testing, until Google granted production access in 2026-11). A promote **always submits**; there is no submit flag. The workflow is a single `ubuntu` job: no Xcode,
no Gradle, no signing, only the existing Admin ASC key and Play service account. Order of steps:

1. Resolve build N in App Store Connect and derive `X.Y`. It must match `^\d+\.\d+$`. Also read whether the `X.Y`
   record already left the editable states **with build N** (a rerun after the App Store submit); with another
   build, fail.
2. **Refuse if tag `vX.Y` already exists.** This happens before any store change.
3. Resolve the origin commit: `build_number` → the delivering run on `main` (`ci.yml` run `build_number − 2000`
   above the offset, otherwise the retired `ios.yml` run `build_number`, by its workflow id) → `head_sha`. If it cannot be resolved, fail; never guess.
4. With `android`: require Play to hold a bundle with `versionCode` N (`play_release.py has`) — asked of the bundle
   list, since the internal track keeps only its latest release.
5. Derive the release notes for both stores (§7). Apple's over 4000 characters fails here, having changed nothing.
6. With `ios`, unless already submitted: find or create the `X.Y` version record and attach the build (idempotent).
   A **newly created** record gets the committed copyright (year of first publication). An existing record's
   copyright is left alone. Upload the listing screenshots, one set per store locale: that locale's use-case graphic
   first, then the app captures composed from `screenshots/ios/*.png` (English in every locale) under
   `metadata/screenshots/<locale>.json`'s headlines (ImageMagick). Only an **editable** version is written to, and
   each set is **replaced**. The upload refuses a locale the version lacks, so each committed locale missing from
   the version is created first (`asc_lib.sh`'s `asc_ensure_localizations`). That only happens in a locale's first
   release. Then apply the committed listing text to every localization ("Listing metadata" below), which fills a
   just-created locale too. Apply the `whatsNew` to **every** localization: the same English notes, created for a
   committed locale the version lacks. What's New stays English by decision (capability `localization`), and Apple
   refuses an update while any localization lacks it. Then apply the App Review details (notes from `metadata/review/notes.md`;
   contact details from secrets because the repo is public; "no demo account").
7. **Preflight** every selected store before either submit: `asc review doctor` must report no blocking check;
   Play validates an edit holding the exact release the submit will commit, with the store listing's differences
   ("Google Play listing delivery" below), then the edit is deleted.
   `dry_run` stops here.
8. **Submit Play, then the App Store.** Play: `versionCode` N becomes `PLAY_TRACK`'s one release, named
   `X.Y (N)`, status `completed`, with the compact notes and the store listing's differences, in a fresh edit —
   skipped when the track already carries N (its listing landed with it). App Store: `asc review submit` — skipped when step 1 found it submitted. Play goes first because its commit is
   all-or-nothing and it is the likelier refusal, so a refusal there leaves nothing in front of App Review.
9. **Last**, once every selected store accepted: create tag `vX.Y` on the origin commit, its message naming the
   build and the stores (`release 0.12 (build 2140): ios, android`). "Accepted" is the submission going through;
   both stores review afterwards, and a review split ships that version on one store only.

Operator rules:

- ⚠️ **Never push a `vX.Y` tag by hand.** Tags trigger nothing (`ci.yml` and `deploy.yml`
  ignore tags), and a tag that already exists makes that version **permanently unreleasable**, because
  step 2 refuses it.
- ⚠️ **A promote is single-shot per version.** After it succeeds, the tag blocks a re-run, and a store left out
  never gets that version. Correcting an already-promoted version's screenshots or release notes is a **manual
  console upload**. A **failed** run leaves no tag and is simply dispatched again: before the Play commit nothing
  was submitted; between the two submits the rerun skips Play; at the tag it skips both.
- **The draft-app phase is over.** While the Play app was a draft (never published), Play refused any release
  outside the internal track that was not itself a draft — measured 2026-10-01: *"Only releases with status draft
  may be created on draft app."* The first closed release (build 2118) was therefore sent by hand in the Play
  Console; Google approved it on 2026-10-02, and since then an `android` promote passes Play's preflight (dry run of
  build 2128, run 37003660144). This only matters again for a brand-new Play app.
- Play's API can answer a transient `5xx` (a `503` on `edits:validate` was seen 2026-10-02). Nothing was committed;
  re-dispatching (or re-running the failed job) completes it.
- ⚠️ `asc review doctor` is not the whole preflight. It once passed a version that `asc review submit`
  then refused (missing `en-US: whatsNew`, run 30632785849). A green gate does not guarantee the submit
  will pass.
- Provenance is not re-checked at release. It is guaranteed at upload, because only green `main` commits
  (and deliberate dispatches) reach App Store Connect. ⚠️ Step 3 resolves only runs on `main`, so a
  branch-dispatched build has no resolvable origin and fails at step 3.
- Concurrency is ONE group for every promote, queued, never cancelled: the tag is per version, so two builds of one
  version must not race to it, and a cancel between the two submits is the worst place to stop.

### Icons and store art

`scripts/appicon.py` is the icon's one master: its geometry draws every icon and store image, and nothing is traced
from a bitmap. One run writes:
- the iPhone icon (`Icon-1024.png`);
- Android's adaptive launcher icon: VectorDrawables under `app/android/src/main/res/` (gradient background, the mark
  inside the 66dp safe circle, and a monochrome layer for themed icons);
- Play's 512×512 icon (`metadata/play/images/icon.png`).

Every output is committed and none may be edited by hand. Change the geometry or the colours and re-run.
`--check` asserts the vector path still matches the raster mark.

**The use-case graphic** is the other store art: two generic phones on the brand green, one camera taking a photo
and it arriving in the other's gallery, with the tagline. `metadata/graphic/graphic.py` builds it as HTML and
`uv run metadata/graphic/render.py` renders it in headless Chromium into committed PNGs. The three that carry words
feed a store page, so they are rendered once per store locale (`metadata/screenshots/<locale>.json`): Play's 1024×500
feature graphic (`metadata/play/images/<locale>/featureGraphic.png`) and the first store screenshot for each store
(`metadata/graphic/<locale>/frame-appstore.png` 1320×2868, `frame-play.png` 1080×1920). The rest are rendered once,
from `en-US`: the landing page's hero
(`metadata/graphic/site-hero.png`, the feature graphic's composition without words, which the page sets as text,
and `site-hero-narrow.png`, the phones alone on a transparent background for phone-width pages),
and the store screenshots' background for each store (`bg-appstore.png`, `bg-play.png`): the graphic's gradient alone,
which `compose_screenshots.sh` lays every app capture on, so all four frames of a set share one green. Its words are
the `tagline` in each locale's `metadata/screenshots/<locale>.json`. Each render carries the tagline it was made with,
and the `build` gate (`metadata/graphic/check.py`) fails when a locale's JSON has moved on (or a locale was added)
without a re-render. Look at every locale's render: a longer translation wraps differently. The phones must stay generic (no Dynamic Island, no Apple layout): Apple allows its
hardware in listing images only as a photograph of the real product.

### Listing metadata

- **One source for both stores.** `metadata/listing/<locale>.json` holds the copy the App Store and Google Play
  share: the name, the description and the marketing, support and privacy-policy URLs. It also has an `apple`
  section (subtitle, keywords, promotional text) and a `play` section (short description).
- **One file per language the app speaks** (capability `localization`): `en-US.json` and `de-DE.json`, named by
  store locale. `./gradlew nativeStrings` fails while the file set disagrees with the app's languages
  (`nativeStrings { storeLocales }`) or a translation's keys differ from `en-US.json`'s (`docs/architecture.md`,
  "Localization"). Every step below loops over the files, so a language reaches both stores with no script change.
  What stays English, in every language: the app screens in the screenshots, What's New (below), the review notes.
- **Rendering.** The resolver renders it into `build/metadata/`: App Store Connect's strict-schema files
  (`app-info/`, `version/current/`) and Play's fields (`play/`: title, short and full description, contact
  website). No store's file is committed.
- **Placeholders.** `{{domain}}` is the deployment's domain. Any other `{{word}}` is looked up in the source's
  optional `words`, which gives each store its own wording. None is used today: the copy says "gallery" on both
  stores (`metadata/messaging.md`, the wording reference every surface follows). An unknown word, or one with no
  wording for a store, fails the resolver before it writes anything.
- **The listing's validation** (`ci.yml`'s `build` gate, every push, no credentials): character
  limits (description ≤ 4000, keywords ≤ 100, promotional text ≤ 170, whatsNew ≤ 4000, subtitle ≤ 30),
  URL syntax, and **unknown keys**; then `scripts/validate_play_listing.py` checks Play's half (title ≤ 30, short
  description ≤ 80, full description ≤ 4000, nothing left unfilled), since Play has no offline validator. The tool's
  schema is closed. That is why the review notes and the
  screenshot headlines live in their own files: a new key in the canonical files would fail this gate
  and block merges.
- **The App Store apply, at promote** (`asc_metadata_apply.sh`, step 6 of §6): resolves the **editable**
  version (`PREPARE_FOR_SUBMISSION` / `DEVELOPER_REJECTED`) at run time, never through a stored id, and
  overwrites the fields that are present. The committed file wins over console edits. It never touches a
  version in review and never creates one. An **omitted** field is never deleted. That is what keeps it from
  clearing the release's `whatsNew`, which the committed files deliberately do not carry. It runs only at promote,
  like the screenshots and Play's listing: a merged listing change waits for the next release. It once ran on every
  push to `main` (`deploy.yml`), where it could act only while an editable version happened to exist, and nothing
  re-ran it once it failed. 0.7's last merge-time apply did: Apple answered its create of the de-DE localization with
  an error yet created it without the text, `asc`'s retry got "already exists" (2.8.2 does not fall back to an
  update), and the version reached `asc review doctor` with an empty de-DE. At promote the apply runs after the
  screenshot upload has created every missing locale, so it only ever updates, and a retried update cannot collide.
- The `asc` CLI is pinned and SHA-256 verified (`.github/scripts/asc_fetch.sh`). No fastlane, no Ruby.
  App previews (video) are manual.

### Google Play listing delivery

- **At promote, inside the Play release's edit.** Play's listing is one per app, not per version or track, so
  nothing in Play ties it to a release. It once followed `main`, written by every merge's Play delivery, and so
  ran ahead of the build testers could install: a merged screen redesign reached the listing while the closed track
  still served the previous version. It is now written only by `promote.yml`, like the App Store's version-bound
  listing. With `android`, the promote renders the listing (`build/metadata/play/<language>.json`, one per language),
  checks it, and stages per language the committed icon and that language's feature graphic. It composites each
  language's phone screenshots from `screenshots/android/` under that language's headlines (the `play` target).
  Play keeps every image per language, so each language's set is compared and written on its own. All of it comes from the promote's own checkout (the dispatched ref), as the App Store screenshots do.
  `play_release.py promote … --listing … --images …` then compares each part with what Play holds, inside the edit
  that releases build N to `PLAY_TRACK`:
  - each language's three text fields, by value;
  - the contact website, and the contact email from the `ASC_REVIEW_CONTACT_EMAIL` secret (the App Store review
    contact; never committed, never printed);
  - each language's image sets, by the sha256 Play lists, which is the uploaded file's own (measured).

  A language Play holds that is not committed is left alone; removing one is a Console decision. The release notes
  are `en-US` only: Play shows the default language's notes in every other.

  Only a difference is written. A promote that changes no copy and no image therefore sends Play no listing change to
  review. The listing rides in the release's ONE edit because committing an edit invalidates every other open one.
  Merges and branch dispatches never touch it, so a merged listing change waits for the next promote.
- **One edit, one fate.** A listing Play rejects fails the promote's Play preflight, before anything is submitted
  anywhere. The `build` gate checks Play's limits on every PR so that this stays theoretical.
- **Preview before promoting.** `uv run .github/scripts/play_release.py listing-diff <package> build/metadata/play <images
  dir>` (under secrets-env) prints what would change. `--try` also writes it into an edit that is then deleted, never
  committed, so Play validates it.
- **Not in the API, so set by hand in the Console:** the privacy-policy URL, the category and every App-content
  declaration. `metadata/play/declarations.md` records each answer and why.

### Screenshots

Six committed raws in `screenshots/ios/` (3 states × light/dark) feed **both** the App Store listing
(uploaded at promote time only) and the `site/` landing page (on merge). A merge that changes them
changes **no** listing; neither does one that changes `screenshots/android/`. The raws show the English app and
serve every store locale; only the headline over them and the opening graphic are the locale's (capability
`localization`). Each capture is the **real app** — the rig build on a simulator — in a state its real
reduction reached: `screenshots.yml` sets its launch adapters to mock every system but the screen and the app's
foreground life, and `:test:integration`'s capture drives it to each state through the control channel (`Shots.kt`:
`create`, `joining`, `in_sync`) and captures it light and dark. The backend, the photo library, the Keychain and App
Attest are all mocks, so no real member's content can reach the listing. The clock is mocked at a fixed instant and the
status bar overridden, and the event id the `in_sync` QR encodes is fixed, so an unchanged UI captures identically —
save the simulator's anti-aliasing of the Dynamic Island's rim (≤~120 pixels, each ≤2/255), which is noise. `ShotsTest` runs the same scenarios on the JVM
host inside `build`, so they cannot rot between dispatches.

```
gh workflow run screenshots.yml --ref <branch>          # ~11-19 min
RID=$(gh run list -w screenshots.yml -L1 --json databaseId -q '.[0].databaseId')
gh run download "$RID" -n screenshots-raw -D screenshots/ios   # refuses to overwrite: download elsewhere and copy
# LOOK AT THEM, then: git add screenshots/ && git commit
```

**Android** has its own six raws in `screenshots/android/`, the same three states captured the same way from the
Android rig build on an emulator, by `screenshots.yml`'s `android` job. It uses the DEBUG build, because the capture
resets the mocked systems' saved state through `run-as`; the status bar is SystemUI's demo mode. They feed only the
Google Play listing: `compose_screenshots.sh`'s `play` target puts the use-case graphic first (`CONCEPT_FRAME=off`
leaves it out of a target), then composites the light set with the same headlines onto a
1080×1920 (9:16) canvas, since a raw 1080×2400 breaks Play's 2:1 limit, and a promote uploads them when they changed
("Google Play listing delivery" above). The landing page keeps the iPhone raws. An unchanged UI captures byte-identically on the emulator too.

```
gh workflow run screenshots.yml --ref <branch>          # both jobs
RID=$(gh run list -w screenshots.yml -L1 --json databaseId -q '.[0].databaseId')
gh run download "$RID" -n screenshots-android-raw -D screenshots/android
```

⚠️ **Looking at them is the only check there is.** A system notification ("Ready for Apple
Intelligence") landed in 1 of 2 runs under the forge; the rig path reuses the same pre-booted simulator, so the risk
is unchanged. Re-dispatch if one does. On an unchanged UI every raw comes back identical, `create` included, bar
that Dynamic Island noise. A
headline or size change needs no re-capture.

Decision records: `changes/archive/2026-07-19-promote-appstore-builds`,
`changes/archive/2026-07-16-dispatch-driven-release-and-submission`,
`changes/archive/2026-07-16-close-appstore-submission-gaps`,
`changes/archive/2026-07-15-sync-appstore-metadata-from-repo`,
`changes/archive/2026-07-30-upload-screenshots-on-promote`.

---

## 7. Changelog labels

The App Store "What's New" text is **derived from labelled pull requests**. App Store customers read it
verbatim, so the label is a statement to customers. Every PR carries exactly one of:

| Label | Meaning | Release-notes heading |
|---|---|---|
| `enhancement` | a user can experience something new | **New** |
| `bug` | a user-visible symptom is gone | **Fixed** |
| `internal` | no customer sees this | excluded |

**The three places that must agree on these names.** Nothing checks them against each other, so change
all three together or none:

1. **`.github/scripts/release_notes.py`**: `CATEGORIES` (label → heading, in output order) and `EXCLUDE`
   (`internal`). This is the **only** place that maps a label to a heading. There is deliberately **no
   catch-all**: an unlabelled PR appears under no heading and is named in the report, rather than having
   its engineering title published.
2. **`.github/workflows/check-label.yml`**: the `check-label` required check on every `pull_request`
   (`opened`, `labeled`, `unlabeled`, `synchronize`). It loops over `enhancement bug internal` against
   the PR's **live** labels (`gh pr view`, not the event payload, which races a label applied just after
   opening) and fails if none is present. This is the only thing that *prevents* an uncategorized change.
3. **`/ship` and the ruleset.** `/ship` (global skill) applies the label as it opens the PR: feature →
   `label.feature`, bugfix → `label.bugfix`, otherwise `label.internal`. The defaults are `enhancement` /
   `bug` / `internal`, and `.ship/config.json` could override them (today it does not). `/ship` also owns
   the live branch ruleset that makes `check-label` required.

How the derivation works:

- The range runs from the nearest ancestor `vX.Y` tag of the origin commit to the origin commit. It is
  open-ended for the first release. Commits are mapped to PRs through GraphQL `associatedPullRequests`
  (which works across rebase merges). Only PRs merged into the default branch count, deduplicated.
- It reads **nothing out of the commits being described** (no config file in the range), so every build
  App Store Connect holds stays promotable. The GitHub release-notes generator was rejected for exactly
  this reason: it reads config from the target commit.
- Rendering: plain text for Apple. Each heading is followed by `- ` bullets in ascending PR number. Each
  bullet is the **PR title** with `type(scope):` stripped, a leading `Fix`/`Fixes`/`Fixed` stripped, and
  the first letter capitalized. No numbers, links, authors or markdown. **So the PR title is the App
  Store bullet**: `.ship/pr-title.md` holds the policy for writing it.
- Google Play gets a **compact** form (`--play-changelog <file>`), because Play takes 500 characters: the same
  bullets with no headings, `New` before `Fixed`, and the lines that do not fit dropped whole from the end and
  counted in a closing `…and N more improvements`. It is met by construction, never refused. The range is the
  same for both stores, so an iOS-only release's notes may name an Android change; that is accepted.
- An all-`internal` range yields the committed fallback: *"Under-the-hood improvements and fixes."*
- The changelog goes to `--changelog <file>`. A reconciliation report goes to stdout for the run summary:
  both stores' notes, counts, the excluded `internal` roster, and uncategorized PRs or unassociated commits listed
  separately. The changelog has **one** consumer, the promote workflow. There is no GitHub Release and no
  committed CHANGELOG.

Preview any range before dispatching a promote:

```
GH_TOKEN=$(gh auth token) python3 .github/scripts/release_notes.py \
  --repo stefanhoelzl/SnapSync --target <origin-sha> --previous vX.Y
```

Decision records: `changes/archive/2026-07-31-derive-release-notes-from-pull-requests` (current),
`changes/archive/2026-07-31-derive-release-notes-from-labels` (the labels and the gate).
