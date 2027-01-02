# Delivery and store release

From a merged commit to TestFlight, Play and the stores. Configuration, the backend's deploy and CI are
`docs/deployment.md`.

## TestFlight and Play internal delivery

**Every merge to `main` uploads a signed build to internal TestFlight and to Play's internal testing track**,
automatically, docs-only merges included. It reaches **no external tester**: the builds go to TestFlight's internal
`development` group and Play's internal testers only. Real users get builds only through the store release ("Store
release and metadata"). A **branch dispatch** delivers to TestFlight the same way, but on Play it goes out as an
internal-app-sharing link and never reaches the internal track (below).

- **`ios-deliver`** (in `ci.yml`, `needs: ci` — every merge gate, both platforms; runs on delivering runs only):
  downloads and unpacks the archive, re-signs and exports an `app-store-connect` IPA **without recompiling**, and
  uploads it with one `app-store-connect publish --whats-new …` call (codemagic-cli-tools). That call waits for the
  build to become visible. There is no `--testflight` flag and no beta-group change. Any red gate — on either platform
  — means nothing is uploaded: `main` is red. Delivery therefore starts only when the slowest gate finishes, and a
  flaky gate skips that commit's upload until it is re-run. Decision record:
  `changes/archive/2026-09-25-deliver-needs-ios-contracts`. The job is **not** required and does **not** use
  `continue-on-error`: a failed delivery shows red and blocks nothing.
- **"What to Test" note**: `<PR title> (#<num>, <short sha>)`, resolved through
  `GET repos/{repo}/commits/{sha}/pulls`. It falls back to `<head subject> (<short sha>)`. On a dispatch
  it uses the operator's note, or `<ref> (<short sha>)`. Arbitrary text reaches the shell only through
  environment variables.
- **Branch dispatch = a real TestFlight build of a branch**: `gh workflow run ci.yml --ref <branch>
  [-f what_to_test="…"]`. It follows every rule of a `main` delivery (every merge gate, Release, production APNs, DSN,
  dSYMs, internal group only). Use it for anything only a distributed build can do, for example the hidden
  diagnostic dump.
- **Build numbers**: `CFBundleVersion` = Android's `versionCode` = `ci.yml`'s `github.run_number` +
  `BUILD_NUMBER_OFFSET` (2000; monotonic across refs) — one number names one run's build in both stores, and an
  Android crash report's `dist`. A local Android build is `versionCode` 1, set through `-Psnapsync.versionCode`.
  Earlier builds (all below 2000) were numbered by the retired `ios.yml`'s run number, and App Store Connect refuses a
  build number not above the last one for the same version, so the new workflow's count starts above it. Never lower
  the offset. `MARKETING_VERSION` = `max(floor, latest vX.Y tag with minor + 1)`, compared as integer tuples
  (`v0.9 → 0.10`), computed by `scripts/marketing-version.py` in both `ios-build` and `android-build` on a delivering
  run — the iOS `MARKETING_VERSION`, and Android's `versionName` and declared `APP_VERSION`
  (`-Psnapsync.versionName`); every other build declares the floor. The floor is committed in `Config.xcconfig`, so a
  major jump (`→ 1.0`) is a PR that raises the floor.
