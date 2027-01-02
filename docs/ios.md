# The iOS platform layer (`:app:ios`, `:app:ios:extension`, `iosApp/`)

The rules the layers share are `docs/architecture.md`; what a wake runs is `docs/background.md`.

The iOS composition roots and the Xcode host are **wiring only and untested**: all testable logic, shared or
iOS-specific, lives in tested modules, and nothing testable is parked here. This section explains the structure; the
rules an agent must not break while editing are in `app/ios/AGENTS.md`, `iosApp/AGENTS.md` and
`adapter/ios/AGENTS.md`. On-device work is the `snapsync-device` skill, builds and signing `ssh-mac-build`, portal
chores `asc-portal`.

## Two processes, two frameworks

The app and the background-upload extension are **separate iOS processes**, each a separate Gradle
module exporting its own **static** framework that the Xcode project links:

```
:app:ios            → framework "SnapSyncKit"        ← app process (UI, the app's uploader, receiving)
:app:ios:extension  → framework "SnapSyncUploadKit"  ← extension process (discover→upload)
```

(The marketing screenshots need no third: the raws come from the rig build of the real app on a simulator —
`screenshots.yml`.)

Two frameworks, not one, for two real reasons: the **extension-safety line** (app-only API —
UIKit/BGTask/URLSession adapters — must be structurally un-linkable from the appex, and
Kotlin/Native links whole modules) and the **appex footprint** (Compose/Skiko has no business in a
memory-capped extension). Both images DO embed the core's shared layers, each privately — that is fine; no Kotlin type
ever crosses the process boundary. The app framework carries Compose/UI + every layer of the core; the extension
framework is lean (`:core`'s upload layers — `ExtensionPass` over `UploadGraph` — over the extension-safe adapters
`:adapter:ios:ext-safe` + `:adapter:generic:app`). Both are `isStatic = true` — the Compose-iOS norm (avoids
dynamic-linking issues with the bundled Skiko/Compose native libs).

## The Gradle ↔ Xcode boundary

`iosApp/` (repo root, **not** under this module, **not** a Gradle project) is the Xcode host: app
target + `BackgroundUploadExtension` target. Each target has a run-script phase that calls
`./gradlew :app:ios[:extension]:embedAndSignAppleFrameworkForXcode` to build + embed the
Kotlin framework, and each links `-lsqlite3` in `OTHER_LDFLAGS` (SQLDelight's native driver needs
the system SQLite — without it the device app fails to link). Shared build settings live in
`iosApp/Configuration/Config.xcconfig`; export configs in `iosApp/ExportOptions*.plist`.

You cannot build or run any of this on Linux. Use the proxy:

- `./gradlew compileIosMainKotlinMetadata` — **Linux-runnable** compile of `iosMain`/`commonMain`
  (+ cinterop) for both modules; catches iOS-only Kotlin breakage without a Mac.
- The Swift shells and the Xcode project compile **only on macOS CI** (`xcode-27`); there is no
  Swift toolchain locally, so they cannot be built or run on this machine. The extension shell is verified on a device
  only — keep edits to it minimal and lean on CI.

## The Swift ↔ Kotlin seam (Swift is a pure transcriber)

Swift shells forward raw, ObjC-visible OS inputs **whole**; every decision is Kotlin (`SwiftShellGuardTest` pins the
decision keywords — `if`/`guard`/`switch` at zero, one `??`).

