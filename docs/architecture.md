# SnapSync architecture

How the app and the backend are put together, which rules hold them in shape, what enforces each rule and why it
exists. This is an engineering doc, not a contract: what a user can observe is specified in `openspec/specs/`, and the
reasons behind a *behaviour* live in its decision record (`openspec/changes/archive/<id>`). The reasons behind an
*engineering* rule live here, beside the rule ("The laws"), and in `docs/patterns.md`, which is how to write code in the
layers.

This file holds what every change needs: the layers, where code goes, and the laws. The rest is cut by task:

| topic | file |
|---|---|
| how to write code in a layer | `docs/patterns.md` |
| what each port is, what each entry point takes, who owns which state | `docs/ports.md` |
| how a port's promises are proven | `docs/contracts.md` |
| the device's credential, the membership, receiving, the event album | `docs/concepts.md` |
| the api: state, routes, trust on its side, its tests | `docs/backend.md` |
| what the api records, and reading it | `docs/request-log.md` |
| the manifest, the stored bytes, resumable uploads, the encrypted file format, files on the device | `docs/storage.md` |
| what a wake runs, the heartbeat, push | `docs/background.md` |
| the iOS processes, frameworks and uploaders | `docs/ios.md` |
| components and translated words | `docs/ui.md` |
| complexity and coverage ratchets, build logic, generated files | `docs/build.md` |
| where tests live and run, the mocks, the journeys | `docs/testing.md` |
| how the rig's protocol is built | `docs/control-channel.md` |
| configuration, the backend's deploy, the sweep, CI | `docs/deployment.md` |
| TestFlight, Play, the store listings | `docs/release.md` |

**The gates are the authority, and this doc explains them.** Almost every rule below is a check that fails
`./gradlew build` (or `deno task lint` / `deno task test` for `api/`). Where the doc and a gate disagree, the gate
wins: fix the doc. A rule marked **review** has no gate, and only a reviewer who knows it can hold it.

**The standing principles.** These decide every choice the rules leave open:

- **A clean architecture is the goal**; behaving the same for a user is a constraint a change respects, never the goal.
  A compromise is not kept because it is behaviour-neutral.
- **It is kept clean continuously.** Propose, prefer and recommend the architecturally clean solution — never the
  smaller diff because it is smaller. When the clean one costs more, say so and recommend it anyway.
- **No dead production code.** What a change leaves unused is deleted in that change. A use only by a test, the rig or
  a mock keeps nothing alive.
- **Build logic lives in `build-logic/`**: a convention plugin, task, detekt or coverage wiring goes straight into the
  included build, never into a root build file.

Main decision record: `changes/archive/2026-07-17-establish-target-architecture`. Seam, failure, state and concurrency
rules: `changes/archive/2026-09-23-harden-seam-bug-classes`.

## Overview

```
api/        the backend: Deno + Hono on bunny Edge Scripting, a relational store, a byte store (`docs/backend.md`)
site/       the Astro landing and no-app download pages (served by api/ from the storage zone)
iosApp/     the Xcode project: the app target and the upload-extension target (Swift shells only)
core/ adapter/ ui/ app/ test/      the Gradle modules (below)
build-logic/    the included build: every convention plugin, the project's detekt rules, the diagrams (`docs/build.md`)
architecture/   GENERATED diagrams (`docs/build.md`)
```

### The module set: three groups

Every module in `settings.gradle.kts` belongs to exactly one group. The group names the law that justifies the
module's existence. A structure that no law justifies is a **package**, not a module. The enumeration lives in
`ModuleSetTest` (`:test:architecture`). Adding a module means adding the `include` **and** placing the module in one
group, with the group's argument in the commit.

| group | why it exists | members |
|---|---|---|
| **Withholding** | withholds a dependency (third-party, platform, or another layer) from its consumers by compile error | the core's layers (below) · `:ui:state` `:ui:screens` `:ui:components` · `:adapter:ios:ext-safe` `:adapter:ios:app-only` `:adapter:ios:ui` `:adapter:generic:app` `:adapter:generic:mock` `:adapter:generic:sentry` `:adapter:generic:motionphoto` `:adapter:android` · `:test:levers` (the mocks withheld from the tests that call their typed faces) · `:app:ios` `:app:ios:extension` `:app:android` `:app:desktop` |
| **Contained** | exists so that something is **absent** from a production build, and is linked only under a build property | `:test:rig`, `:test:contracts`, `:test:launch-adapters` (`-Psnapsync.rig`) |
| **Support** | never linked into a shipped-format binary, exempt from production-module laws | `:app:jvm` `:test:integration` `:test:architecture` `:test:harness-driver` `:test:edge` `:test:client` `:test:control` `:test:cli` `:test:journeys` `:test:data` `:test:ids` `:test:partial-grant` `:test:no-grant` `:test:verifies` |

Key placements:

- `:ui:components` is the only module that may depend on Material 3.
- `:ui:state` is the screen's vocabulary — `UiState` (display values only) and `UiIntent` — and references nothing
  project-internal, so `:ui:screens` and `:ui:components`, which see it and nothing of the domain, cannot name a domain
  type. Presentation maps the domain into it.