- **`android-deliver`** (in `ci.yml`, `needs: ci`, the same runs as `ios-deliver`): downloads the bundle
  `android-build` built, keeps its R8 mapping as artifact **`r8-mapping-<build>`** (90 days), signs the bundle with
  `jarsigner` and the **upload key** (Play re-signs it with the Google-held app signing key — the certificate prod's
  `androidSigningCertDigests` pins — and adds its automatic-protection code). On a **push to `main`** it uploads it
  with `.github/scripts/play_release.py deliver`: ONE Play edit that uploads the bundle, makes it the internal track's
  one release (named `<version> (<build>)`, status `completed`, the same note as TestFlight's cut to Play's 500
  characters) and commits — or, on any failure, is deleted, so nothing half-lands. Not required, no
  `continue-on-error`: a failed upload shows red and blocks nothing, and the next delivery carries a higher number.
  The internal track serves only its **latest** release, so a **branch dispatch** never touches it: it uploads the
  same signed bundle through **internal app sharing** (`play_release.py share`; no edit, no track, no listing) and
  puts the install link in the run's summary with the build number, branch and short sha, and a QR code of it (drawn
  by the public api.qrserver.com, since a summary renders no `data:` image; the link opens only for the Console's
  email list). Play re-signs a sharing build with a second Google-held key, and prod's `androidSigningCertDigests`
  lists that certificate too — a deliberate widening: without it a link-installed build cannot attest, so it cannot
  create or join an event, and uploading one needs Play account access anyway. The digest also lands in
  `/.well-known/assetlinks.json`, so event links open a link-installed app as well. `share` fails the step (the link
  still reaches the summary, marked) when Play signed with a certificate `android.json` does not list. Setup, measured
  2026-10-02: the internal-app-sharing terms must be accepted once in the Console (until then every upload is
  `400 TOS_NOT_ACCEPTED`), the Console's internal-app-sharing settings restrict installs to an email list, and each
  tester's Play Store needs its "Internal app sharing" toggle (Play Store → Settings → About → tap the version seven
  times → Settings). ⚠️ A sharing build is signed with another key, so it cannot update the Play-installed app: over
  it, Play offers to **uninstall** the installed one and then installs the link build (measured 2026-10-02, over the
  closed-track build), which wipes that install's local state. The different key also means a different `ANDROID_ID`,
  so the backend sees it as a **new device**: switching between the Play build and a link build enrols afresh, as
  another member of its event. The mapping is not uploaded to Play; `/bugsink` retraces against the artifact.
  `play_release.py status <package>` lists every track's releases read-only. No delivery touches the Play **store
  listing**; a promote writes it ("Google Play listing delivery"). Secrets: `PLAY_UPLOAD_KEYSTORE_BASE64` /
  `PLAY_UPLOAD_KEYSTORE_PASSWORD` (PKCS12, alias `upload`, key password = store password), `PLAY_SERVICE_ACCOUNT_JSON`
  (service account `play-ci`; locally `PLAY_SERVICE_ACCOUNT_KEY` through secrets-env).
- **Signing**: two persistent certificates imported into an ephemeral keychain in **both** `ios-build`
  and `ios-deliver`: Apple Distribution **and** Apple Development. `archive` also provisions a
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

- `SENTRY_DSN` is a GitHub secret, declared as a **build-scope** env reference in `prod-core.json`, and rendered
  **only** into `Deployment.plist` (iOS) and `build/deployment.json` (Android, read into `BuildConfig` as escaped
  string literals) and **only** when the channel is `release`. Never into `deployment.properties`: its values are
  interpolated raw, like the xcconfig's. A stray export on a dev build still produces no DSN. No DSN means the SDK
  never starts, and a bug report is saved on the phone instead of sent. On Android only `android-build`'s bundle step
  of a delivering run resolves `release` (the platform tests after it resolve `dev`). ⚠️ Injecting `SENTRY_DSN` on a
  dev `xcodebuild` line does nothing, because a build setting cannot substitute into a bundled resource. Dispatch the
  branch instead.
- The **api** carries the same DSN in its `prod` and `maintenance` bundles (`api/src/deployment.ts`), for
  uncaught exceptions only (`docs/request-log.md`, "The request log"; decision record
  `changes/api-request-log`). The nightly sweep resolves `prod` with it too, for its one daily 5xx report
  (`docs/deployment.md`, "Scheduled jobs: the nightly sweep"). Every `deploy.yml` step that resolves
  (`deno task bundle*` re-resolves) is handed the secret on its own; `local` names none, so a dev rig or a test backend
  reports nothing. A reported api frame is a line of the bundle: `bundle-<sha>`'s `main.js.map` maps it back.
- The Bugsink instance ingests no dSYMs. `ios-deliver` publishes each delivered build's dSYMs as
  artifact **`dsyms-<run_number>`** (= `CFBundleVersion`, 90 days, the platform maximum). The `/bugsink`
  skill symbolicates against it on Linux and fails loudly once it has expired. Copy dSYMs somewhere
  permanent at promote time for any version that must outlive 90 days.
- The Android store build is R8-obfuscated, with line numbers kept (`app/android/proguard-rules.pro`). The
  entry points and tap intents keep their class NAMES, which are the `entry_point` tag, the `[Trigger]` log label and
  the entry events' `entry` (`verifyEntryNames`, on `check`, holds every release's mapping and dex to it).
  `android-deliver` publishes each delivered build's mapping as artifact **`r8-mapping-<build>`** (= `versionCode`
  = the event's `dist`, 90 days); `/bugsink` retraces against it with R8's own `retrace`, and fails loudly once it
  has expired.

### Crash reports and the diagnostic dump