- **App entry** (`iosApp/iosApp/iOSApp.swift`): UIKit `@main` app delegate + scene delegate. The scene delegate
  forwards every delivered `NSUserActivity` whole, under its own entry name per half — `onLaunchActivity` (cold) /
  `onSceneContinueActivity` (warm), so a dump says WHICH hook the platform invoked — `IosLinks` tells a browsing-web
  activity with its raw `absoluteString` (fragment included) from one with no URL and from any other activity, and the
  core's `LinkReading` reads a link as the invite it opens. A silent push forwards its `userInfo` dictionary whole
  (`onSilentPush(userInfo:completion:)`; the `eventId` extraction is the tested payload codec). Foreground/background
  are **not** split in Swift: `SnapSyncRoot.onLaunch()` (called from `didFinishLaunchingWithOptions`) installs
  Kotlin-side `NSNotificationCenter` observers for `didBecomeActive`/`willResignActive`. `ContentView.swift` bridges
  `MainViewControllerKt.MainViewController()` (Compose) into SwiftUI — **gated on activation**: it binds Kotlin's
  scene generation (0 before any activation, 1 after) to `.id(…)`, so the Compose view is built once, at the first
  `didBecomeActive`, and never rebuilt. Until then `MainViewController()` returns a bare placeholder. WHICH it returns
  is Kotlin's tested decision (`resolveScene`), never Swift's. Why: iOS connects UI scenes in the BACKGROUND, so a
  silent-push wake would otherwise stand up a Compose runtime and Metal renderer in a process that cannot draw and
  present it hours later drawing dead textures (capability `app-experience`; mitigation for CMP-5978 — delete when
  fixed upstream). ⚠️ Key on the APP-level notification, not `sceneDidBecomeActive`: `dvt launch` foregrounds the
  process WITHOUT connecting a scene session, so a scene-level hook gives a black screen and kills the headless
  screenshot loop (measured 2026-08-06).
- **Extension principal** (`iosApp/BackgroundUploadExtension/BackgroundUploadExtension.swift`): `@main` class
  conforming to the iOS 26.1 `PHBackgroundResourceUploadExtension`; its `process()` constructs
  `PHBackgroundResourceUploadProcessingResult(rawValue:)` from the raw `Int` Kotlin's core decided — the
  `ProcessingAnswer` it returned, through `processingResultRawValue()` (`?? .failure` — the one remaining Swift pin;
  the system type is Swift-only, so the construction cannot leave the shell).

## Composition roots (manual DI — no expect/actual; each calls its composition)

Both roots are wiring only: each constructs its process's platform adapters and hands them to the
composition functions — the app's `composeApp` in `:core:composition:app`, the extension's in
`:core:composition:extension` (`docs/architecture.md`, "Composition and shells").

