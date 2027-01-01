---
name: ios-simulator
description: >-
  Run SnapSync's real live stack on an iOS simulator — ad-hoc sign it so it has
  an App-Group container, point it at a local backend, seed a photo library and
  grant permissions headlessly, and drive it through the control channel. Two or
  more instances run in parallel, so this is the host for anything needing more
  than one member. Use for "run it on a simulator", "two members", "seed the
  library without tapping", "grant photo access headlessly", "boot a second
  device", or any xcrun simctl work.
---

# ios-simulator — the second control-channel host

The SE2 cannot do three things this can: run **two members of one event at once**, **wipe and seed a
photo library headlessly** (`SNAPSYNC_WIPE_GALLERY` needs a physical tap on the platform's own delete
confirmation), and **set permission state headlessly**. It is also disposable and parallel.

**It needs NO phone lock.** Nothing here touches a phone, the global `device` guard does not
fence `xcrun`/`simctl`, and two agents can hold two simulators at once. That is the opposite of the
phone (`snapsync-device`),
and it is the main reason this is its own skill.

Everything runs on the macOS side of the **dev build loop** — load `ssh-mac-build` for the session. To
drive the channel once the app is up, load `rig-channel` (the endpoints are identical; only the port
discovery differs). For the backend, load `local-backend`.

## 🚫 What a simulator CANNOT do

State these before writing a scenario against this host, or you will write one that silently cannot run.

- **No `LibraryGrant.LIMITED`.** `simctl privacy` has no `photos-limited` (though `contacts-limited`
  exists). Accepted everywhere-gap: the device needs taps for it too.
- **No APNs token** — `no valid "aps-environment" entitlement string found`. `simctl push` never contacts
  Apple, so a synthetic token through `rig os push-token --token <hex>` is the way in.