- **What reports** (capability `privacy-security`): production builds report crashes and `Error`-severity lines (lower
  severities ride as breadcrumbs), in **both** iOS processes, through the `CrashReporter` port that `startProcess`
  starts as every composition's first act. Ids ride **in full** (the operator already holds every event's unencrypted
  data; an encrypted event's key never reaches a line, by type — `InviteText`, `EventKey`), and SnapSync's own ids —
  `event`, `device`, `process` — ride in every report's `snapsync` section, apart from the SDK's own `event_id`; the
  SDK's random per-install `user.id` counts the installs a problem affects. A failed line is titled by its event
  (`ReportedFailure: <event>`, or the event alone with no cause), grouped by its tag and event (the fingerprint),
  never by an id. Triage is the `/bugsink` skill.
- **The diagnostic dump**: double-tap the "SnapSync" label at the top of any screen → a confirm dialog → one dump
  reaches Bugsink: the `snapsync` ids, state, counts and the tail of BOTH processes' logs (~700 KB), sent
  **verbatim**. A fact or a log that could not be read is written `failed (<reason>)`, never left blank. It is
  deliberately invisible: no button, no semantics. On a build with no DSN the sheet says so, and **Save** keeps the
  report on the phone instead: `diagnostic-report.json` in the app's Documents, replaced by each report and pulled
  like `debug.log`. To exercise the sending path, dispatch the branch ("TestFlight and Play internal delivery"). Each
  report is its own issue, titled `Bug Report: <what the member wrote>`.
- **The DSN lives in `Deployment.plist`, never `Deployment.xcconfig`**: in an xcconfig `//` opens a comment, which
  silently truncated the DSN to `https:` and shipped four mute TestFlight builds (644–673). `ios-build` reads all four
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
  `WIRE_WORST_CASE_DUMP_ARRIVES` clause fails `ios-build`'s platform tests if they stop fitting.

Decision records: `changes/archive/2026-07-14-gate-testflight-on-tests`,
`changes/archive/2026-07-19-remove-alpha-testflight-promotion`,
`changes/archive/2026-07-21-restore-testflight-build-note`,
`changes/archive/2026-07-21-debug-branch-gate-archive`,
`changes/archive/2026-07-21-add-crash-reporting`.

## Store release and metadata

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
refused. Play's target is the workflow constant `PLAY_TRACK`, `production`. A promote **always submits**; there is no
submit flag. The workflow is a single `ubuntu` job: no Xcode, no Gradle, no signing, only the existing Admin ASC key
and Play service account. Order of steps:

1. Resolve build N in App Store Connect and derive `X.Y`. It must match `^\d+\.\d+$`. Also read whether the `X.Y`
   record already left the editable states **with build N** (a rerun after the App Store submit); with another
   build, fail.
2. **Refuse if tag `vX.Y` already exists.** This happens before any store change.
3. Resolve the origin commit: `build_number` → the delivering run on `main` (`ci.yml` run `build_number − 2000` above
   the offset, otherwise the retired `ios.yml` run `build_number`, by its workflow id) → `head_sha`. If it cannot be
   resolved, fail; never guess.
4. With `android`: require Play to hold a bundle with `versionCode` N (`play_release.py has`) — asked of the bundle
   list, since the internal track keeps only its latest release.
5. Derive the release notes for both stores ("Changelog labels"). Apple's over 4000 characters fails here, having
   changed nothing.