- **App**: `app/ios/src/iosMain/.../SnapSyncRoot.kt` — app-lifetime singleton owning a
  `SupervisorJob` scope on its own composition lane (outlives Compose recomposition). Builds `AppPorts` —
  ports and nothing else (`PortBundleTest`): the process's `ProcessPorts` with its `IosBuildInfo`, the App-Group
  storage ports, PhotoKit, the generic HTTP backend, the entry ports — and calls `composeApp`
  (with the lane its scope runs on), whose first act sets the process up (crash reporting first) and which builds the
  whole graph eagerly over the ports — opening nothing (law "A constructor never touches a port"); the screen host is
  assembled later, by `AssembleHost`, when a person first reaches the app. **The scope carries a
  `CoroutineExceptionHandler`** (scheduling's `RootScopeFailures`) — its one
  non-negotiable member: a `SupervisorJob` isolates siblings from each other but does **nothing**
  for a throwable no child handles, which on Kotlin/Native hits the default terminate → `SIGABRT`.
  Without the handler an uncaught launch-path failure (a platform-API call, an App-Group read, a
  deprecated PhotoKit selector on a newer iOS) aborts the whole app before first paint. The handler
  logs the throwable to `debug.log` (the un-redacted channel) and lets the app live — the
  "errors reduce into state, never crash the shell" rule, applied to the one seam Compose reduction
  cannot reach. Every layer still reduces its own domain errors into `UiState`; this is the last
  resort for what nothing else did, and it is what makes an otherwise-invisible launch crash
  self-diagnosing (the exception text lands in `debug.log` instead of an opaque abort).
- **Extension**: `app/ios/extension/src/iosMain/.../UploadExtensionRoot.kt` — builds
  `ExtensionPorts` (its `ProcessPorts`, the App-Group databases, files and protected store, the PhotoKit library
  reader and upload-job queue — from `:adapter:ios:ext-safe`, where the platform adapter lives — the
  `:adapter:generic:app` HTTP backend, its `IosExtensionHost`) and calls `composeExtension(ports)`, which builds the
  process first (`startProcess`), then its `ExtensionGraph` — the read-only identity, the read-only suppression view,
  the drop-only credential, each declared as its restricted type — and registers its handlers on the
  host; `process()` runs `OnProcess` — one blocking `ExtensionPass` over the shared `UploadGraph` and the OS's queue
  (`OsQueueTier`, `OsQueueDrain`) — whose `ExtensionAnswer` it maps to the `ProcessingAnswer` (an in-flight job
  answers *processing*, `UploadPass.extensionAnswer`) and hands over as the raw value through its host adapter's
  tested mapping (`processingResultRawValue`).
- The app-driven tier's uploader (`UploaderGraph`, `:core:composition:app`) builds the same `UploadGraph` over the
  app's own services and its `SessionTier` over the `TransferSession` port (the background-`URLSession` adapter); the
  wake's sequences (`TopUp`, `WalkAndPublish`, `UploadOwn`) drive it.

**Neither is the direction gate** (capability `delivery`). Whether a membership uploads **at all** is decided inside
every upload pass, past its gate: `DeriveContribution` derives the membership's one policy (data's `Contribution`, its
`SelectionPolicy` built from the direction *and* the cutoff), and one that shares nothing (`SelectionPolicy.sharing`)
walks nothing and creates no job — the pass answers `UploadPass.SKIPPED`, publishing only the empty manifest, its
honest statement (`WalkAndPublish`, `ExtensionPass`), and the heartbeat reads it as not contributing. The roots pass
no fact for it at all: the policy is derived from the membership the gate read. That gate sits at the **choke point
every trigger funnels through**, not at the arm's invoker, because an invoker-gate is only as good as its enumeration
of invokers. Not enabling the extension for a download-only membership is not such a gate: the *app* invokes its own
uploader too, and an entry that walks past the invoker's check uploads the camera roll of a member who was promised
"you won't share yours".

**The upload lifecycle is NOT decided here** either (same capability). `SnapSyncRoot` supplies only **ports** — among
them the `ExtensionRegistry`, whose `supported` says whether this OS carries the extension. What each membership
transition does (join · reconfigure · launch · grant change) is the domain's `UploaderChange` (`registration`) and
`UploaderArming`, applied by the use case `ReconcileUploader` from data's `OsUploader.admission` and `standing` read
fresh at that moment: it registers the extension through `ExtensionRegistrar.register` (the disable → enable ritual —
never a bare enable — and only with a `FullGrant` read then), and answers what `UploaderArm` does to the app's
uploader (arm; disarm, the wakes only; or nothing, `UNCHANGED`, when a change needing the membership cannot read it).
Stopping is `StopUploads` alone, and it takes **evidence** the membership's uploads end (`EndsUploads`: a committed
leave, no membership after a leave that did not finish, a deleted event): the extension deregistered (only with a
`FullGrant` read then, as it is registered: without one iOS refuses the disable, on iOS 27 with codes no SDK
declares), the wakes cancelled, the live session transfers cancelled with their staged files (`AfterJoin`,
`AfterSettings`, `Leaving`, `SweepLeftovers`, `DeletedTransfers` in `MembershipEntryPoints.kt`). **None of them clears
the upload rows**: only a join resets them (`LoadShareSet` over `UploadRowsReset`: the joined event's seeded from a
confirmed listing, every other event's purged; and the rig's reset clears them), as its own step (`delivery`,
`join-event`). And **no transition but an end of uploads stops in-flight work**: the registration spans the membership
(never removed by a reconfigure or a grant change), a revoke stops only new creation — so nothing is ever orphaned,
and nothing needs repair (decision record `openspec/changes/both-uploaders-active`).

