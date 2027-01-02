# Deployment

How SnapSync's backend (`api/`), site (`site/`) and apps are configured, how the backend is deployed and kept tidy, and
what CI gates. Delivering and releasing the apps is `docs/release.md`. This is an engineering doc, not a contract: the
user-facing promises live in `openspec/specs/`, and the reasons behind each choice live in the decision records cited
per section (`openspec/changes/archive/<id>`). If this doc and a workflow file disagree, the workflow is right; fix
this doc.

The api's own architecture (state, the token gate, the HTTP contract, the code layout) is `docs/backend.md`. Running
things locally (tests, simulators) is `docs/testing.md`.

## Deployment configuration

### What a deployment is

Four toolchains (Deno, Gradle, Xcode, Astro) and the App Store listing all need the same facts: which
domain, which storage zone, which Apple team and bundle id, which build channel. None of them can import
another's source, so a **deployment** declares these facts once and one resolver renders them for
everyone.

```
deployments/prod.json                  production: extends the components below
deployments/maintenance.json           prod + "maintenance": true (only difference; see "Backend deploy")
deployments/local.json                 the local rig: filesystem storage, domain 127.0.0.1:8080
deployments/components/build.json      build-scope values: sha (GITHUB_SHA), channel (SNAPSYNC_CHANNEL)
deployments/components/policy.json     eventWindowMaxSeconds, eventLifetimeSeconds, eventStorageMaxSeconds,
                                       attestTokenTtlSeconds
deployments/components/apple.json      bundleId, teamId, apnsKeyId, appStoreUrl, appAttestRootCa
deployments/components/android.json    androidPackageName, playStoreUrl, the attestation roots/trust/digests,
                                       the Firebase values
deployments/components/android-local.json  androidAttestationTrust: any (the local rig)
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
| metadata | `build/metadata/**` | both stores' listings, rendered from `metadata/listing/` (`docs/release.md`, "Listing metadata") |
| site | `site/src/deployment.json` | the Astro site |

`scripts/resolve_deployment_test.py` runs in `ci.yml`'s `metadata` gate, on every push.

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
| `SENTRY_DSN` | GH secret, `ci.yml` (`ios-build`, `android-build`), `deploy.yml` (`api`'s resolving steps) | build-scope; baked only into distributed builds (`docs/release.md`, "TestFlight and Play internal delivery"), on both platforms, and into the api's `prod` and `maintenance` bundles |

- The backend validates every declared runtime secret **once at startup**. A missing or blank one throws,
  and the script does not boot, so the post-publish probe ("Boot probe and `/health`") fails the deploy. The one
  exception is `FCM_SERVICE_ACCOUNT_KEY`: without it Android members get no silent wake (their photos arrive on the next
  opening), and nothing else changes. The required set is derived from the deployment's declaration, not from a second
  list in code.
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
- The site offers Google Play through its badge alone, with no tester steps
  (`changes/archive/2026-11-17-drop-play-closed-test`).

### iOS: the baked values

- `Deployment.plist` carries what the app and extension read at runtime: the device-facing upload base
  (`uploadBase`, with exactly **one** `/api/vN` prefix), the APNs environment, the crash-reporting
  environment and DSN, and the App Store URL shown on the update-required screen. It is a property list
  because it escapes `//`. The xcconfig grammar treats `//` as the start of a comment, which once
  truncated the DSN to `https:` and shipped four silent TestFlight builds (644–673).
- `BackgroundUploadURLBase` is **also** authored in each bundle's own `Info.plist`, because iOS reads it
  from there to validate the background-upload registration. The resolver's `DEVICE_API_PREFIX` pins
  both. `ios-build` checks after archiving that the two are **exactly equal** in both bundles ("CI"). Moving
  the API version means changing both carriers together.
- The URL scheme is derived from the host: `http` for a loopback IP literal, `https` for everything else.
  No ATS exception ships.
- **Pointing a dev build at another backend** means selecting or editing a deployment and re-running the
  resolver. For a cloudflared tunnel, write the minted host into `deployments/local.json` and re-resolve.
  No `xcodebuild` override can reach a bundled resource, and CI has no input for it. Runbooks:
  `local-backend` and `ssh-mac-build` skills.

## Backend deploy

### Topology

- **One runtime: bunny Edge Scripting.** No second runtime and no warm standby. A bunny outage is a
  SnapSync outage. Uploads are delayed, not lost, because the app retries forever.
- The device-facing origin is **`snapsync.stho.net`**, a `CNAME` in our Bunny DNS zone pointing to the
  pull zone in front of the Edge Script, with a publicly trusted cert. Because we own that name, **changing
  the runtime is a DNS repoint, never a new iOS build**. That matters because the upload extension allows
  exactly one host, fixed at compile time. Keep it that way: never bake a provider hostname.
  Decision record: `changes/archive/2026-06-30-add-custom-domain`.
- Photo **downloads** start at the api's redirect; the bytes skip the runtime. They come from presigned S3 GET URLs on
  bunny's `<region>-s3.storage.bunnycdn.com`.
- Anything a device depends on must hold **as seen through the pull zone**. The pull zone may answer
  `OPTIONS` itself, and it caches based on `Cache-Control`. That is why listings and `/health` send
  `no-store, no-cache, max-age=0`.
- Storage `host` must be the zone's **main** region (read-after-write consistent), never a replica.
- Site routing is source code in the bundle (the closed static-path allowlist proxying the storage
  `site/` prefix). There are **no pull-zone edge rules**, so disaster recovery is "redeploy the bundle,
  repoint DNS".

### Gates (pre-merge) and the deploy workflow (post-merge)

- **`ci.yml` → `api-test`** runs on every push to every branch with **no path filter**, because a
  merge gate that is never posted blocks merges forever. It resolves `prod`, then runs `deno fmt
  --check`, `deno lint` (with the local plugins declared in `deno.json`, including the complexity rule),
  `deno task check` (type-checks `src/`, `src/dev/`, `src/scripts/`, `src/lint/`), `deno task test`,
  `deno task schema:check`, and a bundle that must carry the commit sha.
  `deno task test` deliberately has **no `--allow-net`**, so no test can reach the real zone.
  Decision record: `changes/archive/2026-08-27-make-api-tests-required`.
- **`ci.yml` → `migration-rehearsal`** posts on every push but does work only when `api/migrations/`
  differs from the merge base with `main`. It copies the deployed store into a local `sqld`
  (`src/scripts/rehearsal-copy.ts`: **pseudonymised** by a per-run key, store to store in memory,
  `__bunny_migrations` byte-exact, counts only in the log), runs the deploy's own
  `bunny db migrations apply` against it through a loopback TLS proxy (`src/scripts/tls-proxy.ts` — the CLI
  refuses unencrypted URLs and has no flag to lift it), then `assert-schema.ts`. That catches, before merge,
  the two failures that would otherwise surface only in the deploy's window: **history drift** (an applied file edited
  — c19b6c4b edited comments in 0001–0003 and 0004 then failed three deploys) and **data** (a precondition that
  aborts, a constraint the real rows break). It holds only the **read-only** database token. Drift made outside a
  branch (a hand edit to `__bunny_migrations`, a CLI release changing its checksum) still surfaces at the deploy.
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
     While it serves, every `/api/` and `/web/` route answers `503` + `Retry-After` before the token gate. The other
     root routes (`/`, `/join`, `/join/<eventId>`, the AASA, `/_astro/*`, `/health`) keep serving; the event page
     reads the database, so mid-migration it may answer `502` rather than a stale or invalid page.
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

- Every green deploy archives `bundle-<sha>` as a GitHub Actions artifact (90 days, the platform maximum): `main.js`
  and its source map `main.js.map`, which the `/bugsink` skill reads to map a reported api stack back to `api/src` (a
  rollback restores `main.js` alone). The archive is **not** in the storage zone: the deploy job must not hold that
  key, and a rollback must still work when bunny is what is failing. Bunny's own release re-publish needs the account
  key (the deploy key gets `401` there).
- Only a **migrating** deploy rolls back automatically. There is **no rebuild fallback**: a missing
  archive fails loudly and names the commit. If a **non**-migrating deploy goes red, the live bundle stays
  live and a human fixes forward.
- ⚠️ **Migration 0018's deploy cannot be rolled back automatically without a forward fix** (decision record
  `changes/delivery-record`, D10): the bundle before it still writes `union_log.at` with every landing (uploads
  answer `502`), `devices.attested_at` with every attestation and `push_updated_at` with every push registration —
  all columns 0018 drops. If that deploy goes red and rolls back, roll forward to a 0018-or-newer bundle at once.
- ⚠️ **A bundle older than migration 0015 running on the migrated store** (that migration's deploy rolled back, or any
  later rollback past it) records each photo it receives without `resources.landed_at`, which the newer bundle reads
  as "still uploading": out of every union, while the phone holds a `201` and never sends it again. Once a
  0015-or-newer bundle is live again, repair those rows — the newer bundle never leaves `landed_at` NULL without an
  upload under way, so they are exactly these: `UPDATE resources SET landed_at = strftime('%Y-%m-%dT%H:%M:%SZ','now')
  WHERE landed_at IS NULL AND upload_sha256 IS NULL;`

### Credentials the deploy path holds

| Job | Holds | Never holds |
|---|---|---|
| `api` | `BUNNY_SCRIPT_ID`, `BUNNY_DEPLOY_KEY` (script-scoped), `BUNNY_DATABASE_URL`/`_AUTH_TOKEN` (it runs the migrations) | the storage key, the account key |
| `migration-rehearsal` (ci.yml, every branch) | `BUNNY_DATABASE_URL`, `BUNNY_DATABASE_READONLY_TOKEN` | any write-capable credential |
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
  `migration-rehearsal` fails the branch that does.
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
  local rig instead (`docs/backend.md`, "The local rig").

### Edge Scripting limits worth knowing

- **30 s CPU** per request. CPU, not wall-clock, so moving bytes through is cheap. What would break
  it: buffering a whole body (`request.bytes()` overflows the **128 MB** isolate) or per-byte CPU work. The
  byte route holds at most two upload parts per request (`max(5 MiB, size ÷ 40)` each).
- **No documented wall-clock limit on the script, but the pull zone ends a request after 60 s without
  progress** (a stalled body, or a reply later than 60 s after the body ended — `OriginResponseTimeout`
  has no effect on an Edge Script origin, measured). That is what kills uploads on slow links, and why the
  byte route resumes (`docs/storage.md`, "Resumable uploads").
- 10 MB script, 500 ms startup, **50 subrequests** per request, 128 env vars. ⚠️ Measured 2026-10-12:
  the 50 is **not enforced** today — 80 subrequests per request to APNs and to storage, sequential and
  parallel, and 150 to storage all succeeded. bunny's docs say a script that keeps exceeding a limit may be
  throttled. A large resumable upload exceeds it by design (one subrequest per part, about 40 at most, plus
  the fan-out below); everything else stays within it.
- **The wake fan-out is bounded by `FANOUT_MAX_RECIPIENTS` (40, `src/routes/support.ts`), not by the event's
  size.** Every libSQL call and every push is a subrequest. A v2 byte upload or manifest publish costs at most
  40 pushes + about 5 (the storage PUT, three or four statements, the token query, sometimes an FCM token fetch),
  whatever the member count. An event of more than 41 devices wakes a random 40 per photo, and the others catch up as
  from a lost wake. A new call on these paths eats into that headroom. Decision record:
  `changes/archive/2026-10-12-remove-event-device-cap` (the device cap it replaced:
  `changes/archive/2026-10-05-raise-event-capacity`).
- **An event admits any number of devices, so photo volume is the next ceiling, and it is unmeasured.** A
  full union read (join, foreground, leave check) costs about 0.2 KB per asset. Around 100k assets in one
  event its rows and their JS objects approach the 128 MB isolate, and the phone's full read and planning grow
  with it. Measure before building for events that large.
- The relational store is **public preview**: 1 GB per database, up to **10 s of data loss** on primary
  failover, 32 766 bound parameters per statement. Acceptable because every row can be rebuilt by a
  device round-trip.

## Scheduled jobs: the nightly sweep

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
- **Event phase:** delete every event past its derived delete-by (the earlier of
  `max(createdAt, openUntil) + lifetimeSeconds` and `max(createdAt, startsAt) + eventStorageMaxSeconds`, the
  guarantee), and complete one that is **finished** (past its open-until date, every member still in it has shared and
  received everything), **empty** (has memberships and none are present) or past its clock
  (`max(openUntil, last join, last landing) + 3 days`). Emptiness is opportunistic, not promised. An event nobody ever
  joined is none of these. The decision runs inside an interactive transaction against the primary. One `DELETE`
  cascades memberships, assets and resources; a completion deletes the memberships, and with them the same.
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
- **Request-log phase** (`src/scripts/request-log-report.ts`): deletes `request_log` rows older than 30 days and —
  when the previous UTC day (`[00:00, 24:00)`) had **any 5xx** — sends one Bugsink report (project 1, `platform=api`,
  fixed fingerprint `api-5xx-elevated` and fixed message `api: requests answered 5xx` — the day and its counts ride as
  the `day` tag and the extras — so a run of bad days is one issue that alerts on its first event and again after it
  is resolved). The report carries every 5xx row as its console line, newest first, cut at a 512 KB budget (`omitted`
  counts the rest) to stay well under Bugsink's 1 MiB event cap. The DSN is the deployment's: the resolve step is
  handed `SENTRY_DSN`. ⚠️ **A report that did not leave fails the run** — including a run with no DSN to send with. A
  dry run prints the report instead.
- **Storage it touches:** only the `files/<eventId>/` folders — a folder not named by an event id is skipped.
  Never `site/`.
- **Failure mode:** best-effort per folder and per device. A single failed delete is logged, and the next night
  retries it; nothing counts it (accepted: decision record `changes/delivery-record`, D9). The run exits non-zero
  only on a systemic failure (auth, or storage cannot be listed at all) or a 5xx report that did not leave.
- **Before raising `minAppVersion`:** `deno task logs --devices --since 30d` counts each device seen once, at the
  app version it last declared, per platform (`PENDING_CLEANUPS.md`).
- ⚠️ Nothing refuses to sweep with an empty store. If the database stops describing this zone, the sweep would delete
  every byte in it.

Decision records: `changes/archive/2026-07-21-nightly-cleanup`,
`changes/archive/2026-07-24-decouple-event-window-from-lifetime`,
`changes/archive/2026-08-25-record-uploads-in-database`, `changes/per-event-storage-layout`.

## CI

`.github/workflows/ci.yml` holds **every merge gate**. Triggers: push to any branch (tags excluded, and **no path
filter**, so docs-only merges build and deliver too; `/ship`'s `ship-gate/**` branches excluded), `workflow_dispatch`
on any ref, and `workflow_call`, by which `/ship` runs the Linux gates alone before a PR exists (`docs/agents.md`,
"`/ship` and `.ship/`").
Newer pushes cancel older runs on the same ref and event, `main` included. `~/.gradle` and `~/.konan` are cached;
signing material is **never** cached.

**Required checks: every gate, plus `check-label`** (`docs/release.md`, "Changelog labels", pull-request-triggered, its
own file). `/ship` owns the ruleset (read it with `gh api repos/stefanhoelzl/SnapSync/rulesets`) and requires every
check that ran on a PR, so a new gate joins it on the next ship by having run; a **renamed or removed** gate must be
dropped in that ship (`--drop-context`), because a required context never posted again freezes every merge. The
aggregate `ci` `needs:` every gate, runs `if: always()`, and fails unless each succeeded; it is what `ios-deliver` and
`android-deliver` wait on. `ios-deliver`, `android-deliver`, `deploy.yml`, `nightly-cleanup`, `screenshots` and
`promote` must **never** be required: none of them runs on a PR push.

**No gate `needs:` another**: each compiles what it needs, so a red gate never skips another's run. The artifact edges
are `ios-build` → `ios-deliver` and `android-build` → `android-deliver`. The marketing version both builds carry is
one script both run (`scripts/marketing-version.py`), not a job they wait on. The shared `commonTest` runs once, on
the JVM, in `build`; each platform runs the same two gates — its build followed by its platform-bound tests on the
same runner, and its journeys (`docs/testing.md`, "Where each test runs"). Build and tests share a runner because
together they stay under the journeys (~8 min against ~10 on iOS), so the critical path does not move and a push holds
one macOS runner fewer (the account gets about three). The journeys stay separate: a one-job-per-platform spike
doubled the iOS wall clock (~21 min against ~10).

| Job | Runner | What it does |
|---|---|---|
| `build` | ubuntu | `./gradlew build` (every target compiled, every JVM test, every architecture gate, every generated committed file written; needs Deno), then ONE check: the build left the tree clean (`git status --porcelain`, untracked files included), failing with the fix — run `./gradlew build` and commit what it wrote (`docs/build.md`, "Generated files are written by the build"). |
| `metadata` | ubuntu | `openspec validate --specs --strict` (pinned 1.13.2), that no OpenSpec change is un-archived (not on a dispatch), the resolver's suite ("Deployment configuration"), and the App Store listing's offline validation (`docs/release.md`, "Listing metadata"). |
| `api-test`, `migration-rehearsal` | ubuntu | "Gates (pre-merge) and the deploy workflow (post-merge)". |
| `site-build` | ubuntu | The site's build and `npm run check`. |
| `ios-build` | xcode-27 | Signed `xcodebuild` archive of the device (`iosArm64`) app: the app's only device compile. **Release** on a delivering run (a push to `main`, or any dispatch), **Debug** otherwise (about 2.4 min faster; a Release-only failure shows up on `main`). It exports no IPA and uploads nothing to Apple. It verifies the baked deployment and the weak links (below), runs `./gradlew iosPlatformTest` — every module's `iosTest` on the simulator (host `IOS_SIM_KEXE`) — and on a delivering run tars the archive (artifacts lose symlinks and exec bits) and uploads it for `ios-deliver` (1-day retention). |
| `android-build` | ubuntu | On a delivering run, `:app:android:assembleRelease`: the plain release, the store's (a PR skips it: `build` runs the same task) — R8 and resource shrinking over its whole graph, the R8 mapping in `app/android/build/outputs/mapping/release/` (that R8 output RUNS is `journeys (android)`'s, on the rig release). On a delivering run the same R8 run also produces the **bundle** (`bundleRelease`, channel `release`, the DSN, the computed version and the build number as `versionCode`); the job asserts the DSN is in the bundle's dex (compared, never printed) and uploads the unsigned bundle, its mapping and its version for `android-deliver` (1-day retention). Then every module's device tests on ONE Pixel 6 / API 36 emulator (`.github/actions/android-emulator`, booted once, the APKs built before it boots, and settled before the first test: the cold boot's ANR dialogs answered while nothing runs, the full logcat kept on a failure): `connectedAndroidDeviceTest` for the short-of-full grant modules first, on the clean device, then `:adapter:android` and the crash reporter, with the transfer fixture served by the build (host `ANDROID_EMU`, KVM). |
| `journeys (ios)` | xcode-27 | `scripts/journeys-build ios` builds the rig app (`-Psnapsync.rig=true`, `local` deployment), ad-hoc signs it (`scripts/sim-sign`) and installs the `journeys` program (`:test:journeys`), then the daemons stop. **Nothing overlaps the build**: only after it is a simulator booted — the settle's included — (a booting simulator slows the build several-fold, and a second fresh one's first-boot work tripled the job). The simulator is **one**: the runner image's pre-created iPhone 17 (`journeys find-device`), restored from the cache as `journeys settle` left it — booted once, the daemons nothing tested needs disabled (`device/Settle.kt`, which keys the cache), the photo library migrated, shut down clean — or settled on a miss on `main`. Then `journeys run --platform ios`: a local `api/` on a fresh filesystem store (warmed with one request), the daemons stopped again (a no-op on the cached device), Photos opened so the library's first-use preparation starts while the app installs, photo access granted (pinned `applesimutils`), `scripts/transfer-fixture.py` started and the app launched on a free rig port. A timestamped **photo-library readiness** stage then makes the first library write (an asset dated outside every contract's window), because a fresh simulator's library takes minutes to accept one and that wait belongs to the platform, not to the first contract. It then waits for the system library's **background migration** to complete — a system task `assetsd` runs when the scheduler chooses, which holds every library write while it runs (96–184 s measured) and so failed whichever clause was writing — on that task's completion event in `assetsd`'s own log (`PhotoMigrations`), never on a timer. It then checks the vocabulary and the baked backend, runs every registered port contract over the rig (host `IOS_SIM_APP`), the all-real journeys in the program's own JVM, and the contracts under each grant short of full. Fails on any `Failed`/`Diverged`/`NotWithin` clause, a refused run, an empty registry, a failed journey (printing its assertion message), or a fixture, backend or app that never answers (with a screenshot and the app log). Evidence (`build/ios-journeys/`): the stages, the outcome tables, the fixture's request log, the backend's output with a per-request log, host memory/CPU samples and the program's own JVM's, host and simulator crash reports. Decision record: `changes/archive/2026-09-25-one-simulator-journeys`. |
| `journeys (android)` | ubuntu (KVM) | Builds the rig **release** APK (R8 and resource shrinking as the store build runs them, signed with the debug key; `local` deployment) and the `journeys` program (`scripts/journeys-build android`), stops the daemons, boots one emulator (`.github/actions/android-emulator`) and runs `journeys run --platform android` on it (`:test:journeys`): a local `api/` reversed into the emulator, the app granted the photo library before its first launch, an adapter choice real for every system Android has an adapter for (only the crash reporter and the iOS-only upload-job queue and extension registration mocked), the vocabulary check, then the same journeys in the program's own bare JVM — and last the force-stop journey: the heartbeat pending, gone after `am force-stop`, a photo taken while stopped, and once the app is opened again the photo shared and the heartbeat back. Evidence: `build/android-journeys/` (stages, resources, the backend's and the app's logs). |
| `ci` | ubuntu | The aggregate above. |

**The Kotlin/Native cache is one family**, `-device-`: `ios-build` restores it inside `.github/actions/ios-archive`
and saves it after its simulator tests, so it holds the device and the simulator library caches both, and
`journeys (ios)` and `screenshots.yml` restore it read only (a second family was a ~0.9 GB copy of nearly the same
caches), through `.github/actions/konan-restore` and `konan-save`. The primary key carries the run id so it never hits
and every save writes fresh; only `main` saves, and each save deletes the family's superseded entries (the repo's 10
GB budget is full). The Gradle caches are shared the same way: `android-build` and `journeys (android)` read
`build`'s, `journeys (ios)` reads `ios-build`'s (`GRADLE_BUILD_ACTION_CACHE_KEY_JOB`), and only the build jobs write.
The one exception is what `ios-build`'s cache cannot hold: the rig app `journeys (ios)` builds compiles differently
from `ios-build`'s (the `local` deployment's domain is generated into `:core:format`, so every module above it
differs, and the rig adds its own), so that cell keeps the rig app's Gradle build-cache entries and its two
frameworks' Kotlin/Native incremental-link caches (`kotlin.incremental.native`, `gradle.properties`) as one
`journeys-ios-build-` entry of ~150 MB, restored over `ios-build`'s, saved by `main` only on success, superseded
entries reclaimed. A link cache that names a source file since renamed or moved fails the link;
`scripts/journeys-build` then links once more without it.

**Archive verification** (delivering runs): read the bundle id, `uploadBase`, APNs environment,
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