6. With `ios`, unless already submitted: find or create the `X.Y` version record and attach the build (idempotent). A
   **newly created** record gets the committed copyright (year of first publication). An existing record's copyright
   is left alone. Upload the listing screenshots, one set per store locale: that locale's use-case graphic first, then
   the app captures composed from `screenshots/ios/*.png` (English in every locale) under
   `metadata/screenshots/<locale>.json`'s headlines (ImageMagick). Only an **editable** version is written to, and
   each set is **replaced**. The upload refuses a locale the version lacks, so each committed locale missing from the
   version is created first (`asc_lib.sh`'s `asc_ensure_localizations`). That only happens in a locale's first
   release. Then apply the committed listing text to every localization ("Listing metadata" below), which fills a
   just-created locale too. Apply the `whatsNew` to **every** localization: the same English notes, created for a
   committed locale the version lacks. What's New stays English by decision (capability `localization`), and Apple
   refuses an update while any localization lacks it. Then apply the App Review details (notes from
   `metadata/review/notes.md`; contact details from secrets because the repo is public; "no demo account").
7. **Preflight** every selected store before either submit: `asc review doctor` must report no blocking check;
   Play validates an edit holding the exact release the submit will commit, with the store listing's differences
   ("Google Play listing delivery" below), then the edit is deleted.
   `dry_run` stops here.
8. **Submit Play, then the App Store.** Play: `versionCode` N becomes `PLAY_TRACK`'s one release, named `X.Y (N)`,
   status `completed`, with the compact notes and the store listing's differences, in a fresh edit — skipped when the
   track already carries N (its listing landed with it). App Store: `asc review submit` — skipped when step 1 found it
   submitted. Play goes first because its commit is all-or-nothing and it is the likelier refusal, so a refusal there
   leaves nothing in front of App Review.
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
- **A brand-new Play app needs its first release by hand.** While a Play app is a draft (never published), Play
  refuses any release outside the internal track that is not itself a draft — measured 2026-10-01: *"Only releases
  with status draft may be created on draft app."* Send the first closed release in the Play Console; once Google
  approves it, an `android` promote passes Play's preflight.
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

**The use-case graphic** is the other store art: two generic phones on the brand green, one camera taking a photo and
it arriving in the other's gallery, with the tagline. `metadata/graphic/graphic.py` builds it as HTML and
`uv run metadata/graphic/render.py` renders it in headless Chromium into committed PNGs. The three that carry words
feed a store page, so they are rendered once per store locale (`metadata/screenshots/<locale>.json`): Play's 1024×500
feature graphic (`metadata/play/images/<locale>/featureGraphic.png`) and the first store screenshot for each store
(`metadata/graphic/<locale>/frame-appstore.png` 1320×2868, `frame-play.png` 1080×1920). The rest are rendered once,
from `en-US`: the landing page's hero (`metadata/graphic/site-hero.png`, the feature graphic's composition without
words, which the page sets as text, and `site-hero-narrow.png`, the phones alone on a transparent background for
phone-width pages), and the store screenshots' background for each store (`bg-appstore.png`, `bg-play.png`): the
graphic's gradient alone, which `compose_screenshots.sh` lays every app capture on, so all four frames of a set share
one green. Its words are the `tagline` in each locale's `metadata/screenshots/<locale>.json`. Each render carries the
tagline it was made with, and the `metadata` gate (`metadata/graphic/check.py`) fails when a locale's JSON has moved
on (or a locale was added) without a re-render. Look at every locale's render: a longer translation wraps differently.
The phones must stay generic (no Dynamic Island, no Apple layout): Apple allows its hardware in listing images only as
a photograph of the real product.

### Listing metadata

- **One source for both stores.** `metadata/listing/<locale>.json` holds the copy the App Store and Google Play
  share: the name, the description and the marketing, support and privacy-policy URLs. It also has an `apple`
  section (subtitle, keywords, promotional text) and a `play` section (short description).
- **One file per language the app speaks** (capability `localization`): `en-US.json` and `de-DE.json`, named by
  store locale. `./gradlew nativeStrings` fails while the file set disagrees with the app's languages
  (`nativeStrings { storeLocales }`) or a translation's keys differ from `en-US.json`'s (`docs/ui.md`,
  "Localization"). Every step below loops over the files, so a language reaches both stores with no script change.
  What stays English, in every language: the app screens in the screenshots, What's New (below), the review notes.
- **Rendering.** The resolver renders it into `build/metadata/`: App Store Connect's strict-schema files
  (`app-info/`, `version/current/`) and Play's fields (`play/`: title, short and full description, contact
  website). No store's file is committed.
- **Placeholders.** `{{domain}}` is the deployment's domain. Any other `{{word}}` is looked up in the source's
  optional `words`, which gives each store its own wording. None is used today: the copy says "gallery" on both
  stores (`metadata/messaging.md`, the wording reference every surface follows). An unknown word, or one with no
  wording for a store, fails the resolver before it writes anything.
- **The listing's validation** (`ci.yml`'s `metadata` gate, every push, no credentials): character
  limits (description ≤ 4000, keywords ≤ 100, promotional text ≤ 170, whatsNew ≤ 4000, subtitle ≤ 30),
  URL syntax, and **unknown keys**; then `scripts/validate_play_listing.py` checks Play's half (title ≤ 30, short
  description ≤ 80, full description ≤ 4000, nothing left unfilled), since Play has no offline validator. The tool's
  schema is closed. That is why the review notes and the
  screenshot headlines live in their own files: a new key in the canonical files would fail this gate
  and block merges.
- **The App Store apply, at promote** (`asc_metadata_apply.sh`, step 6 of "Promote a build you already tested"):
  resolves the **editable** version (`PREPARE_FOR_SUBMISSION` / `DEVELOPER_REJECTED`) at run time, never through a
  stored id, and overwrites the fields that are present. The committed file wins over console edits. It never touches a
  version in review and never creates one. An **omitted** field is never deleted. That is what keeps it from
  clearing the release's `whatsNew`, which the committed files deliberately do not carry. It runs only at promote,
  like the screenshots and Play's listing: a merged listing change waits for the next release. Never at a merge: there
  it could act only while an editable version happens to exist, and nothing would re-run it once it failed. One can
  fail half-way: Apple answers the create of a localization with an error yet creates it without the text, `asc`'s
  retry gets "already exists" (2.8.2 does not fall back to an update), and the version reaches `asc review doctor`
  with an empty locale. At promote the apply runs after the screenshot upload has created every missing locale, so it
  only ever updates, and a retried update cannot collide.