**Both uploaders run, and that is by design.** Every app-side trigger goes to the app's uploader unconditionally;
its pass's gate (`UploadGateRead`) withholds only without usable access (`AppUploaderAdmission`), and the extension's
withholds without a full grant (`ExtensionUploaderAdmission`). On ≥26.1 under a full grant both create, over the one
App-Group ledger: `LocateUpload` reads each row again just before its job and `CreateJob` creates only for a
`Discovered` one, and `RowTransitions` records it requested only once the platform accepted the job, so an overlap is
at worst a duplicate upload of the same object, and the guarded terminal write converges the row. The launch reconcile
is called explicitly from host assembly, never by the permission `StateFlow`'s replay, and it
*compares* against the OS's registration, registering only a record the OS reads absent, so a launch never
wipes the extension's in-flight jobs; only a join forces the ritual.

This structure is load-bearing, not tidiness. This module is wiring-only and untested, so a lifecycle written here as
branches fails unseen: a join can resolve, on one iOS version, to a **full leave** (cancel transfers, cancel the
heartbeat, wipe the rows) followed by an enable that does nothing. `ProducerExclusivityTest` guards what the compiler
cannot — driving the real `ReconcileUploader` and `ExtensionRegistrar`, that the extension is never registrable below
26.1, and that no transition sequence wipes in-flight work anywhere but at a leave.

**Ledger writers are owned by code, not by a process** (`photo-sharing`). The app holds the upload rows' writers on
every OS version — built in `UploadGraph` and the app's uploader (`UploaderGraph`) — and on **iOS ≥26.1**
the **extension** builds the same layers. Every write is one guarded transaction owned by named code: the walk's
(`WalkRecord`), a tier's guarded transitions (`JobRecord` over `RowTransitions`), and the join's reset
(`UploadRowsReset`). Outside the shared composition, `:app:ios` constructs no writer.

## Entitlements & Info.plist (the cross-process glue)