- **The OS never invokes the upload extension — so the CHANNEL invokes its root instead.** Under a full
  grant the extension is registrable here, exactly as on a ≥26.1 device, and its root now runs:
  `rig extension-host process` calls the **real** `UploadExtensionRoot`, so the shared `uploadCycle`,
  the entry gate, real PhotoKit discovery, the real selection policy, the real
  App-Group ledger and a real backend are all exercised. Both uploaders run over the one
  ledger by design; to exercise one alone launch with `uploaders=extension` or `uploaders=app` (`rig-channel`).

  What this target substitutes, and nothing else, is the **OS upload-job subsystem**: the registration
  record and the job queue. You play the OS for both.

  The played queue is the typed `upload-jobs` service (`rig-channel`, "The control channel's typed services"); drive
  it with `rig` (`:test:cli`):

  ```bash
  R="test/cli/build/install/rig/bin/rig --url http://127.0.0.1:$PORT"
  # one cycle: hand in what the OS "finished", get back what the cycle created
  $R upload-jobs process --finished '[]' --job-limit 100
  # → {"raw":1,"result":"processing","jobLimit":100,"created":[{
  #    "destination":"http://127.0.0.1:8080/api/v2/files/devices/<dev>/<assetId>/<role>?filename=…","headers":{…}}]}

  # move one job's bytes for real (or --fail network to forge a failure and drive the retry chain) — a job is
  # known by its destination, the one fact the OS keeps; perform sends the resource this cycle's job holds
  $R upload-jobs perform --job '<one created[] entry, as its JSON>'

  # present it back as finished, and the next cycle records it
  $R upload-jobs process --finished '[{"destination":"<created[].destination>","action":"ACKNOWLEDGE","state":"SUCCEEDED"}]'
  ```

  `rig extension-host process` runs a cycle with nothing finished (job sets are `upload-jobs process`'s), answering
  only its result (`completed|processing|failed`).

  Play the sets as a device's OS does (measured, SE2 iOS 26.6): a **first** failure is presented in BOTH
  `retry` and `acknowledge` (state it twice); a retry-spent one in `acknowledge` only; a success in
  `acknowledge` only. A job acknowledged or re-pointed leaves both sets within the cycle.

  ⚠️ **The transfers `perform` makes use a DEFAULT session, so they die with the process** — the OS's own
  queue genuinely survives. Kill the app mid-transfer and the job is simply lost, where a device would
  have finished it. That is the host, not a fault.

  ⚠️ **The registration record is the rig's, not the OS's.** `$R upload-jobs extension-record --registered`
  plants a stale record (so the ritual's leading disable has something to remove) and `--fail-next-with 3202`
  arms the next change to fail (`0` disarms it). It does **not** survive an app restart, where the real record survives
  reinstall and reboot.

  🚫 **What this host still cannot do**: OS scheduling of `process()`, the appex Swift shell and its
  `processingResultRawValue` handoff, the appex memory cap, and cross-process ledger locking. All
  device-only, unchanged.

  📏 **Why the substitution exists, measured 2026-08-26 (iOS 26.5, full grant, clean device, appex embedded
  and signed):** `setUploadJobExtensionEnabled(true)` is **refused** — `false`, `PHPhotosErrorDomain:-1`,
  a code distinct from `3201`/`3202`/`3311` — and with no configuration record
  `creationRequestForJobWithDestination` raises `NSInvalidArgumentException` **inside PhotoKit** and
  terminates the process. It does not return an error. That is why the binding is per compilation target:
  a device binary contains no route to the substitute, and this one contains no route to the real calls.
  Full record: `openspec/changes/…/exercise-os-driven-upload-on-simulator/PROBE-FINDINGS.md`.

  ⚠️ **Do not assert success on the state read's `download` view** (`host state`). It is a *progress* read-model and
  returns to `{downloaded:0,total:0}` the moment the queue drains — transfers finish about a second after
  the trigger, so a read 25 s later reads 0/0 and looks exactly like a failure. With the transfers mocked, wait on
  their events instead (`rig world events`: `download-started`, and the library's `library-asset-created` where it is
  mocked); over the real ones, wait on the delivery's `done` (`select(.type == "done" and .entry == "OnSilentPush")`,
  `rig-channel`) — the app's work over, the import included — and then, assert on the device log's
  `transfer finished: status=… expected=… received=…` and `imported foreign asset … as …` lines. The
  gallery census is not clean proof either: a simulator ships with stock photos, so a device that imported
  3 reads `total: 9`.

  **The app's uploader runs here too** (both uploaders run by default); a launch with
  `uploaders=app` makes it run alone (`rig-channel`). Two members of one event, both directions, were
  measured that way on 2026-08-26: A uploaded three photos and B — joined `DownloadOnly` off A's invite
  link — downloaded and imported all three.

- **No background `URLSession` at all — so this target does not use one.** Bytes DO move here: the
  `iosSimulatorArm64` build binds an ordinary **default** session instead (`transferSessionConfiguration`
  in `:adapter:ios:app-only`, capability `delivery`). Uploads and downloads both work.
  Verified 2026-08-25 end to end for uploads: three photos, ledger `completed=3`, objects in
  `api/.localstore`.

  **What that binding does NOT give you**, and must never be reported as if it did:

  - transfers do **not** survive suspension or process death — they run in-process;
  - the OS never relaunches the app for `handleEventsForBackgroundURLSession`. You can still fire the
    `onBackgroundTransfers` trigger, but it exercises adopt + channel routing ONLY;
  - because a default session never sends `didFinishEventsForBackgroundURLSession`, that trigger's
    completion handler is **never** released by a drain report: the relaunch's run waits for one until the
    background time's own expiry (Apple's signal, whose clock runs only once the app is backgrounded), is
    cancelled then, and logs the expiry line (`operating system expiry: cancelling`). **That expiry is the host, not a
    fault.** The app logs the whole caveat at session construction, and `/trigger` returns it in the
    response's `note` beside `transferBinding`;
  - `__NSURLBackgroundSession` is never exercised, so it cannot cover the invalidation defect in
    `changes/archive/2026-07-12-fix-download-session-lifecycle` D5. Measured: after the daemon rejects the
    connection the session does not even report `didBecomeInvalidWithError`.

  Read the binding rather than guessing: `rig host state` → `build.transferBinding`
  (`"default"` here, `"background"` on a device).

  **The underlying platform fact is unchanged** — a *background* session still transfers nothing here, so
  if you construct one yourself, **every transfer fails instantly with `NSURLErrorDomain/-1`**
  (`NSURLErrorUnknown`), measured against loopback and a LAN host. The app-side pipeline still runs — tasks
  are created locally and the delegate fires — which is why that reads as "it ran and failed" rather than
  "it never started".

  **The cause, measured from the daemon's own log — which states it outright.** `nsurlsessiond` resolves
  each client's bundle identifier as it evaluates the XPC connection. Apple's processes resolve to a real
  one (`com.apple.trustd`, `com.apple.bird`) and their background sessions work. Everything we can build
  resolves to **`(null)`**, and the daemon then says so in as many words, at error severity (2026-08-25,
  with the client's own pid):

  ```
  Evaluating new XPC connection … from pid <n> … with client bundle identifier (null)
  Process with pid <n> does not have a bundle ID, rejecting connection
  … invalidated … xpc_connection_cancel()
  ```

  ⚠️ This **supersedes** `changes/archive/2026-08-25-correct-simulator-background-session-claims`, which
  recorded as an open risk that the daemon "does not state that as its reason, so the causal link is a
  correlation". It states it; the link is not an inference.

  The connection is dropped *after* being accepted — which is why the client's code is
  `NSCocoaErrorDomain 4097` (`NSXPCConnectionInterrupted`, **not** `Invalid`, which is 4099), followed by
  *"failed to create a background NSURLSessionDownloadTask, as remote session is unavailable"*. Read both
  sides with:

  ```bash
  xcrun simctl spawn <dev> log stream --style compact --level debug \
    --predicate 'process == "nsurlsessiond" OR process == "SnapSync"'
  ```

  **Do not spend time on these — all six were tested and none fix it:** ad-hoc signing · a real Apple
  Development identity · **stripping the signature entirely** (identical `(null)`/4097, so the 2019
  `xamarin-macios#7101` "just sign it" fix does not reproduce) · adding
  `application-identifier`/`team-identifier`/`get-task-allow` (each one individually makes the app
  un-launchable) · a different runtime (26.5 behaves as 26.2) · **any entitlement** — the daemon's own
  binary lists the client entitlements it checks and every one is a privileged *modifier*, never an access
  gate, and a client whose sessions succeed (`mobileassetd`) carries an empty entitlements dictionary.

  A **real installed app bundle declaring a valid `CFBundleIdentifier` still resolves to `(null)`**, so
  this is not something a bundle, a plist or a signature can fix. Nothing in the published literature
  covers an installed third-party app — every attested case is `xctest`, XCUITest or an App Clip.
- **No OS relaunch measurement.** Waking a terminated app for `handleEventsForBackgroundURLSession` needs
  a transfer that outlives the process, and by the line above none can exist here. Device-only.
- **It does not exercise the shipped identity path.** The device id resolves through a *different*
  `SecureStore` binding on this target (an App-Group file, because the Keychain group cannot exist
  here), so a regression in the Keychain binding is invisible on a simulator. Identity is a
  precondition here, not coverage.

## Build, sign, install

The signature is not optional. An **unsigned** simulator build has no App-Group container —
`App Group container 'group.app.snapsync' unavailable` — so no ledger, no config, no live stack, and no
launch adapters (their choice and mocked state live there). `screenshots.yml` and `journeys (ios)` both build
unsigned and then run `scripts/sim-sign`.

```
# on the Mac, in the rsync'd repo
echo "snapsync.rig=true" >> gradle.properties

xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -configuration Debug -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath build/ios \
  CODE_SIGNING_ALLOWED=NO \
  build
# NO host override: `BACKGROUND_UPLOAD_URL_BASE=` cannot reach the generated Deployment.plist and is
# silently ignored, baking the PRODUCTION host. Run `python3 scripts/resolve-deployment.py local`
# first instead — its 127.0.0.1:8080 host renders `http://127.0.0.1:8080/api/v2`, the scheme derived
# from the loopback literal (ATS exempts it; nothing else).

APP="$(find build/ios/Build/Products -maxdepth 2 -name '*.app' -path '*-iphonesimulator*' | head -1)"
scripts/sim-sign "$APP"          # appex first, then the .app; no --deep
xcrun simctl install "$DEVICE" "$APP"
```

`scripts/sim-sign` applies `iosApp/Configuration/simulator.entitlements` — the App Group and nothing else,
to the appex first and then the app.

⚠️ **Add NO entitlement a simulator cannot provision.** Each one makes the app un-launchable with a
`SBMainWorkspace` refusal that says nothing about entitlements. Measured: `keychain-access-groups` (both
prefixed and unprefixed, ad-hoc and with the real Apple Development identity) and
`com.apple.developer.associated-domains` (2026-08-25). `RuntimeIdentityTest` asserts the keychain key stays
absent so the "obvious fix" cannot be applied to the mystery it would cause.

That associated-domains result is why **universal links cannot be tested on this host at all** — `simctl
openurl` is accepted and no link entry point fires. Use the channel's `onSceneContinueActivity` trigger
instead: it exercises decode → gate → join without OS delivery.

## ⚠️ `simctl launch <dev> <bundle> KEY=VAL` passes ARGV, not environment

It silently does nothing that way. Use `SIMCTL_CHILD_<VAR>`:

```
SIMCTL_CHILD_SNAPSYNC_RIG_PORT=18101 xcrun simctl launch "$DEVICE" app.snapsync
```

`SNAPSYNC_RIG_PORT` is the **only** variable left, and it is read by the rig's hook — a file that does not
exist in a non-rig build. **There are no `SNAPSYNC_*` launch triggers any more**: production Kotlin declares
none and a guard fails the build if one returns. Everything they used to do — join, create, leave,
seed, wipe — is now a channel verb. Load `rig-channel` for the full surface.

## The PhotoKit port contracts run here

The simulator app is the host (`IOS_SIM_APP`) where the photo-library contracts meet real PhotoKit under a
full grant, and CI runs them on every push (`journeys (ios)`). That job is two commands, and running them on a Mac
session reproduces a red one:

```bash
scripts/journeys-build ios                 # applesimutils (pinned), the rig app (local deployment) + sim-sign, the program
test/journeys/build/install/journeys/bin/journeys run --platform ios      # [--udid <simulator>]; else one is created
# evidence: build/ios-journeys/
```

The run (`:test:journeys`' `IosRun`): the local `api/` (`deno task dev:local` on `127.0.0.1:8080`, the address the
`local` deployment bakes in, warmed with one request — a cold deno exceeds the app's 5 s timeout), ONE simulator
booted after every build (the image's settled iPhone 17 on CI, from `journeys find-device`; a created and deleted one
elsewhere), the daemons nothing tested needs stopped (`device/Settle.kt`), the `applesimutils` grant, the loopback
transfer fixture (`scripts/transfer-fixture.py`, for the two `URLSession` contracts), the launch on a free rig port
(`SIMCTL_CHILD_SNAPSYNC_RIG_PORT`, awaited as the app's `Documents/rig.port`), the baked-backend and advertisement
checks, then every entry of `contract list` under the full grant. It fails on any `Failed(…)`, `Diverged(…)` or
`NotWithin(…)`, a refusal, or an empty registry. The contracts **seed photos and never delete them**, because deleting
raises a confirmation that needs a finger. See `rig-channel` for the verb.

Then the **all-real journeys** (`docs/testing.md`) on the SAME simulator, in the program's own JVM: A creates and
joins, A's photos reach the event union, then the journey itself plays a second member over the backend's public HTTP
surface (joining through the id in A's invite link, uploading real JPEGs) and A receives them — each step waiting on
the screen's events, then reading the real system once. Last, one launch per grant short of full (limited, refused,
never asked), the contracts registered for it, and those that run in the background behind Settings. It uses **one**
simulator on purpose: a second fresh one's first-boot work swamped the hosted runner and made the job slow and flaky
(`changes/archive/2026-09-25-one-simulator-journeys`). A fresh simulator's photo library is not writable at boot
(`assetsd` migrates it, and its Syndication library, in the background), so the app's first write, one `BULK` seed
through the rig, is its own `photo library: ready` stage before the contracts; and the system library's BACKGROUND
migration, a system task that holds every write while it runs (96–184 s measured), is awaited as `photo library:
migrated` on its completion event in `assetsd`'s or the scheduler's log (`PhotoMigrations`; the events land in `photo-migration.log`).
Everything lands in `build/ios-journeys/`: `stages`, `commands.log` (every `simctl` call, its duration and exit), `resources.log` (load and memory every 10 s, and the program's own
JVM), the backend's output with a line per request, the app's `debug.log`, the outcome tables, and `crash/`.

## ⚠️ Photo permission: use `applesimutils`, NOT `simctl privacy`

**`xcrun simctl privacy <dev> grant photos app.snapsync` does not work for PhotoKit.** It writes the TCC
row and the app still reads `notDetermined` — measured 2026-08-25 on iOS 26.2, along with two other
shapes that also fail: a direct `sqlite3` write of `auth_value=2, auth_reason=2, auth_version=1` with the
device **shut down**, and `grant all` plus a restart (which reads **`DENIED`**). TCC is not consulted at
*request* time either: asking for access raises the system alert regardless.

The trap is that it looks like it worked. `simctl` prints nothing, the TCC row is really there, and the
app simply behaves as though you never granted anything.

**This works:**

```
brew install wix/brew/applesimutils
xcrun simctl terminate "$DEVICE" app.snapsync
applesimutils --byId "$DEVICE" --bundle app.snapsync --setPermissions "photos=YES"
xcrun simctl launch "$DEVICE" app.snapsync           # reads GRANTED on this launch
```

Verified end to end: the app reads `GRANTED`, the join gate clears, and the simulator reaches
`configResolved: true`.

**Why this matters more than it looks.** With access never asked, `confirmJoin` still joins — but the same
tap raises iOS's photo-access alert first (the join screen's "Join & allow photos"), and on a simulator no
finger answers it: the alert stays up over the joined screen and blocks later launches (see the next
warning). Granting with `applesimutils` first is what keeps a headless join alert-free.

⚠️ **On any `mode=deferred` stall, SCREENSHOT FIRST.** A pending system alert blocks every subsequent
launch and is instantly visible in a screenshot while being invisible in every log.

## Seeding a library

Use the simulator's own path:

```
xcrun simctl addmedia "$DEVICE" shot1.jpg shot2.jpg shot3.jpg
```

The channel's `gallery seed` exists and may well work here, but it is **unmeasured on a
simulator** — say so rather than assuming. What *was* measured (2026-08-09) is that the retired
`SNAPSYNC_SEED_POLICY` launch trigger never finished: it logged `seeding N POLICY-PROBE asset(s)` and
stopped, because the app suspends ~4 s after launch and the async `PHPhotoLibrary.performChanges` never
completed. A channel request may hold the app alive where a launch variable did not — that is the thing to
check, not to presume. `addmedia` needs neither and is the known-good path.

Generate them at **2400×2000** (4.8 MP) so they clear the 3 MP resolution floor in the selection policy.
They land dated ~now, so they are in scope for an event started earlier in the same session.

**The wipe is `xcrun simctl erase`**, not a launch trigger. The device is disposable; erase and reinstall.

## The backend

App Attest does not exist here, so the RIG build attests with a software Android key instead
(`SoftwareKeyIntegrity`, swapped in on the simulator only — `test/rig/src/iosSimulatorArm64Main/…/Attestable.kt`),
which the local backend's `androidAttestationTrust: any` accepts and every deployed backend refuses. So a simulator
app talks only to `api/src/dev` (`deno task dev:local`), where it attests, enrols and holds a real token like any
caller: the local backend refuses a request without one exactly as deployed.

**Run it ON THE RUNNER.** The repo is already rsync'd there, and deno installs in seconds:

```
curl -fsSL https://deno.land/install.sh | DENO_INSTALL="$HOME/.deno" sh -s -- -y
cd ~/snapsync/api && nohup ~/.deno/bin/deno task dev:local > ~/deno.log 2>&1 &
```

⚠️ **Warm it before you drive the app.** A cold `deno` server takes seconds to load its npm modules on the
first request, and the app's HTTP client gives up at **5 s** — the create then fails with
`Couldn't reach the server` while `curl` from the same machine works, which reads like a broken tunnel and
is not. One `curl` against `/api/v2/events` first is enough.

The simulator shares the host's loopback, so it reaches `http://127.0.0.1:8080/api/v2` with **no tunnel in
the data path**. ATS exempts loopback, so plain HTTP needs no Info.plist exception. The host is stable, so
no rebuild per session — unlike a cloudflared quick tunnel, whose hostname is random each time.

⚠️ **Do NOT reverse-forward the sandbox's rig for real work.** `ssh -R 8080:127.0.0.1:8080` does work, and
it keeps `.localstore` greppable locally — but it rests on the cloudflared quick tunnel, which is not
stable enough: measured 2026-08-25, it dropped repeatedly in one session (four reconnect attempts to get a
shell back), and every drop takes the forward with it. From inside the simulator that is
`Could not connect to the server` on `lo0` — **indistinguishable from a backend crash**. Use it only for
short backend-change loops where you are watching, never for a download or a relaunch measurement.

The oracle then lives on the Mac: `ssh … 'find ~/snapsync/api/.localstore -type f'`.

## Finding the channel's port

🔢 **All simulators share the HOST's loopback**, so a server bound inside a simulator app binds on the
Mac's loopback. `18099` is the device default and two instances would collide — and not quietly: the
second's bind fails while a `curl` reaches the **first** and answers plausibly, reporting the very port
you asked for.

So read the port each instance actually bound, rather than assuming one:

```
DATA="$(xcrun simctl get_app_container "$DEVICE" app.snapsync data)"
PORT="$(cat "$DATA/Documents/rig.port")"
curl -sS --max-time 180 "http://127.0.0.1:$PORT/health"
```

**No port file means the bind failed** — that is the signal, not an inconvenience. Read `debug.log` in the
same `Documents/` for the `Error` line naming the address and port.

For two instances, give each its own port explicitly and confirm each published what you asked for:

```
SIMCTL_CHILD_SNAPSYNC_RIG_PORT=18101 xcrun simctl launch "$DEV_A" app.snapsync
SIMCTL_CHILD_SNAPSYNC_RIG_PORT=18102 xcrun simctl launch "$DEV_B" app.snapsync
```

Everything past `/health` — `host state`, `host logs`, the `os` service, the awaited-vs-immediate split, the `foreground`-before-membership ordering trap — is in `rig-channel` and is identical here.

## Driving an event

There is no launch variable for this any more. Create and join through the channel, exactly as a user does
(`rig-channel` has the full vocabulary):

```
P=$(cat "$(xcrun simctl get_app_container "$DEVICE" app.snapsync data)/Documents/rig.port")
R="test/cli/build/install/rig/bin/rig --url http://127.0.0.1:$P"
# CREATE: the form's taps, as a person fills it — then Create, and a week for others to join should it be over
$R run - <<'EOF'
screen tap --intent '{"type":"CreateName","name":"SimRig"}'
screen tap --intent '{"type":"RangeSweep","anchor":"2026-08-24","day":"2026-08-30"}'
screen tap --intent '{"type":"RangeFromHour","value":9}'
screen tap --intent '{"type":"RangeFromMinute","value":0}'
screen tap --intent '{"type":"RangeUntilHour","value":18}'
screen tap --intent '{"type":"RangeUntilMinute","value":0}'
screen tap --intent '{"type":"ConfirmCreate"}'
screen tap --intent '{"type":"KeepOpenFor","days":7}'
EOF
# wait for the join gate — an event, not a re-read (`rig-channel`, "Waiting on what happens")
$R world events | jq -cn 'first(inputs | select(.type == "ui" and (.ui.layer.type | endswith("JoiningEvent"))))'
# JOIN: share only, no album, over the event's own dates
$R run - <<'EOF'
screen tap --intent '{"type":"ShareOn","to":"ON"}'
screen tap --intent '{"type":"ReceiveOn","to":"OFF"}'
screen tap --intent '{"type":"SaveToAlbum","to":"OFF"}'
screen tap --intent '{"type":"ConfirmJoin"}'
EOF
```

To put a SECOND instance on the same event, drive its channel through the warm universal-link entry —
`rig os continue-link --url <link>` (the `rig-channel` skill) — which takes the same decode → gate → join path a scanned QR
does. `simctl openurl` cannot be used for this (see the entitlement note above).

⚠️ **Never join an event you did not create.**

## Device identity

Each simulator **mints and keeps its own id** in its App-Group container, so two instances are two members
with no operator input, and an id survives a relaunch of its own instance (`via=read` in `debug.log` on the
second launch). `xcrun simctl erase` discards it, which is the intended way to get a fresh member.

Nothing plants it. The store is chosen by compilation target, so on this host the app simply mints into a
file the way it would mint into the Keychain on a device. If the app reports its identity as unavailable,
the build is not signed — the store's message says so and names `scripts/sim-sign`.

## Some systems mocked — the launch-time adapters

A rig build here can run with **some systems mocked and the rest real** (`rig-channel`, "Some systems mocked in the real
app"; `docs/testing.md`, "Launch-time adapters") — e.g. a mocked backend under a real, seeded photo library, with
no local `api/` at all. On a simulator the adapters file is reachable from the Mac, so a script may write it **before** the
first launch instead of going through the verb (which writes and exits the app):

```
# `simctl get_app_container … groups` lists NOTHING for this ad-hoc-signed app (measured 2026-09-28), so ask the
# app once where its adapter choice folder is — any launch will do:
F=$(test/cli/build/install/rig/bin/rig --url "http://127.0.0.1:$PORT" --json adapters current | python3 -c 'import json,sys; print(json.load(sys.stdin)["folder"])')
xcrun simctl terminate "$DEVICE" app.snapsync
mkdir -p "$F" && printf 'backend=mock\nupload-queue=mock\nupload-session=mock\ndownloads=mock\npush=mock\nintegrity=mock\nextension-registry=mock\n' > "$F/adapters"
SIMCTL_CHILD_SNAPSYNC_RIG_PORT=$PORT xcrun simctl launch "$DEVICE" app.snapsync   # /health: adapters=mocked: …
rm -rf "$F"                                            # back to all real (or `rig adapters clear`)
```

Measured 2026-09-28 (iOS 26 simulator): real photos + a mocked backend — create, join, a cycle through the mocked
queue, its jobs completed (then `jobs/complete`, now the `upload-queue` typed service), the objects in the mocked backend, all surviving a relaunch; an ALL-mock launch creates an
event over the mocked backend; a misspelt adapters file composes nothing and every app route answers `409`.

An adapter choice the process cannot use — a typo, an incoherent pair, a state file that does not restore — composes **nothing**
and `/health` says `adapters=REFUSED …`; fix the file (or clear it) and launch again. Mock state lives beside the adapter choice
(`rig/state/`, `rig/databases/`), so it survives a relaunch and `xcrun simctl erase` discards it with the rest.