- `:test:contracts` is the only module whose main code may assert (it withholds `kotlin-test`).

There is no per-module prose inventory: each module's build file and its code's KDoc say what it is. The live graph is
`architecture/modules.md`.

### The core and its layers

The core is the modules under `core/` (a path grouping, not a module): one module per **layer**, each with its
package at `app.snapsync.<layer>` — so `:core:domain` is `app.snapsync.domain`. Each layer declares only the edges its
law permits, always with `implementation()`, so a forbidden reference does not resolve — fully-qualified names,
typealiases and generated source included, which a text scan would miss. The permitted edges are `ModuleSetTest`'s
`permitted` map; the one edge outside a layer's law is its tests' `:test:verifies`, inside `commonTest.dependencies`
only (an annotation that depends on nothing).

```
                 domain  ◀── every layer that names its values (it depends on nothing)
format ──▶ domain        wire (nothing)        inbound (nothing)
ports ──▶ inbound, domain
scheduling ──▶ inbound, ports, domain
data ──▶ domain, ports, wire, inbound, format, scheduling (its turns only)
application, query ──▶ domain, data, inbound, format
presentation ──▶ domain, query, inbound, :ui:state
entrypoints ──▶ inbound, scheduling, domain, ports, application, data, query, presentation, :ui:state
composition/process ──▶ the layers below presentation · composition/extension ──▶ + composition/process
composition/app ──▶ composition/process and every layer, :ui:state
```

The layer table — what each holds, what it may see, the complexity it is held to (cyclomatic / cognitive per
function: the threshold of its detekt tier in `config/detekt/`, which flags a function at or above it), and what
proves it:

| layer | holds | may see | detekt threshold (cyclomatic / cognitive) | proof / budget |
|---|---|---|---|---|
| `domain` | values and verdicts, by concept (`time`, `event`, `sharing`, `asset`, `device`, `upload`, `receiving`, `album`, `report`…): the identities, the dates, the policies, the evidence types — pure, no I/O, no state, no format | nothing — no module, no library | 5 / 5 (`domain`) | `DomainPurity`, `NoTopLevelFunctions`; unit coverage zero-miss |
| `format` | the text a value takes on the wire and in a store, once per format (`TimestampText`, `InviteLinkText`, `EncryptedFileFormat`, `LegacyMembershipText`, `PushPayloadText`…) — total decoders: a typed library catch, never a throw | `domain` | 19 / 20 (`core`) | `OnlyInvalidProgramStateThrows`; unit coverage zero-miss |
| `wire` | the backend's HTTP shapes, generated from `api/openapi.yaml` | nothing | 19 / 20 (`core`) | generated; `BackendContract` |
| `inbound` | how work **enters**: the four inbound kinds, their handles, the `Trigger`, the structured `Log`, the opt-in markers (`@InboundImplementation`, `@CompositionOnly`, `@AppProcessOnly`) | nothing | 19 / 20 (`core`) | the opt-ins; unit coverage zero-miss |
| `ports` | every port interface, the event ports' `*Handlers` bundles, and the ports' data vocabulary — nothing else | `inbound`, `domain` | 19 / 20 (`core`) | `PortsHoldInterfacesOnlyTest`, `PortBundleTest`, the contracts (`docs/testing.md`) |
| `scheduling` | how work **runs**, not knowing the work: the `Runtime`, the entry-point bases, `Run`/`Steps`, single-flight `Sequence`s, `Observation`, `SettledWatch`, `SharedState`, `Exclusion`, `JoinedWork`, `SessionDrains`, `ScreenDisplay`, `RootScopeFailures` | `inbound`, `ports`, `domain` | 7 / 9 (`scheduling`) | `CoroutinesInScheduling` (only this layer starts coroutines, shares a flow or holds a turn) |
| `data` | the repositories over the ports and the backend's protocol over the transport — translation, never a decision: every branch is a domain verdict's, as an exhaustive `when` used as an expression | `domain`, `ports`, `wire`, `inbound`, `format`, and of `scheduling` its turns | 4 / 4 (`data`) | `DataShape`, `StoreWritesAnnounceTest`, `DataTakesTurnsTest` |
| `application` | one use case per operation a trigger runs, called only by an entry point (`EntryPointCall`), never by another use case | `domain`, `data`, `inbound`, `format` | 4 / 4 (`application`) | the `EntryPointCall` opt-in |
| `query` | what the screen reads, never written: the query states, the lookups, the request statuses | `domain`, `data`, `inbound`, `format` | 5 / 5 (`query`) | `QueryReadOnlyTest` |
| `presentation` | the UI-state reduction: `StatusContainerHost` and its parts, mapping the domain into `UiState` | `domain`, `query`, `inbound`, `:ui:state` | 5 / 5 (`presentation`) | the compiler (no `application`, `entrypoints` or `data` edge) |
| `entrypoints` | what happens on a trigger: one entry point per operating-system trigger, a short list of steps that orders and never decides; the host's assembly (`AssembleHost`) | `inbound`, `scheduling`, `domain`, `ports` (vocabulary only), `application`, `data`, `query`, `presentation`, `:ui:state` | 4 / 4 (`entrypoints`) | `EntryPointShape`, `OneCallPerStep`, `EntryPointsCallNoPortTest` |
| `composition/*` | construction only: named graph classes of `val`s and one composing function per process — `process` (every process's), `extension`, `app` | the layers they wire (`ModuleSetTest`) | 2 / 1 (`composition`) | `CompositionIsWiringTest`, `PortBundleTest` |

Every core layer also holds the cross-cutting rules: no function-typed constructor parameter or property, no
`fun interface` (`NoFunctionTypes`), no top-level function but a process's composing function (`NoTopLevelFunctions`).
A constructor touches no port (`ConstructorsTouchNoPort`) in every layer that builds over ports — `inbound`,
`scheduling`, `domain`, `data`, `application`, `query`, `entrypoints`, `presentation` and the composition — and
`domain`, `format`, `inbound`, `scheduling`, `data`, `application`, `query` and `entrypoints` throw only an
`InvalidProgramState` (`OnlyInvalidProgramStateThrows`). Every number in a tier is a ceiling that only falls
(`docs/build.md`, "Complexity ceilings (fall only)").

### Where code goes — the placement guide

Ask in this order; the first yes is the layer.

| question | layer |
|---|---|
| Is it pure — a value, a rule over values, a verdict? | `domain` |
| Is it the text a value takes on the wire or in a store? | `format` |
| Does it translate a port, or own a store? | `data` |
| Is it one operation a trigger runs? | `application` |
| Is it read-only state the screen follows or asks? | `query` |
| Is it when or how work runs, without knowing the work? | `scheduling` |
| Is it what happens on a trigger — the steps, in order? | `entrypoints` |
| Does it map state into what a screen shows? | `presentation` |
| Is it construction only — which instance goes where? | `composition` |
| Does it talk to a platform API? | an adapter |

A type a port carries is the port's vocabulary (`ports`); a helper every adapter shares is the adapter base's
(`:adapter:generic:app` — `HandlerSlot`, `PlatformCalls`, `DateLocales`, the annotations). A use only by a test, the
rig or a mock keeps nothing in production: such a helper lives in the test equipment.

**Allowed targets.** The core's modules and the `:ui:*` modules compile for exactly `jvm`, `iosArm64`,
`iosSimulatorArm64` and `android`, declared once by the `snapsync.targets` convention plugin in the `build-logic/`
included build. No such module lists its own targets; it may configure one the plugin declared (its test
runtime, say). Adding a target is an edit to the plugin and this list, not to any law.

The `android` target is its own plugin, `snapsync.android` (AGP's `com.android.kotlin.multiplatform.library`), which
`snapsync.targets` applies and which every other multiplatform module the Android app links applies beside its own
`jvm`/iOS list (`:adapter:generic:*`, and the rig's `:test:rig`, `:test:launch-adapters`, `:test:contracts`). It reads
the SDK levels from `libs.versions.toml` (minSdk 30 — scoped storage enforced, one code path, and the level the device
tests run at too) and **lowers the bytecode to `android-jvmTarget` (17)** while the toolchain stays JDK 25: D8/R8
dexes what the Android compilations emit, and R8 over the whole graph is built on every push (`ci.yml`'s
`android-build`, the plain release) and run by every Android journey (`journeys (android)`, the rig release). It
declares no host tests — `commonTest` runs on the JVM — and device tests only where a module has
`src/androidDeviceTest` (the adapters' contract bindings), run on a Gradle-managed emulator by `androidPlatformTest`.
The Android app itself is ONE process with ONE composition (`:app:android`'s `SnapSyncRoot`, built in
`Application.onCreate`) and ONE adapter module (`:adapter:android`): iOS splits its adapters because its upload
extension is a second process with linkage limits, and Android has no second process.

The layer split is the one place where withholding is done by an internal boundary. It was chosen because the text
gates it replaced had to enumerate violation forms, could not see generated code, and passed green when their
directory was renamed.

### Adapters

The adapter tree is two levels deep, `adapter:<platform-axis>:<linkage-leaf>`, and the prefixes are
paths, not modules. Each axis names the question that separates its leaves:

- **ios axis = process linkage.** `ext-safe` may link into the upload-extension process. `app-only`
  must not. It owns the app-process `URLSession` adapters, whose OS-reattached session ids make an
  extension-side link unsafe. `ui` is app-only too and holds what needs Compose and UIKit's UI: the `Ui`
  adapter (the Compose scene SwiftUI pulls, and the scene rule), the `Lifecycle` adapter, and the
  main-confined `SceneRecord` they share.
- **generic axis = shippability.** `app` ships in the app and extension binaries — the adapters every platform shares
  and the adapter base (above) — and so does `sentry`: the crash reporter, the `CrashReporter` port over the Sentry KMP
  SDK, ONE seat for iOS (both processes) and Android, because it is where "nothing unshaped leaves" is enforced. It
  reads no platform API: the build's facts arrive in `CrashOptions` from `BuildInfo`. It is its own module because it
  withholds the SDK. `mock` never ships. Each mock is a durable state, a per-process port face and a separate operator
  face (`docs/testing.md`, "Mocks"); the classes behind the port faces are all `internal` and every face is
  port-typed, so honesty is checked by the compiler: an app is only ever handed a port.

Adapters are named for the technology and hold implementations only. Finer structure is packages.

### Binaries

| binary | composition root | calls |
|---|---|---|
| iOS app (`SnapSyncKit`) | `:app:ios` `SnapSyncRoot` | `composeApp` (`:core:composition:app`), over `AppPorts` |
| iOS upload extension, iOS 26.1 and later (`SnapSyncUploadKit`) | `:app:ios:extension` `UploadExtensionRoot` | `composeExtension`, over `ExtensionPorts` |
| Android app | `:app:android` `SnapSyncRoot` | `composeApp`, over `AppPorts` |
| JVM root — the desktop world harness, the JVM rig host | `:app:jvm` `JvmApp`, over adapters its caller chooses (the mocks by default) | `composeApp`; `composeExtension` beside it, each over its own process ports (a process that supplies no log sinks installs no log writer: `Log`'s writers are JVM-global) |

## The laws

Grouped by theme, one row each: the law, the gate that holds it, and why it exists — where it matters, the
alternative that was rejected. Gates live in `:test:architecture`
(`test/architecture/src/test/kotlin/app/snapsync/architecture/`) or are detekt rules (`build-logic/detekt-rules`,
configured in `config/detekt/`) unless noted. **review** = no gate. Every rule
stands here once; `docs/patterns.md`, "The rules, one by one", teaches them with examples.

### Layers and edges

| law | gate | why |
|---|---|---|
| The build's module set equals the three groups, each module in exactly one | `ModuleSetTest` | a module no law justifies is a package; an unplaced one grows edges nobody argued for |
| A core layer references only its permitted layers, through `implementation()` edges | the compiler + `ModuleSetTest` | a forbidden reference must not resolve at all; an `api()` edge would republish a layer to every consumer |
| The core names no platform API, imports only its per-layer allowlisted libraries, and holds no main source set but `commonMain` | the compiler + `PlatformCodeContainmentTest` | platform code behind a port is code a mock can replace and a second platform need not re-make |
| Only `:ui:components` sees Material 3, its icons, or the QR library | the compiler | the design system is one module's |
| Core and `:ui:*` modules declare no target list of their own | **review** (`snapsync.targets` declares them) | one place to add a target |
| Every core module is scanned by exactly one detekt tier | `DetektTierCoverageTest` | a module no tier reads holds no rule |
| The UI modules declare only their permitted edges: `:ui:state` nothing of ours, `:ui:components` the state, `:ui:screens` both | `ModuleSetTest` | no domain type can be named in a screen |
| Every path filter of a detekt tier, `includes` and `excludes`, matches a file | `DetektGlobs` | a filter left behind by a move silently stops checking |

### Ports

| law | gate | why |
|---|---|---|
| Anything touching an external system (time, files, network, platform) goes through a port, named for the **need**, never the technology; the process-level ports are one external system each (`CrashReporter`, `ProcessMetrics`, `LogSink`, `Clock`, `Crypto`, `ProcessInfo`, `SystemUi`, `BackgroundTime`, `ThreadLabel`, `EntryEvents`) | **review** (partly the compiler: `ports` cannot import Ktor, nor SQLDelight beyond its runtime interfaces) | a technology-named port leaks its library into the core |
| `ports` holds interfaces, the `*Handlers` bundles and data vocabulary only — no helper, no object, no decision | `PortsHoldInterfacesOnlyTest` | logic beside a port is code no adapter implements and no mock replaces |
| Every port extends `Port`; a bundle (`AppPorts`, `ExtensionPorts`, `ProcessPorts`, the device bundles) holds ports and nothing else | `PortBundleTest` | a root that hands the core a service, a constant or a lambda decides for it |
| A port answers every expected failure as a value — a sealed answer, never a throw; an adapter catches its library's failure once, typed, and translates it | `PortGridTest` (no `@Throws`) + each port's contract | a throw crosses the seam untyped, and a caller forgets it |
| Ports never call ports: no adapter's constructor takes a port | `PortsNeverCallPortsTest` | combining two systems is a decision, which belongs where a mock can see it |
| A port takes and answers its own types; the data layer translates them into the domain's. `CrashReporter` is the named exception: its types are the report itself | `PortVocabularyTest` | a change of a rule's vocabulary never reaches an adapter |
| An adapter's constructor takes no function; an adapter declares, with `@NeverAnswers`, the answers its code cannot give | `AdapterConstructorTest`, `NeverAnswersCheck` + `AdapterCoverageTest` | a callback wired past `inbound` is a seam nobody tests; an unclaimed cell is an untested answer |
| Every port-grid cell is covered by a clause run against a real implementation, and recorded by its port's proxy | `ClauseCoversTest`, `ProxyCompletenessTest`, `ContractCoverageTest` | a mock that answers what no real adapter does tests nothing |
| A platform's magic values, ABI integers and error tables stay in adapters | `PhotoKitAbiContainmentTest` + **review** | a bare literal no gate can see collides with the next platform's |
| Production has no development control. What a rig build does differently is an adapter its launch chose; `EntryEvents` is the one port only a rig listens to, and it answers nothing | `ModuleSetTest` + `MockContainmentTest` (what a rig launch chooses from is linked by no shipped root) | a switch the core reads is a branch shipped for a test; a declared line of the launch's adapter choice shows the same variability where a rig build is composed |

### Inbound and entry

| law | gate | why |
|---|---|---|
| What the operating system tells a process arrives through **entry ports** (`EventPort<H>`), delivered raw through the inbound kind its handler is typed by; a root keeps one-line forwarders | `EntryIntegrationTest`, `OsCompletionIntegrationTest`, `ExtensionEntryTest`, `ListenDoorTest` + shell gates | a root that decides is untested; one door per system keeps every delivery labelled and contained |
| Only the runtime's entry-point bases implement an inbound kind | the compiler (`@SubclassOptInRequired(InboundImplementation)`) | every delivery must pass the code that labels, times and contains it |
| Only a composition builds a `*Handlers` and calls `inbound` | `ListenDoorTest` + `@CompositionOnly` | registration is wiring; a second site is a second, untested wiring |
| One entry point per operating-system trigger, named for it, ordering steps and deciding nothing; it calls no port | `EntryPointShape`, `EntryPointsCallNoPortTest`, the `entrypoints` tier | read top to bottom, the entry points are what the app does on every trigger |
| **Host-first:** only a person reaching the app assembles the screen host — `OnForeground` and the UI's `onLive`/intents run `AssembleHost`; a push, a wake or a relaunch builds no host and installs no subscription | `EntryIntegrationTest`, `OsCompletionIntegrationTest` | a cold background launch must not run the launch reconcile (it re-registers the extension) or follow the grant; an eager host in the graph (rejected) would have |
| Commands cross one door: presentation fires every command through `UserCommands`, each a `UserCommand` over an entry point, fired and never awaited | the compiler (presentation has no `application`/`entrypoints` edge) | a screen that calls work directly bypasses the entry point that labels it |
| Only an entry point calls a use case | the compiler (`@EntryPointCall`) + `OptInPinsTest` | a use case called from another becomes a hidden sequence |

### Steps and scheduling

| law | gate | why |
|---|---|---|
| Only the runtime starts coroutines and shares a flow as state (`SharedState`); work a run does not await is `detached` | `CoroutinesInScheduling` | a launch past the runtime escapes its label, its background-time hold and its containment |
| A step is one call: `required`, `isolated`, `child`, `ensure`, `detached` blocks each hold one statement | `OneCallPerStep` | the step's name is what it does, so the list reads as the trigger's overview |
| Work several triggers ask for runs single-flight (`Sequence`) | `SingleFlightTest` | one more pass however many join; a waiter whose time is up withdraws without cancelling others |
| Two runs that must not overlap name an `Exclusion`: the run that holds it releases its own `turn` in an `ensure` step, work that yields skips and says so, work that must run waits its turn `alone`; callers of work already under way join it (`JoinedWork`) | `ExclusionTest`, `JoinedWorkTest` + `CoroutinesInScheduling` (no `Mutex` outside this layer but a class's own, `ownLock`) | when work runs is scheduling's; a mutex inside a class of another layer hides the rule from the runs that must obey it |
| Data reaches scheduling for its turns — `Exclusion`, `JoinedWork` — and nothing else | `DataTakesTurnsTest` | a store two runs reach must take turns; when and on what lane work runs is still not data's |
| The lanes are the app's only source of timers and threads; the main thread is named only by allowlisted platform-UI adapters | `TestsWaitOnEventsTest`, `MainLaneContainmentTest` | a host that owns the lanes owns the app's time, so tests wait on events, never on time |
| A delivery the platform makes once is persisted before its entry point returns | **review** | after the callback returns, the process's runtime is not ours to assume |
| No OS completion handler is stored in a mutable field: it rides its delivery as a `Completion`, answered once | `OsHandlerContainmentTest` + `EntryPointTest` | a stored handler is answered twice or never |
| Mutable state touched from an OS callback thread is confined to a named lane (`@ConfinedTo`) or is a thread-safe primitive | `ConfinementGateTest` (heuristic) | a callback arrives on threads it does not choose |
| `steps { }` is written only inside a run | the compiler (a member of `Run`) | a step outside a run has no label, no expiry and no containment |
| In-flight uploads are stopped only at a leave | `ProducerExclusivityTest` | nothing repairs an orphaned upload, so its photo would never arrive |

### Errors and containment

| law | gate | why |
|---|---|---|
| The layers throw nothing but an `InvalidProgramState`, whose `because` is a literal (`domain`, `format`, `inbound`, `scheduling`, `data`, `application`, `query`, `entrypoints`); nothing catches it | `OnlyInvalidProgramStateThrows`, `InvalidProgramStateBecause` | an expected failure is a value; a broken guarantee ends the process with its crash report rather than limping on |
| The core catches only typed third-party failures (in `data`, `format`, `wire`); a bug is contained at the sites `CatchSitesTest` licenses only — a run's containment, `isolated`, a pass's outcome, a root scope's handler, the screen container's intents | `CatchSitesTest` (the core's map empty) + `CatchGateTest` | a catch-all in the core turns a bug into a silently wrong answer |
| An adapter catches what its platform throws: typed where the platform documents it, else at a named `PlatformCalls.attempt` site that keeps cancellation | `CatchSitesTest` (named adapter sites, exact, shrink-only) | an undocumented platform throw becomes a value, never a crash; each catch-all states what it guards |
| No Kotlin throw escapes into ObjC; no ObjC `Boolean`/`NSError**` result is dropped | `ObjCBoundaryGateTest` (heuristic) | an exception unwinding into ObjC frames ends the process |
| A read that can be unknown returns a sealed result with an explicit *unreadable*; absence is never silent | **review** | "could not look" folded into "nothing" is how an unreadable membership once read as a leave |
| An `InvalidProgramState` ends the process, and its report is delivered on the next start | `CrashReporterContract` (`AFTER_A_PROCESS_DEATH`) | a broken guarantee that leaves no report is never repaired |

### Types and evidence

| law | gate | why |
|---|---|---|
| The domain is values and verdicts: no suspension, no state, no behaviour as a value, no world, no top-level function | `DomainPurity` | a verdict that reads the world cannot be unit-tested as a value |
| A business rule is a type: parse, don't validate (`EventId.parse`, `CaptureRange.of`); a fact only a check can mint is evidence with its own `@RequiresOptIn(ERROR)` minting marker | the compiler + `OptInPinsTest` | a value that exists obeys its rule; evidence cannot be forged past its one mint |
| No function-typed constructor parameter or property, no `fun interface`, no function type alias, anywhere in the core; in data no function-typed parameter either, but for the named block runners | `NoFunctionTypes`, `NoFunctionParameters` | behaviour handed in as a lambda is a seam nobody names or tests; an interface names it |
| No top-level function in the core but a process's composing function (`composeApp`, `composeExtension`, `startProcess`) | `NoTopLevelFunctions` | a function lives on the type it belongs to, so "where is it?" has one answer |
| A constructor never touches a port: no initializer or `init` block reads or calls a port-typed parameter, reads a `.value` through a parameter, or starts a flow `Eagerly` | `ConstructorsTouchNoPort` | a graph built eagerly opens nothing, so a locked background launch is never forced into a read |
| A photo's identity is one canonical `AssetId`, minted from the platform's id by one reversible encoding (`AssetIdText`) | construction + `AssetIdTest`, `AssetIdTextTest` | the core, both stores, the manifest and the backend carry it unchanged |
| A marker, ours or a delicate library one, is opted into only where pinned; no build script opts a module in | `OptInPinsTest` | a module-wide opt-in silences every pin in it |
| A format is written once, at the boundary | **review**; a missing column adapter is a compile error | two writers of one format drift |
| The capture-date bounds are compared in one place, `CaptureRange.holds` | `SelectionPolicyContainmentTest` | a second comparison is a second sharing policy |

### Data and cross-process

| law | gate | why |
|---|---|---|
| Data translates and never decides: every branch is a domain verdict's, as an exhaustive `when` used as an expression, and no form hides one (`docs/patterns.md`, "The rules, one by one") — in the queries too | `DataShape`, `QueryShape` | a decision in data is a decision no domain test sees |
| Storage by kind: event and membership state in the shared database (`ledger.db`); device-scoped values in `Preferences`; bytes in `Files`; secrets in `SecureStore`. A database that cannot be opened is unreadable, never "not joined" | **review**; `MembershipRepositoryTest`, `LegacyRecordsTest` | one consistency domain covers what must commit together |
| A store opens on first use and keeps only a successful open | `StoreOpenTest`, `OwnedDatabaseTest` | a locked launch's failure is retried at the next use |
| No raw statement: every write goes through the generated queries, so the change signal announces it | `StoreWritesAnnounceTest` | the screen follows the store's change signal, never a poll |
| What another process committed arrives through `Databases.inbound`; a process's own commits never come back to it | `DatabasesContract` | a missed notice costs freshness, never correctness |
| The download store has one writer, the app; the extension opens it read-only and pauses on an older schema | `ReceivedPhotosReaderTest`, `CycleVerdictsTest`, `PassGateTest` | one migrator per store |
| No transport adapter holds the upload rows; each kind of durable write has one owner, a guarded single transaction | `TransportLedgerGateTest` + **review** | two processes running the owner is fine; two owners is not |
| A shipped migration is never edited | `MigrationPinTest` | a phone that already ran it would never run the edit |
| Paths are area-relative; `Files` answers `NotFound` only for a definite absence | `FilesContract` (`DENIED_IS_NEVER_NOT_FOUND`) | an unreadable file read as absent was a false leave |
| A query only reads | `QueryReadOnlyTest` | the screen following state must not change it |
| Authority lives behind ports, adapters included: after a process death every fact comes back from a store or the external system | **review** | a fact held only in memory is lost with the process |

### Logging and secrets

| law | gate | why |
|---|---|---|
| Every line goes through `Log`: a literal event, its varying values as fields, its trigger from the coroutine context — or, unlabelled, from the thread's `ThreadLabel` | `EventNameLiteralTest` + the build (no logging library but `Log` resolves) | a line reads, and a failure report groups, by what happened; free text with no fields would do neither |
| Every line reaches each process sink once and the crash channel once; the crash channel carries everything but an event key | `SinkLinesTest`, `CrashChannelTest` + the secret types | an event key in a crash report hands the event's photos to whoever reads it |
| A secret is its own type, rendered only where it is meant to leave | the secret types (`docs/patterns.md`, "Secret types and rendering") | a `String` secret is logged by the first `toString` |

### Composition and shells

| law | gate | why |
|---|---|---|
| **The composition layer is wiring only:** a root hands its composition ports and nothing else; named graph classes hold only `val`s built by constructor calls — no branch, no `lazy`, no lambda, no member function — and each process has one straight-line composing function whose first act is `startProcess` | `CompositionIsWiringTest`, `ExtensionSafetyTest`, `PortBundleTest`, the `composition` tier | the graph is not unit-tested; it can only be trusted if it cannot decide. In a lazy graph a root's touch would change what a launch builds |
| The upload's layers are one graph both processes build (`UploadGraph`); the app-only pieces (`@AppProcessOnly`) cannot be built from what the extension links | `ExtensionSafetyTest`, `OptInPinsTest` | the extension's linkage is a platform limit, held by types |
| Shells (`:app:ios`, `:app:ios:extension`, `:app:android`, `:app:jvm`, rig-contributed shell source) hold zero decisions | `detektAppShell` + `KotlinShellGuardTest` | a root has no test source set, so a decision in it is untested |
| Swift is a transcriber: decision keywords only at pinned occurrences | `SwiftShellGuardTest` | Swift cannot be tested from Linux |
| The build's adapter set is chosen at build time, by compilation: no flag is read, no inert stub ships, no shipped binary links a mock | the build scripts + `MockContainmentTest` | a remote-control affordance present in every binary is inert only by how it is started |
| A tap crosses as a `UiIntent`, decided by one exhaustive intent table | `HostStatusActionsTest` + the compiler | the table clicked is the table that ships |
| `:ui:screens` takes no `suspend` parameter; a function-typed `var` or a defaulted function parameter appears nowhere outside the core | `ScreensTakeNoSuspendSeamTest`, `LambdaSeamShapeTest` | the adapters, roots and screens are outside the core rules' scan |
| Identity, attestation, the walk memo and the making of an event album belong to the app's process | `@AppProcessOnly` + `OptInPinsTest` | the extension would mint a second identity or album |
| A fact about the build or the device is read from `BuildInfo`, never handed to a composition | `PortBundleTest`, `BuildInfoContract` | a value handed in is a decision the root took |

### The UI

| law | gate | why |
|---|---|---|
| What the screen shows is the reduced state's; a screen holds only how it draws | `ScreenStateContainmentTest` | a host could otherwise omit something the screen shows, and nothing would fail |
| No word a person reads is a string literal | `HardCodedUiText`, `HardCodedSystemText` | a literal is never translated |

### Naming

| law | gate | why |
|---|---|---|
| An answer's name says its kind: `XResult` (a port's operation), `XRead` (a read that can be unreadable), `XWrite` (a store's write), `XReply` (the backend's), `XOutcome` (what a use case did, or a port's write), `XVerdict` (a domain decision), `XAnswer` (what a member's request is told), `XQuery` / `XLookup` (what the screen follows / asks) | **review** | the suffix tells a reader which layer made it and whether it can be unknown |
| An entry point is named for its trigger (`OnSilentPush`); a port for its need, an adapter for its technology | **review** | the trigger names read as the app's behaviour; the need names keep technology out of the core |
| A boolean that stands for a choice is an enum | **review** | `true` at a call site says nothing |

### Platform, runtime identity and containment

| law | gate | why |
|---|---|---|
| All Keychain API use lives in `:adapter:ios:ext-safe` | `KeychainContainmentTest` | one place pins the accessibility class |
| Neither entitlements file raises `default-data-protection` to `NSFileProtectionComplete` | `DataProtectionEntitlementTest` | it would make every App-Group file unreadable while locked |
| Extension-linked Kotlin references only allowlisted `platform.*` frameworks | `ExtensionSafetyTest` | the extension's linkage is a platform limit |
| Runtime-identity literals appear exactly once, with pinned non-Kotlin copies agreeing | `RuntimeIdentityTest` | the installed base holds them |
| Apple enums decoded with a fallback arm are pinned to the platform klib's declared set | `PlatformVocabularyPinTest` | a Kotlin bump can move the vocabulary |
| The device actuals name the background session and the PhotoKit job APIs, the simulator actuals neither | `TransferSessionBindingTest`, `UploadJobSubsystemBindingTest` | PhotoKit job creation traps on a simulator |
| The event-link domain is generated from one resolved deployment everywhere; both delivery paths stay | `EventLinkDomainTest`, `EventLinkDeliveryTest` | a hand-written host drifts |
| A build-time-only module is contained by compilation; production declares no `SNAPSYNC_*` literal; the control channel binds loopback only | the build scripts, `RunbookSkillsTest`, `ControlChannelLoopbackTest` | test control must be absent from a shipped binary, not merely inert |
| Client and backend event-name caps agree | `EventNameLimitTest` | two copies of a rule drift |
| Every runbook skill `AGENTS.md` points at exists | `RunbookSkillsTest` | a pointer that reaches nothing is followed without the skill |
| Retired dead weight stays dead | `DeletionLedgerTest` | bringing one back means deleting its row, with the argument |
| The app is a portrait app that follows the system appearance | `PortraitAndAppearanceTest` | the system acts on these declarations before any of our code runs |
| A shipped build creates plain events until encrypted creation is enabled | `ShippedNewEventsTest` | an old app cannot open an encrypted event's invite |
| Whether a request carries a token is its type, generated from `api/openapi.yaml` | the compiler (`GatedRequest`, `OpenRequest`) | a hand-kept copy of the api's list drifts |

### The gates themselves

| law | gate | why |
|---|---|---|
| A gate reads only what its task declares as input | `SourceScan`, `SourceScanTest` | otherwise it stays up to date while its subject changes |
| Every pointer into `docs/` resolves; every name in docs and comments exists | `DocPointersTest`, `NamesExistTest` | a reader who follows a dead name learns something false |
| Every core module has no uncovered line | `coverageZero` | an untested line in the core is a rule nobody checks |
| Every lever a mock offers is a typed service | `LeverFacesTest` | otherwise no test can enter that state |
| A string template reads a member only in braces | `TemplateMemberTest` | without them it prints the object, then the member's name as text |

### Tests verify requirements

The specs (`openspec/specs/`) say what a user observes; the code is laid out by its own laws, not by the specs' cut.
They are linked in one direction only: a test that verifies a requirement says so with
`@Verifies(spec = "…", requirement = "…"[, scenario = "…"])` (`:test:verifies`), keyed on the spec's directory and the
requirement's title. What an adapter or the platform decides is claimed by a named test beside the adapter (a device
test, a contract binding's own test, or a journey) — never by a whole-contract run, which proves every clause at once,
and never by a mock's binding, which proves only the mock. The Deno suites (`api/test`, `site/scripts/*.test.ts`)
write the same annotation as a one-line comment directly above a `Deno.test`,
`// @Verifies(spec = "…", requirement = "…", scenario = "…")`, and claim what the api or a web page decides. A suite
claims a scenario only where its own code decides the outcome; a scenario split between the api and the app carries
one claim per deciding place, each saying in a line which part it proves. Scenarios left unclaimed on purpose (a
platform's or a store's outcome, an accepted "may" gap, a release obligation) are listed with a reason in
`AcceptedUnclaimed` (`:test:architecture`) — never in `openspec/`, and never work still to do.
`./gradlew :test:architecture:verifiesReport` lists which requirements and scenarios a test claims and which none
does, leaving the list out (`build/reports/verifies.md`, non-gating, never committed).

| law | gate | why |
|---|---|---|
| Every `@Verifies` names a spec, requirement and scenario that exist | `VerifiesGateTest` | a renamed requirement fails the build and names the tests that claimed it |
| Every `AcceptedUnclaimed` entry names an unclaimed scenario that exists, with a reason | `AcceptedUnclaimedTest` | an accepted gap is a decision, not a forgotten test |
| Production code cites no spec | `NoSpecCitationTest` (heuristic) | the link runs from tests to specs only |

### Disciplines with no gate

- **Necessity claims carry forcing proofs.** "The platform forces X" cites an API contract, a vendor
  doc, or a device measurement, never the current code, and names the trigger that would dissolve it.
  A gate that pins an exception carries the proof in its failure message.
- **A capability claim is settled by a compile, not a symbol table.** A klib records what ships, not
  what is callable: an `internal` declaration is in it too. To learn what an Apple API
  *declares* (enum sets, nullability), read the klib (`adapter/ios/AGENTS.md`, "Reading the Apple SDK from Linux").
  What the *device* does needs a measurement.
- **Expiry of the lane reasoning.** The three-lane argument is iOS-shaped (two processes). A platform
  whose background work runs in-process (Android) re-derives it rather than inheriting it.

## How a gate is written

- **It fails closed on novelty.** A gate derives its scope from the repository at test time (directory
  listings, package patterns, "everything not allowlisted", the extension's dependency closure). It
  never scans a hand-maintained inclusion list. New code is in scope with zero gate edits.
- **It is never vacuous.** Every source-scanning gate asserts that it scanned something, per derived
  group. A renamed directory fails the gate. It does not pass forever and does not report "pending".
- **Pins are not scope lists.** A gate may pin an **expected value** (the identity inventory, Apple's
  enum sets, the `@Suppress` inventory, the seam inventory). Each pin states why its value is fixed and
  what would change it. Exact-both-ways pins shrink with the code.
- **Text gates match references, not imports.** Fully-qualified references import nothing. Where a
  gate reads comments as code, prose must describe a forbidden shape rather than quote it.
- **Heuristic gates say so in their source**, together with what they cannot see.
- **Dead-edge analysis** (`buildHealth`, dependency-analysis plugin) runs warn-only for jvm/common
  edges. iOS-only edges have no upstream support.