- **App Group `group.app.snapsync`** (both `*.entitlements`): the shared on-disk container for the shared database
  both processes write (`ledger.db`, `SharedDatabase` over `IosDatabases`): the ledger rows and the membership of
  record (`MembershipRepository`; its `membership` row is the only membership there is, so the container's lifetime IS
  the membership's: **reinstall = left the event**). An updated device's app copies the membership's legacy file
  (`eventconfig.json`) into it once; until it has, the not-found classification (`isFileAbsence`, behind `IosFiles`)
  is what stands between a misread error and a silent logout. **Must be registered in the Developer portal** and
  enabled on both App IDs, or signed builds fail to provision.
- **Keychain group `$(AppIdentifierPrefix)app.snapsync.shared`** (both `*.entitlements`): lets the
  extension read the shared Keychain items the app writes — the device id (`MintingDeviceIdentity`,
  `StoredDeviceIdentity`) and the attestation token (`SecureCredentialStore`). A device that ran an old build may also
  carry its config item there: nothing reads it, and purging it would keep a seat, its runtime-identity pin and a
  Keychain call alive to delete data no code path can observe. Keychain groups need **no** portal step. ⚠️ The
  **device id names this group explicitly** (`kSecAttrAccessGroup`); declaring the entitlement is *not* sufficient.
  With no group named, the platform picks one **at write time** from the writing build's entitlements, so a dev-signed
  build (whose profile grants the wildcard `<TEAM>.*`) writes into each process's own `application-identifier` group
  instead. Measured 2026-07-20: the app and the extension then hold two different device ids — both reads succeeding —
  and the app re-imports every photo it has uploaded as if a stranger had sent it. The attest pair remains unscoped
  deliberately (the token is demonstrably read cross-process). The inventory of unscoped seats is pinned in
  `:test:architecture` — a *new* unscoped seat fails the build, including a reconstructed config one.
- **Associated domain `applinks:snapsync.stho.net`** (app entitlements only, via
  `$(ASSOCIATED_DOMAIN)`): claims the event link's Universal Link (capability `invite-link`), which is
  how a Camera-scanned QR opens the app. Like App Groups (and unlike keychain groups) **it must be
  enabled on the app.snapsync App ID in the portal**, or signed builds fail to provision — and
  enabling it *invalidates existing profiles*, so the dev build loop's baked secret needs refreshing
  (the `ssh-mac-build` skill). The **extension declares none**: it never handles URLs.
- **App `Info.plist`**: registers **no** `CFBundleURLTypes` — the `snapsync` scheme is retired, and a
  scheme re-added here would route links the one authoritative codec no longer accepts.
  `CADisableMinimumFrameDurationOnPhone = true` is **mandatory** — Compose MP ≥1.7
  hard-aborts at launch without it. Portrait-only, iPhone-only.
- **`BackgroundUploadURLBase` — in BOTH `Info.plist`s, and it is the one deployment value that lives
  there.** `assetsd` reads it out of a **bundle's own `Info.plist`** to validate the background-upload
  registration insert; it can see no resource we bundle, so `Deployment.plist` cannot stand in. Absent,
  `setUploadJobExtensionEnabled(true)` fails with a bare `PHPhotosErrorDomain -1` and **empty**
  `userInfo`, the OS launches the extension never, and nothing uploads on that tier — which is exactly
  what shipped in builds 675/687 when a config change moved the key out (measured A/B on device,
  SE2/26.6, 2026-08-28; Bugsink `SNAPSYNC-37`). The daemon's **matching rule is not established** — do
  not assert one. ⏰ Re-measure at the next iOS major.
  Written as `$(UPLOAD_SCHEME)://$(UPLOAD_HOST)/api/v2`, **composed** rather than carried: an
  `Info.plist` substitution can only read a build setting and `//` opens a comment anywhere on an
  xcconfig line, so the resolver emits a scheme enum and a bare host and the URL is assembled in the
  plist, where `//` is data. CI's `ios-build` asserts it equals that bundle's `Deployment.plist` `uploadBase`.
  It must be an HTTPS endpoint: default ATS (HTTPS-only) applies, no `NSAllowsLocalNetworking`
  exception. (A user-configurable upload host is impossible with this API.)
- **Extension `Info.plist`** also declares `EXExtensionPointIdentifier =
  com.apple.photos.background-upload` (under `EXAppExtensionAttributes`, the ExtensionKit iOS 26
  model).

## iOS-version deviation & the two uploaders

App deploys **min iOS 18**. There are two uploaders, and **both run** where both exist (decision record
`openspec/changes/both-uploaders-active`): each decides at its own entry gate whether it may create, and an
overlap is a duplicate upload of the same object, never a loss. The `ExtensionRegistry`'s `supported` says only
**presence** — whether this OS carries the OS-driven uploader at all (iOS 26.1). Whether the extension may be
**registered** is the domain's `OsUploaderAdmission` over that fact and the current photo permission.

- **iOS ≥26.1 — PhotoKit (`delivery`).** The OS-driven upload extension, using the **deprecated 26.1**
  `PHBackgroundResourceUploadExtension` (the only protocol runnable on current GM devices).
  `setUploadJobExtensionEnabled` is confined to `PhotoKitExtensionRegistry` (`:adapter:ios:app-only`), the sole caller
  of that selector and of its read-back, reached through the `ExtensionRegistry` port by data's `ExtensionRegistrar`;
  `ReconcileUploader` registers only where `OsUploaderAdmission` says registrable, never where the OS does not carry
  this uploader (<26.1) — so it can never trap on a lower system, and there the port answers `Unsupported`. The
  registration spans the membership: registered at the join wherever the OS allows it (a full grant), download-only
  included, and removed only when its uploads end (`StopUploads`). Under a partial grant no registration write is
  attempted (every one is refused — 3311); a surviving record is invoked by the OS, and its extension withholds at its
  own gate — it records and acknowledges, and creates nothing. A later move to the iOS 27 async
  `PHBackgroundResourceUploadJobExtension` is confined to the Swift shell + deployment target.
- **app-driven `URLSession` (`delivery`) — every iOS version, whenever access is usable.** The **main app process**
  uploads over a background `URLSession` + `BGProcessingTask`, via `IosUrlSessionUploadPlatform` / `IosWake`
  (`:adapter:ios:app-only`) under the same `:core` upload layers (`SessionTier`), whose sequences (`TopUp`,
  `WalkAndPublish`, `UploadOwn`) the app's runtime runs single-flight. Below 26.1 it is the only uploader; from 26.1
  it runs beside the extension, both writing the one App-Group ledger (every write a guarded single transaction).

**Exercising one uploader alone on a device is a rig launch's choice** (`docs/control-channel.md`, "Launch-time
adapters"), never a switch the core reads. `uploaders=app` composes over a registration that can be removed but not
added (`WithheldExtensionRegistry`), and the extension's own process answers without composing. `uploaders=extension`
composes over a transfer session that is always full (`FullTransferSession`): the app starts no transfer, and goes on
walking the library, placing photos in the album and declaring them.

There is **no host axis**: nothing reads `SIMULATOR_DEVICE_NAME`, and there is no simulator-specific session. The
transport needs no foreground session on the simulator: measured 2026-08-09 on `iosSimulatorArm64`, a background one
runs there — `getAllTasks` answers and an upload task completes. ⚠️ That covers the **transport** only: whether the OS
relaunches a terminated app to deliver `handleEventsForBackgroundURLSession` on a simulator is still unproven.

⚠️ The OS's upload-job registration lives in the **system**, not the app, and survives relaunch and reinstall. To
exercise the app's uploader alone on a ≥26.1 device, launch the rig build with `uploaders=app` (`rig-channel`). The
on-device loop is in the **`snapsync-device`** skill . Irrelevant on a real 18–26.0 device, where no appex can exist
at all.

## Gotchas

- **Device logs:** both composition roots hand their composition the sinks `PublicNSLogSink()` and
  `FileLogSink(<destination>)` — they live in `:adapter:ios:ext-safe` (capability `privacy-security`) — and it
  (`StartProcess`, run by the composition's first act) installs `Log`'s writers and logs the boot banner. The file
  sink takes its **destination**: the app passes `appLogDestination()`
  (its own `Documents/debug.log`, pullable as before), the extension `extensionLogDestination()`
  (`ext-debug.log` in the **App Group**, so the app can read it for a diagnostic dump; it falls back
  to its own Documents when the container is unavailable and says so in the boot banner). Verbatim,
  10 MB roll. The os_log `PublicNSLogSink` is redacted `<private>` on current iOS. The extension's log
  lives in the App Group, which is not USB-pullable; read it through the control channel
  (`host.logs`, its `process` the extension; load `rig-channel`). The banner is the process start's (`StartProcess`,
  from `BuildInfo`'s facts); a root logs only what it alone knows (the adapter choice, the extension's log
  destination) right after composing. Every line of an entry point's work carries its `[<entry point>]` prefix, which
  the runtime writes (`docs/patterns.md`, "Entry points").
- **`-lsqlite3`:** required in each target's `OTHER_LDFLAGS` (above) for any target linking SQLDelight's
  native driver — check any new target; the symbol resolves at link time, not
  at call time, so the failure is a link error rather than a crash.
- **In-memory SQLite on Native:** `NativeSqliteDriver` shares an in-memory DB across connections via
  shared-cache — give each backend a **unique db name** to avoid cross-test/instance leakage.
- **Compose scope ownership:** `SnapSyncRoot` deliberately uses a process-lifetime `SupervisorJob`,
  not `rememberCoroutineScope` (which dies with the view). Move ownership to Swift only if
  scene-aware lifecycle (multi-window, reset/logout) is ever needed.