- The `asc` CLI is pinned and SHA-256 verified (`.github/scripts/asc_fetch.sh`). It sends usage telemetry by default,
  so every job that runs it sets `DO_NOT_TRACK: "1"`. No fastlane, no Ruby.
  App previews (video) are manual.

### Google Play listing delivery

- **At promote, inside the Play release's edit.** Play's listing is one per app, not per version or track, so nothing
  in Play ties it to a release. Written at every merge, it would run ahead of the build people can install: a merged
  screen redesign would reach the listing while the track still serves the previous version. So it is written only by
  `promote.yml`, like the App Store's version-bound listing. With `android`, the promote renders the listing
  (`build/metadata/play/<language>.json`, one per language), checks it, and stages per language the committed icon and
  that language's feature graphic. It composites each language's phone screenshots from `screenshots/android/` under
  that language's headlines (the `play` target). Play keeps every image per language, so each language's set is
  compared and written on its own. All of it comes from the promote's own checkout (the dispatched ref), as the App
  Store screenshots do. `play_release.py promote … --listing … --images …` then compares each part with what Play
  holds, inside the edit that releases build N to `PLAY_TRACK`:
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
  anywhere. The `metadata` gate checks Play's limits on every PR so that this stays theoretical.
- **Preview before promoting.** `uv run .github/scripts/play_release.py listing-diff <package> build/metadata/play
  <images dir>` (under secrets-env) prints what would change. `--try` also writes it into an edit that is then
  deleted, never committed, so Play validates it.
- **Not in the API, so set by hand in the Console:** the privacy-policy URL, the category and every App-content
  declaration. `metadata/play/declarations.md` records each answer and why.

### Screenshots

Six committed raws in `screenshots/ios/` (3 states × light/dark) feed **both** the App Store listing (uploaded at
promote time only) and the `site/` landing page (on merge). A merge that changes them changes **no** listing; neither
does one that changes `screenshots/android/`. The raws show the English app and serve every store locale; only the
headline over them and the opening graphic are the locale's (capability `localization`). Each capture is the **real
app** — the rig build on a simulator — in a state its real reduction reached: `screenshots.yml` sets its launch
adapters to mock every system but the screen and the app's foreground life, and `:test:integration`'s capture drives
it to each state through the control channel (`Shots.kt`: `create`, `joining`, `in_sync`) and captures it light and
dark. The backend, the photo library, the Keychain and App Attest are all mocks, so no real member's content can reach
the listing. The clock is mocked at a fixed instant and the status bar overridden, and the event id the `in_sync` QR
encodes is fixed, so an unchanged UI captures identically — save the simulator's anti-aliasing of the Dynamic Island's
rim (≤~120 pixels, each ≤2/255), which is noise. `ShotsTest` runs the same scenarios on the JVM host inside `build`,
so they cannot rot between dispatches.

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
leaves it out of a target), then composites the light set with the same headlines onto a 1080×1920 (9:16) canvas,
since a raw 1080×2400 breaks Play's 2:1 limit, and a promote uploads them when they changed ("Google Play listing
delivery" above). The landing page keeps the iPhone raws. An unchanged UI captures byte-identically on the emulator
too.

```
gh workflow run screenshots.yml --ref <branch>          # both jobs
RID=$(gh run list -w screenshots.yml -L1 --json databaseId -q '.[0].databaseId')
gh run download "$RID" -n screenshots-android-raw -D screenshots/android
```

⚠️ **Looking at them is the only check there is.** A system notification ("Ready for Apple
Intelligence") can land in a capture (1 of 2 runs, measured), since the job boots the runner image's own simulator.
Re-dispatch if one does. On an unchanged UI every raw comes back identical, `create` included, bar that Dynamic Island
noise. A headline or size change needs no re-capture.

Decision records: `changes/archive/2026-07-19-promote-appstore-builds`,
`changes/archive/2026-07-16-dispatch-driven-release-and-submission`,
`changes/archive/2026-07-16-close-appstore-submission-gaps`,
`changes/archive/2026-07-15-sync-appstore-metadata-from-repo`,
`changes/archive/2026-07-30-upload-screenshots-on-promote`.

## Changelog labels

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
