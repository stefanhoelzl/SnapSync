# Testing SnapSync

How the app and the backend are tested: where each kind of test lives, which targets it runs on, what the
test-only modules are for, and which behaviour is measured on hardware instead of asserted. This is an
engineering doc, not a contract. The user-facing contract lives in `openspec/specs/`. The reasons behind
the rules here live in the decision records cited inline (`openspec/changes/archive/<id>`).

Runbooks are skills. Load the skill before doing what it covers:

| task | skill |
|---|---|
| drive the app over the control channel (device, simulator or JVM host) | `.claude/skills/rig-channel` |
| see or click the UI with no device (either desktop harness) | `.claude/skills/ui-harness` |
| run the app on a simulator, two members, seeded library | `.claude/skills/ios-simulator` |
| run the iOS simulator tests or build on a Mac | `.claude/skills/ssh-mac-build` |
| run `api/` locally, point a build at it | `.claude/skills/local-backend` |
| install and read logs on the phone | `.claude/skills/snapsync-device` |

The api's own tests are `docs/backend.md`, "Backend tests (`api/`)".

Main decision record: `changes/archive/2026-08-27-establish-testing-architecture`.

## The checks

| command | what it is |
|---|---|
| `./gradlew build` | **The canonical check.** Compiles every target, runs every JVM test and every gate. Needs no display. Needs `deno` on `PATH`. |
| `./gradlew iosPlatformTest` | The **platform-bound** iOS tests (every module's `iosTest`) on the simulator. macOS only (CI `xcode-27`, or `ssh-mac-build`). |
| `./gradlew androidPlatformTest` | The **platform-bound** Android tests (every module's `androidDeviceTest`) on a Gradle-managed emulator it boots itself. Needs KVM and the SDK. |
| `./gradlew compileIosMainKotlinMetadata` | Linux proxy for the iOS source sets. A **compile, not coverage**. Never describe it as a test. |
| `cd api && deno task test` | The backend suite. Offline by construction. |

### Where each test runs

The shared `commonTest` runs **once, on the JVM**, under `build`. A platform runtime runs only what only it can answer:
the adapters and their contract bindings over the platform's own APIs (Keychain, PhotoKit, the native SQLite driver;
Keystore, MediaStore, WorkManager, DownloadManager). Each platform has the same three CI gates (`ci.yml`): its
**build** followed on the same runner by its **platform tests** (`ios-build`: the signed archive, then
`iosPlatformTest`; `android-build`: R8 over the plain release on a delivering run, then every module's
`connectedAndroidDeviceTest` on one emulator), and its **journeys**
(`journeys (ios)`, `journeys (android)`, section "Journeys").

The shared tests do not run on Kotlin/Native or on ART: there they catch only test NAMES those compilers reject (a
comma for Kotlin/Native, an apostrophe or a space below DEX 040), never shared logic behaving differently at runtime;
every real platform bug comes from an adapter or a driver, through its contract binding. So a difference between
runtimes in shared code is what the journeys catch — they run the composed app on each runtime. The Kotlin/Native
compile of every shared source set is still checked by `ios-build` and the journeys' app builds.

**Deno is a hard prerequisite of `build`.** `:adapter:generic:app:jvmTest` runs the `Backend`
contract against the real `api/`, started as `src/dev/serve.ts --ephemeral` (loopback only, filesystem
store, no bunny zone reachable). Without Deno those tests **fail naming it**. They never turn into
`NotRunHere`. `api/src` is declared as an input of that task, so a backend-only change re-runs them
(`changes/archive/2026-09-23-contract-backend-clients`).

**Build-property-gated source sets are compiled by CI.** Code built only under `-Psnapsync.rig=true` is invisible
to `build`. That is what compile-time containment means, and it is also a blind spot. Both platforms' journeys build
the rig app on every push, which compiles those trees in full. A gated tree that carries **tests** must have them
RUN there too, not only compiled: a compile step on `main` alone lets a gated test set stay broken for weeks. No gated
tree carries tests.

## Where tests live and which targets they run on

### A test lives with the code it tests

A test goes in the module that owns the logic. Suppose a test would need a library or platform API that
the module does not have. That shows the logic is in the wrong module. It is **never** a reason to add the
dependency to the module.

### Logic tests go in `commonTest`

`commonTest` runs on the JVM (see "Where each test runs"). A platform test source set holds only what that platform's
toolchain cannot run anywhere else. Where two targets have equivalent implementations, they share one port contract
(`docs/contracts.md`, "Port contracts").

`commonTest` is where a test *goes*. It is not a reason to *move* code. Do not move a platform-to-neutral translation
into the core just to reach the faster JVM loop. The translation stays beside its inputs, so its test asserts against
the platform's own symbols rather than a copied constant (`docs/architecture.md`, "The core and its layers").

Non-`commonTest` source sets that exist today:

| source set | why | exception? |
|---|---|---|
| `:adapter:ios:ext-safe`, `:adapter:ios:app-only` `iosTest` | these modules have no JVM target, so `iosTest` **is** their common set | no |
| `:adapter:generic:app` `jvmTest` + `:adapter:ios:ext-safe` `iosTest` | JVM-driver and native-driver halves of one storage contract; together they cover both targets | no |
| `:adapter:generic:app` `jvmTest` (backend Live bindings) | they launch `api/` as a local process, which a K/N test executable under `simctl` cannot do. Nothing is lost: the clients are `commonMain` code, and `build` compiles it for K/N | yes, stated in the build file |
| `:ui:components` `jvmTest` | Compose component tests with no iOS counterpart | yes |
| `:test:architecture` `src/test` | it reads the repository's own text | yes |
| `:test:integration` `src/test` | drives the JVM host of the control channel, which is a JVM server. The lost coverage (the composed graph running on K/N over mocks) is partly covered by the simulator app under the contracts and journeys | yes, stated in the build file |

Where a target is genuinely skipped, the build file that declares the source set **says which coverage
is lost and why**.

### Service-backed suites compose real services over port mocks

A suite that needs a service is built the way production builds it: the **real** service over the ports' in-memory
mocks from `:adapter:generic:mock` (`inMemoryDatabases()`, `inMemoryFiles()`, `inMemoryPreferences()`,
`inMemorySecureStore()`, the gallery and access mocks). There are no doubles of the services: what a test observes or
forces, it observes or forces **at the port** — the rows in the in-memory database, the files in an area, a refusal
the mock answers on demand (`inMemoryDatabases(mapOf(name to DbOpen.OldSchema))`), a `Files` decorator that fails a
write.

These suites live in **`:test:data`** (`commonTest` only), which sees the layers, the ports and the mocks together;
its `support/` package holds the shared setups. The ids a test names an event, a device or a photo by are
**`:test:ids`**' (`testEventId("E1")`), which every test source set may link. The mocks' own contract bindings are in
`:adapter:generic:mock`'s `commonTest`, because the mocks are `internal` and only their own module's tests can build
one in a chosen state.

**The data layer** is tested there because `:core:data` may name no mock: its repositories and the backend's protocol
are tested over the real ones — the secure store, a scripted transport, a scripted integrity service — and observed at
the port. Its pure translations (a reply's category, the issuers' answers, a DER chain) are tested in `:core:data`'s
own `commonTest`, and the domain's verdicts in `:core:domain`'s. `:test:data` also tests the application layer's use
cases, over the data they call — the bug report's assembly over real reads (`AssembleBugReportTest`) among them — and
both layers are credited with it. A test of an entry point or a sequence runs it under a `Runtime` of its own, so work
that outlives its caller runs on as it does in the app.

The runtime itself — entry-point bases, expiry and its grace, steps, single flight — is tested in
`:core:scheduling`'s `commonTest` over virtual time, and `:core:inbound`'s log in its own; both modules sit at
zero uncovered lines.

### No `:app:*` module has a test source set

`:app:ios`, `:app:ios:extension`, `:app:jvm` and `:app:desktop` declare no tests. If behaviour
there needs coverage, **move it** into `:core` or an adapter and test it there.

The reasons differ, so keep them separate:
- `:app:ios` and `:app:ios:extension` are **wiring-only by gate**. `detektAppShell`,
  `KotlinShellGuardTest` and `SwiftShellGuardTest` forbid decisions in shell source (see
  `docs/architecture.md`). "Nothing worth testing is there" is what makes leaving them untested safe.
- `:app:jvm` is **wiring-only by the same gate** (`detektAppShell`, `KotlinShellGuardTest`). What it composes is
  exercised by every test that drives the rig's JVM host: `:test:control`'s protocol tests (a relaunch among them)
  and the whole `:test:integration` suite.
- `:app:desktop` is test equipment. It is exempt from the shell laws and is exercised, without gating,
  through `:test:harness-driver`.

**Remaining risk, which must be stated wherever shell correctness is relied on:** the gates do not catch
*mis-transcription*. A forwarding with no conditional that names the wrong collaborator passes every gate.
Most of this risk has been removed by moving code:
- OS callbacks arrive through entry ports (`Lifecycle`, `Links`, `PushNotifications`, `Ui`,
  `ExtensionHost`). The shell forwards each Swift callback to its adapter in one line; what a delivery runs is the
  composition's entry point. The rig's entry tests (`EntryIntegrationTest`, `OsCompletionIntegrationTest`) deliver each
  entry to the JVM root and read what it did; `ExtensionEntryTest` (`:test:data`) pins the extension's re-read.
- The tap → `UiIntent` table is one factory in `:ui:screens`, and it is click-tested there.

What is still uncovered:
- Swift argument-level forwarding: the right entry called with a wrong argument of the same type. (The `BGTask`
  registration is Kotlin's — `IosWake` registers the heartbeat and expires the `Running` its delivery answered — so
  Swift forwards no task identifier.)
- The hand-written shell entries outside the port: `onLaunch`, the event-link activity filter's call site,
  and the log-only callbacks.

Decision record: `changes/archive/2026-09-22-shell-as-driving-adapter`.

## The test-only modules

Each `:test:*` module exists because it provides something a production module may not have. They are
exempt from the production-module laws. **No production main source set may depend on a `:test:*`
module.** The one exception is a source set that a build script adds only under a containment property
(`-Psnapsync.rig=true`). That source set is not part of a production build.

| module | what it provides |
|---|---|
| `:test:contracts` | the contract mechanism and every port contract (`docs/contracts.md`, "Port contracts"). The only module whose **main** code depends on `kotlin-test`. Links into the app only under the rig property. |
| `:test:rig` | the control channel: one HTTP protocol served by an iOS app host and a JVM host (`docs/control-channel.md`, "The control channel (`:test:rig`, `:test:control`)"). The only module allowed `ktor-server-*`. |
| `:test:client` | the typed JVM client of that protocol (`RigClient`, and `levers(…)` — kRPC's generated client — for the typed services), its connection, replaced when it drops, and the waits on a host's events (`awaitEvent`, `awaitScreen`). `rig` (`:test:cli`) sends over the same connection. |
| `:test:control` | what a test says over that client: a person's forms (`Person`), the behaviour DSL, `@Verifies`, plus the JVM host's own tests. |
| `:test:levers` | the operator faces' typed interfaces and their value types (`docs/control-channel.md`, "Typed services"). The mocks implement them and a test calls them; neither sees the other. The only module the kotlinx-rpc compiler plugin runs on. Links into the app only through the mocks and the rig, so only under the rig property. |
| `:test:integration` | the seam → UI-state integration suite, driven only over the protocol ("Integration tests and journeys"). Also the `screenshots` source set, the store captures. |
| `:test:edge` | `LiveEdge`: the real `api/` as a local Deno process, one per test JVM. Used by the backend contracts' Live bindings and the rig's JVM host's second backend. |
| `:test:architecture` | JVM guards over the repository's text. What each guard checks: `docs/architecture.md`, "The laws". |
| `:test:harness-driver` | serves either desktop harness headlessly over HTTP. Dev infra, not a gate ("The desktop harness (`:app:desktop`)"). |

Two support modules outside `:test:*` belong with them: `:adapter:generic:mock`, the mocks ("Mocks"), and
`:app:jvm`, the JVM root the rig's JVM host and the desktop world harness compose the app with
("The JVM root (`:app:jvm`)").

## Mocks and the JVM root

### Mocks

`:adapter:generic:mock` holds **one mock per port**, and each mock has three faces:
- **its durable state** — what the real external system keeps, which a relaunch of the app does not touch: the
  backend's events, memberships and bytes; the photo library; the device's files, databases, user defaults and
  Keychain; the operating system's upload jobs, download session and scheduled wakes;
- **the port face** a process is handed (`port()`), built anew per process over that state — typed as the port,
  and backed by an `internal` class, so an app can reach nothing else;
- **the operator face** (`operator`), a separate public type: the levers (refuse an import, fail a job, expire the
  background time, take the backend offline, play another member) and the reads (the library, the jobs, the objects
  and the pushes the backend would send).

A mock with nothing to pull (`PreferencesMock`, `SecureStoreMock`, `DeviceIntegrityMock`) has no operator face;
`DatabasesMock`'s answers only which databases the device saw opened. The port-typed factories the contract bindings
use (`inMemoryGallery()`, ...) build the same classes over caller-held cells.

- **The backend mock** (`BackendMock`) is the JVM default backend. Its port face is the device API at the
  `HttpTransport` port (`BackendRouter`): it routes each request on the generated templates and answers the statuses,
  texts and JSON bodies `api/openapi.yaml` declares, so the app's real gateway, routes and replies run over it. The
  version a request declares is its own header — `BuildInfoMock`'s cell, which an operator may change to play an
  update in place (`port(declared)` plays it for a baked build). It refuses a gated request with no `Authorization`,
  as every backend does, checks a token it is sent — minted here and unexpired on the device's clock (30 days, as
  deployed) — on the byte routes too, refuses one minted for another device than the path names, and its operator can
  make any operation answer a fault before it runs (`fail(operationId, BackendFault, times)` — a failing store, a
  maintenance window, no answer, a malformed body). It holds the real backend's rules the contract checks and the ones
  it does not: membership is one record with an active/departed state (the real backend's `done`/`left` split is
  observable through no route, so the mock keeps none), the union spans departed members, nothing closes an event (an
  event is open until its open-until date and its photos stay until the operator plays the sweep's completion;
  `closedAt` is derived for builds that predate open-until dates, judged by the mock's clock — a device's mocks pass
  the time they play), a member's received position only ever rises, an event admits any number of devices, a rejoin
  clears the stored manifest version, a strictly older manifest is answered and changes nothing, names are 1–100
  characters, and a write that makes something newly servable records a silent push to every other active member
  holding a token, a random 40 of them past that bound (`BackendOperator.pushes`). An OS upload reaches the mock
  through `BackendOperator.receive`, the byte route, which the upload-job queue mock's network is by default; a
  request to the byte route over the port is answered the same.
- **The transfer mocks are the transfer contracts' `Fake` bindings** (`TransferContractBindingsTest`, beside them). A
  clause the mock fails is fixed in the mock. The PhotoKit tier's one free retry, which no real host shows, stays
  uncontracted.
- **The crash reporter's mock records what its backend received** — each dump and each automatic event, shaped by the
  registered handler, the latest context of each name riding it — and is the `CrashReporter` contract's `Fake` binding
  up to its `RECEIVED` state, whose clauses the real SDK passes too. `ON_THE_WIRE` stays the real SDK's: breadcrumbs
  riding the next event, the build facts, the install id and the size an event arrives at are what the SDK and the
  adapter decide, and a mock imitating them would be licensed only by imitating.
- **`ProcessMetricsMock`** plays the platform's process-metric reports: a report is held until the process listens and
  handed over once, inline on the thread that hands it. Its operator delivers real reports with their identifying
  values randomized once (`MetricReports.kt`). Only the JVM root composes it — the app's process; the extension has
  none, as on a phone.
- **`LibraryAssets`** builds the photos an operator adds — an ordinary 12 MP photo by default, and the kinds the
  selection policy excludes (or must not).
- **`MockDevice`** is the device as mocks — one of each, in common code. The JVM root's `JvmMocks` is one; a rig build
  of the iOS app keeps one for the systems its launch-time adapters mocks (`docs/control-channel.md`, "Launch-time
  adapters"). Each mock's durable state encodes to text system by system (`MockState`), and `DatabasesMock` takes a
  directory, where its databases are files that outlive the process. The module compiles for `iosArm64` for the adapter
  choice alone: only a rig build links it, and `MockContainmentTest` fails the build the day a shipped root names it
  outside that switch.

### The JVM root (`:app:jvm`)

`JvmApp` composes the app on the JVM exactly as `SnapSyncRoot` does on the phone — `composeApp` over `AppPorts`, ports
and nothing else — and the upload extension beside it exactly as `UploadExtensionRoot` does (`composeExtension` over
`ExtensionPorts`), over the adapters **its caller** chooses for each launch, from a durable state the caller keeps:
`JvmApp(scope, durable) { durable -> adapters }`. `JvmMocks` is that durable state as one mock per external system,
and `JvmMocks.adapters(build, attests, http, logSinks)` its launch's adapters (`build` is a `BuildInfoMock`, its
declared version a cell the caller holds, which every request declares); a caller may put the real `api/` behind the
`HttpTransport` port instead (`KtorHttpTransport` over CIO). **`relaunch()` is process death**: the running app's
collectors and launches end, and a new app is composed over a fresh set of port faces over the same durable state —
only once the old app's work has ended, so nothing the dead launch still writes lands after the new one is up. It is
wiring only — no lever, no test DSL — and gated as a shell.

Its stated deviation from the phone:
- process death is a cancellation, not a kill: a cancelled run still runs its `ensure` steps (a wake's re-arm among
  them) before `relaunch()` returns, where a killed process runs nothing more. A test's baseline read after a relaunch
  sees them.
- both processes live in one JVM: the app and the extension each set their own process up over their own process ports
  (the extension's files reach only the shared area, its crash channel is one nobody observes), and a process that
  supplies no log sinks leaves `Log`'s JVM-global writer list alone — the rig's JVM host hands the app's process its
  recorder, which is how `host.logs()` reads the app's log back.

The screen's "now" is the launch's `Clock`, like the core's: a test runs on mocked time only, never the wall clock.

**Both uploaders run, as on a phone.** The app's uploader is the real one over the mocked transfer session
(`UploadSessionMock`: a `URLSession`'s shape — four live transfers, no free retry, each end reported to the app as it
happens), whose transfers the operator lands (`upload-session`'s `complete`); the extension's cycle runs when a caller
invokes it (`extension-host.process()`) and its jobs land through `upload-queue`'s `completeJob`. Both would take the
same photos, so a test about one of them says so: a test driving the extension's cycle fills the app's session first
(`extensionUploadsOnly()`, over `upload-session.transferLimit(0)`: the app starts no transfer, and still walks,
declares and places what it finds, as on a phone whose session is full), and a test under a partial grant, where the
extension withholds by its own admission, lands the app's transfers. The push service re-delivers the token it issued
to a relaunched process's request, as the OS answers every launch's.

**Which OS it plays is the operator's.** By default the JVM host's OS carries no uploader of its own — iOS below 26.1
— so the registry answers `Unsupported` and the app registers nothing. `extension-registry.carried(true)` makes it iOS
26.1 or later: a durable device fact the app reads at launch, so it reaches the app at the next `host.relaunch`, and a
registration made before is kept through the change. The mocked registry judges every change by the photo library's
grant at that moment — under a partial grant it refuses both directions, and keeps the record a full grant made while
reading it as absent until access is full again, as the SE2 recorded (`ExtensionRegistryContract`). The operator's
`extension-registry.registered` is the OS's record itself, whatever the grant.

Its callers are the rig's JVM host (`docs/control-channel.md`, "The control channel (`:test:rig`, `:test:control`)") and
the desktop world harness ("The desktop harness (`:app:desktop`)").

### The JVM root boots cold

Constructing a launch of the JVM root forces nothing the iOS root does not force at process start, so a path that
works only because something else was built first fails over the JVM root as it would on a device — and every rig
test on the JVM host runs over it. The app graph is eager and opens nothing (`ConstructorsTouchNoPort`); what only a
person's arrival runs is `AssembleHost`, which no background launch reaches — so the JVM root and the phone build the
same graph and run the same steps. Decision record: `changes/archive/2026-09-23-harden-seam-bug-classes`.

## Integration tests and journeys

### `:test:integration`: seam → observable outcome

Each test states **one behaviour**, named as a sentence:

```kotlin
@Test
@Verifies(spec = "join-event", requirement = "The join screen verifies the event before offering to join")
fun a_held_details_load_keeps_the_join_gate_loading_until_released() = behaviour {
    val link = given {
        val link = inviteFor(registeredEvent())
        step("the event's details held", act = { backend.hold(BackendCall.EVENT) }, until = {})
        link
    }
    whenever { openLink(link) }
    then {
        screen<Layer.JoiningEvent> { it.phase == JoinPhase.Loading }
        neverScreen<Layer.JoiningEvent> { it.phase != JoinPhase.Loading }
    }
    whenever { backend.release(BackendCall.EVENT) }
    then { screen<Layer.JoiningEvent> { it.phase is JoinPhase.Detailed } }
}
```

`behaviour { … }` (`:test:control`, `app.snapsync.control.behaviour`) starts a **fresh in-process JVM host over the
backend mock on mocked time**, subscribes to its event stream from the start, and closes it. `given` runs shared named
steps (`Steps.kt`), each acting and awaiting its own outcome; then an ordered chain of `whenever`/`then` pairs, each
`then` judged against the events from its own act on. A test cannot name a mock, a port, an entry point or the
composition: the module does not compile against them. Test classes run in up to four JVMs at once, each test on its
own host and port.

No test polls: `TestsWaitOnEventsTest` holds the suite to events with no exceptions, and `DeletionLedgerTest` fails on
a harness that reads the state until a condition holds. No test pins the app's private state (which databases a wake
opens, what was staged at a release): nothing outside the app records it, and the stores' own tests pin what they
open. The marketing screenshots' scenarios (`Shots.kt`), which a device host also plays, wait on the host's stream
through `RigClient.awaitScreen` and `awaitEvent`: `ShotsTest` runs them on a JVM host started to serve its events from
the latest act, as a device host does (`JvmRigHost.start(serving = …)`).

Tests use **mocks only**, with no per-test real system. The port contracts are what justify trusting the
mocks, and the journeys exercise the real systems.

#### How a test waits

The JVM host runs the app on **one loop** (`LaneLoop`, `:test:rig`): every lane both processes run on — the composition
lane, the CPU lane presentation reduces on, the extension's lane — and the channel's own is a lane of it, each on its
own thread, under one rule for whose turn it is and one source of time. So the loop knows what no thread pool does:
when the app is **settled** — no task running, none runnable at the loop's now, and no work outside the app in flight
but what an operator holds. A held request is parked on its lane, not in flight, so a held screen settles; a real
backend's request, or the extension's `process()` on the operating system's own thread, is counted as outside work
until it answers.

The host's event stream (the `world` service over kRPC, `WorldLevers`) carries, in order: each act a caller made
(`Acted`), what the app's runtime tells of each entry point's work — `Delivered`, `Answered`, `Done`
(`docs/patterns.md`, "Entry events") — each state the app showed (`UiChanged`), what the outside systems recorded (the
backend's `BackendReceived` — each request with its address, headers and body as the service received it, an OS
transfer's upload included — `BackendHeld`, `DeviceRegistered` and `PushSent`, and `UnionChanged` — a photo that
became, or stopped being, what the event offers its members — and what it STORED — one event per stored change, each
naming exactly what changed: `EventCreated`, `MemberJoined`, `MemberLeft`, `ManifestPublished` (every applied publish,
with its version, the asset ids it `added` and `withdrew`, and whether it is `final`; a republish of the same set
tells both empty), `BytesStored` (with the object stored, as anyone with access to the storage reads it: an app
session's upload sends its staged file as it was when the transfer was created), `ReceivedReported`, `EventRenamed`
and `EventDeleted`; the transfers' `UploadJobCreated`, `SessionTransferCreated` and `DownloadStarted`, and each one's
end with its outcome — delivered, failed or cancelled — told as the transfer leaves the operating system's hold and
before the app hears of it: `UploadJobEnded` when the app acknowledges the job (a failed job it retries has not
ended), `SessionTransferEnded` when a transfer lands or the app cancels it, `DownloadEnded` when the session finishes
a download or the app cancels it; the photo library's: a walk, an add or an import parked on an operator's hold —
`LibraryEnumerationHeld`, `LibraryAddHeld`, `LibraryImportParked` — a photo an import created (`LibraryAssetCreated`),
an album the app made (`LibraryAlbumCreated`) and a photo that joined one, once per photo as a person would see it
arrive (`LibraryJoinedAlbum`), the access dialog raised (`LibraryAccessAsked`) and the picker presented under a
partial grant (`LibraryPickerShown`); the system UI's `Shared`, `UrlOpened` and `SettingsOpened`; the crash reporter's
`DumpReceived` and `EventReceived`; the databases' `DatabaseFaulted`; the operating system's `WorldEvent.Os`), each
`Settled(now, nextTimer, state)`, and each lane rule broken (`LaneViolation`). A settle's `state` (`SettledState`) is
what systems outside the app record at that moment — `appStorageBytes`, the storage the app's files take, its
diagnostics left out; the library's photos (`libraryPhotos`) and the app's albums as the library holds them
(`albums`); the transfers the operating system still holds (`inFlight`: jobs, session transfers, downloads, each by
what names it); and what the backend derives of each event from its clock and its members' reports (`backendEvents`:
`finished`, `closedForOldBuilds`), which no event can carry because the clock passing a date tells nothing — read at
exactly that settle, so `settled { … }` judges it and hands it on (`given` hands a later `then` the world as it left
it). A field joins only if a system outside the app records it, it is cheap to read at every settle, and some test
asserts it at a settle. Every request a caller makes runs as a task of the loop — an act announced first, a read not —
so everything after an act's announcement is the act's or later.

**An act lands when the app is quiet.** The host queues an act only once no task is running or runnable at the loop's
now and no work outside the app is in flight (`LaneLoop.awaitActable`) — never wherever the test thread's timing
puts its request among the app's tasks. So under mocked time and `turns` a behaviour runs the same order of tasks on
every run, and what the suite measures (`docs/build.md`, "Coverage") is the same number every time. A test
that means to act while the app is mid-way says where, by holding it there: a held call is parked, and a parked app
takes the act — an import parked, a walk held (`library.holdEnumeration`), a backend call held. The operating system's
`process()` is the one outside work that does not keep an act out once it has handed the extension's cycle to its lane
(`LaneLoop.relayed`): all it waits for then is the app, so an invocation whose walk is held lets the test act beside
it — started with `beside { cycle() }`, which returns once the host has announced it. An act a test makes without a
hold therefore lands after what the last one started, never inside it: a claim about a moment inside a run (a second
tap while the first still runs) belongs to the layer that can hold that moment open, the presentation's tests.

**An act's own work ends at its `done`.** A delivery made while a tagged act runs carries the act's tag, and so do its
`Answered` and its `Done` — the entry points a tap's commands are (`OnCreateTapped`, the join's, the leave's), the
`os` service's deliveries, and a mock's own (a landed transfer's `OnUploadFinished`). `Done` comes once the delivery's
run and everything it started have ended, so `event<Done> { it.tag == … }` is "the app finished what my act caused" on
every host — a device too, where nothing settles. `Answered` is only the operating system's answer: several entries
answer and then work on. `Acted` stays the act's own record: an act that delivers nothing still has one, and a
delivery the act caused only indirectly — a session's `OnUploadFinished` after `OnUploadSessionEvents` — carries no
tag. On a device the upload extension's events stay in its own process (its log), so a test that needs its work waits
on what that work caused.

Under mocked time the clock moves only when a test moves it: `advance(d)` — or `advanceTo(instant)`, which may also move
it back and then fires nothing — fires each timer due on the way at its own instant, settling between them, and reports
one `Settled` at the end. A five-second grace costs nothing; a timer is a
method of the mocked world, never a wait.

**The interleaving is a switch** (`-Psnapsync.lanes=…`): `turns`, the default, runs one task at a time in the order
they were queued, the same on every run; `shuffled:<seed>` draws each next task among the runnable lanes from the seed,
so an order a test depends on shows up, and replays from its seed; `parallel` runs every lane on its own thread at once,
as the phone does, to hunt a race. A failure under either of the last two is an app bug or an order the test assumed,
never a flake to retry.

#### The rules

Each rule names what holds it. By construction first — the DSL offers no poll, no timeout parameter and no read of
the app — then a gate, then review.

| rule | held by |
|---|---|
| **Wait on events, never poll.** A test awaits the event it cares about; it never settles and then reads | the DSL (no read, no poll); `TestsWaitOnEventsTest` (no `delay`, `Thread.sleep`, `withTimeout`, system clock or dispatcher in integration sources; no `rigTest`, `awaitState`, `neverWithin` or `eventually` anywhere); `DeletionLedgerTest` (the polling waits stay deleted) |
| **A positive expectation fails the moment the app settles without it**; a negative (`never`, `neverScreen`) holds only once it has. `Settled` exists only to prove a negative; "never, even later" is `settled { it.nextTimer == null }` | the DSL's judge |
| **Time only from the clock mock**, in a fixed zone; a timer fires by `advance`, never by waiting | `TestsWaitOnEventsTest`; the app side is the law "the lanes are the app's only timers" (`docs/architecture.md`, "Steps and scheduling") |
| **A transient is observed only by holding what it waits for**: every external wait needs a hold lever | review |
| **Typed matchers, not equality**: `screen<L> { … }`, `event<E> { … }`, `never<E>`, `neverScreen<L>`. Unordered by default; `inOrder { … }` only where the order is the contract, `times(n) { … }` only where a count is the behaviour | the DSL; review |
| **Observe what a person sees and what the outside world records**: the screen, the backend, the photo library, the push service, the crash reporter's receipts, and of the operating system's record only what the OS knows (handlers handed over and released, wakes and their timing, background-time holds, push registrations, sessions) — never an app-side label such as the trigger a hold began under | the stream carries nothing else |
| **Never** log text, the app's private files (the staging directory included: what the outside sees of it is the storage the app takes, `appStorageBytes`), its databases, the ledger, or `gallery.read` (it runs the app's own selection policy) | the stream |
| **Nothing asserted on a generated id or a random value** (`next-event-id` where a fixed id is needed; mock randomness seeded per test); **no global mutable state** in the app, the mocks or the rig, so tests pass in any order and in parallel | review; `-Psnapsync.lanes=shuffled:<seed>` and `parallel` find what order hides |
| **Work reaches the app only through the loop** | the host: a dispatch onto an app lane from a thread the loop does not own fails the test (`LaneViolation`) |
| **No retries, anywhere** | review |
| **Every test claims the requirement it verifies** (`@Verifies`, below) | `TestsWaitOnEventsTest` |
| **One behaviour per test; setup through shared named steps**, never copied code | review |
| **No timeout inside a test.** One 30-second guard per behaviour catches a hung harness and reports why the app is not settled — what runs, what is queued, what it waits on outside. Host start-up does not count against it, and the real `api/` keeps its own start-up bound (`LiveEdge`'s 180 s) | the DSL |
| **A behaviour ends quiet.** Once its last `then` holds, the host waits for the loop to go quiet before it closes, so a teardown never cuts a pass the act left running — which would make what a run covers a matter of thread timing (measured: `SingleFlight`'s withdrawals moved between runs) | the DSL (`JvmRigHost.awaitQuiet`) |

**Never assert** ledger or download-store content (the protocol carries neither), the app's in-memory state, or call
counts on a mock whose real system records nothing a person could read. If the only possible assertion is internal,
the test belongs elsewhere, as a unit test in its module or a contract clause — which sequence a trigger runs is its
entry point's (`entrypoints/`, read in one file), what a ledger row holds is `OwnUploadRowsTest`'s and
`UploadUseCasesTest`'s (`:test:data`), the extension's per-invocation credential re-read is `ExtensionEntryTest`'s
(`:test:data`, over the composition). A seam with no presentation effect is fully covered by its outside outcomes: a
selection-policy exclusion is proved by missing bytes and a missing manifest entry.

**Each test claims the requirements it verifies.** A test that verifies a requirement of `openspec/specs/`
carries `@Verifies(spec = "…", requirement = "…")` (on the class when every test in it does, on the function
otherwise, repeated for several; `scenario = "…"` narrows it). The journeys carry it too. `VerifiesGateTest` holds
every claim to a heading that exists; `./gradlew :test:architecture:verifiesReport` shows the requirements no test
claims (`docs/architecture.md`, "Tests verify requirements").

A test that needs a missing lever or read adds it **to the vocabulary, classified on both hosts**. It
never reaches past the protocol.

**What it covers, and what judges it.** The suite is instrumented, and plays two parts, both in each module's own
`coverage { }`, and judged against the goal in its own build file (`docs/build.md`, "Coverage"):
- It also covers the unit measurement of the WIRING — the three `:core:composition:*` modules and `:app:jvm` — and of
  `:core:entrypoints`, whose blocks name it in `alsoCoveredBy`. The wiring graph is not unit-tested by law and is
  smoke-tested here, so this suite is the test written for it. Everything else it runs — the other core layers —
  reaches zero through its own unit tests, never through a scenario that happens to pass through it.
- What it covers of each core module ON ITS OWN is judged by that module's `integration(…)` target, against a goal of
  95 % instructions and 85 % branches: `integrationCoverage` runs right after the suite and fails when a module falls
  below its target. It judges the suite, and counts toward no module. Its table:
  `build/reports/integration-coverage/summary.md`.

### Journeys: the contracts' safety net

A few end-to-end runs with **everything real**: the rig build on **one** simulator or emulator, `api/` served locally,
and the real photo library — the same journeys on iOS and Android. They cover creating and joining an event, the app's
own photos reaching the backend and the union, the app receiving another member's photos into its library, and photos
that **move** (capability `receiving-photos`, "Received photos arrive in full fidelity"; `delivery`, "Only the
original is uploaded, complete"): another member's iPhone Live Photo and real Android motion photos each arrive
moving, in the phone's own form, and the app's own Live Photo or motion photo is shared whole. That other member is
played by the journey itself (`Member`), over the backend's **public HTTP surface only**, with real camera bytes, so
the app's download ends in a real photo-library import.

The moving photos are **real camera files**, because a synthesized one is only as real as our idea of the format
(the motion photo whose sound hung every iPhone import passed a two-frame, soundless fixture): an iPhone SE2's own Live
Photo, scrubbed of its location and silenced, committed under `journeys/resources/moving/`, and five phones' motion
photos (Pixel 6 Pro; Pixel 8a, two video tracks; Samsung One UI 5 and 6 with sound; a One UI 6 HEIC) from Immich's
test assets. Those are AGPL-3.0, so they are never committed: `:test:journeys:fetchMotionPhotos` fetches them pinned
to one commit and checks each SHA-256, into the journeys' resources under `motionphoto/`. A moving photo reaches the
app's library through `gallery.addMoving` (the camera's files as they are), and the library's census
counts what moves (`census.moving`: Live Photos on iPhone, motion photos whose video is where their XMP says on
Android). It is never a JVM-host lever or a private route,
because a member the backend could tell apart from a device is not a member. One simulator, because a second
fresh simulator's first-boot work swamped the hosted runner (it tripled the job and made the journeys flaky).

- Source set `journeys` in `:test:journeys`. `build` compiles it and never runs it: the module's program runs it
  (`journeys`, its `main`, installed by `:test:journeys:installDist`), in its own JVM through JUnit.
- They run in the `journeys (ios)` CI job (`journeys run --platform ios` boots the simulator and the backend, after the
  simulator app's contracts) and the `journeys (android)` one (`journeys run --platform android`, on an emulator the job
  boots, over every real adapter Android has — only the crash reporter is mocked, and the iOS-only upload-job queue
  and extension registration). There they run in the program's own bare JVM, started once the builds are done
  (`scripts/journeys-build`). No Gradle is alive next to the simulator: a Gradle daemon and a test JVM starting there
  pushed the runner into swap, and the app timed out a response the backend had sent 9 s earlier (run 36173548419).
  Locally, the same two commands reproduce a job. They gate merges. On a failure the job prints the
  failing assertion's message in its log.
- They **wait on what the screen shows** (`RigClient.awaitScreen`, on the device host's events), then read the real
  system once — the backend's union, the photo library — and never poll. The real systems have no event, bar one:
  the local backend's request log, a line per answered request, which `BackendRequests` follows as the file grows —
  the wait where the app is closed and its screen tells nothing. A read that disagrees with the screen fails at once,
  naming what it saw. `TestsWaitOnEventsTest` holds them to it (every
  journey verifies a requirement, none polls, none reads the app's log); the wall-clock rule is not theirs, because a
  device runs on real time and the bound is the client's wait.
- They **fail, never skip**, when an address is missing.
- **Read a journey failure first as a missing contract clause**: the mocks lack a behaviour. Add the
  clause, and the mocked suite then covers it.

Decision records: `changes/archive/2026-09-24-integration-over-control`,
`changes/archive/2026-09-25-one-simulator-journeys`.

## The desktop harness (`:app:desktop`)

A Compose Desktop window, `./gradlew :app:desktop:run`: **test equipment, not a product**, and the one place every UI
state is reviewed without a device. It mounts the real `:ui:screens` `StatusScreen` in a phone frame (about 390×844,
`PhoneFrame`, through `ScreenPane`). The control pane is raw Material 3, never `App*`, holds no logic, and carries no
tests.

**No UI state is forged:** a screen fed canned inputs can show a frame the app never reaches. Every state is reached
here through the mocks' levers, including the screens the app shows only while it waits. The mocks answer at once, so
those exist for a moment no reviewer can catch; the inspector's **Hold** switches keep the backend's event-details
load, create, join, leave or manifest publish — or the library's enumeration — unanswered until released (the same
levers are the typed `backend.hold` and `library.holdEnumeration` over the rig, `HeldScreenIntegrationTest`).

**World.** The app is the one the JVM root composes ("The JVM root (`:app:jvm`)") over a fresh set of mocks. The phone
pane (`ScreenPane`) renders exactly what the app showed on its `Ui` port and hands every tap back as its `UiIntent`: the
harness builds no status host, so the screen is the app's own, commands and all — create, the join gate, leave,
reconfigure, rename, the bug report. The inspector plays the mocks' **operator faces** through a **single
controller**, one named method per control, with no mutation inside composables, and reads only them and the
screen. It offers:
- presets (Clean, Enrolled, Fresh join, Re-provision (dedup), Foreign download). Each builds a fresh app over fresh
  mocks, because deposited state cannot be un-set, and joins through the app's own create form and join gate.
- **Invoke extension**: the extension's `process()` through its entry port, then the silent push a member's upload
  makes the backend send, whose receiver is the download reconcile. **Heartbeat** fires the scheduled wake.
- gallery and backend columns, the upload queue (Complete / Fail with what the OS says of it), downloads
  (Stage), failure levers, and Create event with a past or future start.
- an engine console that streams the log, each invoke's `ProcessingAnswer`, and what the share sheet was handed (it
  is copied to the clipboard).
- a Light/Dark phone toggle.

Every mutating action ends with the operating system's foreground entry — the phone's own status refresh — and the
inspector's snapshot also follows the app's own changes (an import landing, the screen moving). The app is composed on
a serial, non-UI scope, matching the device shell's dispatcher lanes.

With `-Psnapsync.attach=<url>` the world harness instead **mirrors a remote rig host** (JVM host,
simulator or phone). It renders `StatusScreen` from the host's wire `UiState` and hands every tap to the host's
screen as the intent it is (`screen.tap`), surfaces included: they open in the host's container and come back with
the next state. Forward the port first, because hosts bind loopback only.

**Headless:** to click or screenshot the harness without a display, load `.claude/skills/ui-harness`
(`:test:harness-driver`, `driveWorld`). **Never** use `java.awt.Robot`, and never capture
the real screen `:0`. It raises a portal consent prompt and blocks until someone answers.

Decision records: `changes/archive/2026-07-03-add-full-stack-harness`,
`changes/archive/2026-07-31-add-bug-report-description`.

## Measured on hardware, not asserted

Behaviour that only hardware shows is **not** asserted by unit tests. Such a test only restates its own
fixture. Instead:
- **What a host can reach is stated by the contracts' bindings** (their literal reachable-state sets), not
  by smoke tests that call the platform without asserting anything.
- **Reachable on the simulator app, so asserted live there:** PhotoKit under a full grant (and, relaunched, a partial
  selection, a refusal and an undecided grant: the reads, and the requests iOS answers without asking), asset and
  album creation, imports (including Photos accepting a received motion photo, taken apart, as ONE Live Photo:
  `LivePhotoImportContract`), and both app-process `URLSession` transports over the default session (everything except
  the background session's lifecycle).
- **Device-only, reached through recordings replayed on every build:** the upload-job subsystem (recorded
  *inside the extension*, where production calls it), extension registration including its refusal under
  a partial grant, `BGTaskScheduler`, the Keychain and App Attest.
- **Device-only with no contract:**
  - the background session's lifecycle (survival across suspension, relaunch delivery, reattachment,
    invalidation),
  - the background download session following a `302` to the bytes, and resuming an interrupted
    redirected transfer from the redirect's TARGET (never the original URL) — so an expired target ends
    that transfer as a `403` until the next reconcile. Measured on the SE2 (iOS 26.6, 2026-10-05) by a
    one-off run of `DownloadContract` in the rig app over an https tunnel; `IosDownload` has no
    `URLSession` seam, so no recording can carry it (`changes/incremental-union`, design "Measured").
    Android's `DownloadManager` half is a live clause (`A_REDIRECT_IS_FOLLOWED_TO_THE_BODY` on
    `ANDROID_EMU`); its retry goes back to the original URL. Re-measure at the next iOS major,
  - APNs delivery,
  - the limited-access alert's arming,
  - protected data before first unlock.

  These stay as **recorded on-device measurements with an expiry trigger** in the adapter's KDoc or the
  decision record (for example "re-measure at the next iOS major"). No clause is written against a target
  that cannot show the property.
- A remaining smoke test is allowed only for a device-only surface no contract binds yet, and it names the
  change expected to replace it.
- What an Apple API *declares* (enum cases, nullability) is read from the Kotlin/Native platform klibs
  and pinned by `PlatformVocabularyPinTest`. Do not use a copy of the constants. See `adapter/ios/AGENTS.md`, "Reading
  the Apple SDK from Linux".
