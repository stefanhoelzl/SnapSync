# Ports under contract

What a port promises as executable clauses, and how every implementation is proven against them. What each port is, is
`docs/ports.md`.

## Ports and contracts

A port's obligations are stated once, as executable **clauses**, and run against every implementation:
the mock and each real adapter. A double therefore cannot quietly answer differently from the
system it stands in for. The contract code **is** the specification of a port's clauses, and no
`openspec/` spec restates them.

- **Contract** = a hand-written list of clause values in `:test:contracts` `commonMain` (id, required state, the
  port-grid cells it covers, body with `kotlin.test` assertions). Nothing records or generates an expectation.
- **Binding** = one implementation × one `Host` (`JVM`, `IOS_SIM_KEXE`, `IOS_SIM_APP`,
  `IOS_DEVICE_APP`, `IOS_DEVICE_PHOTOKIT_EXT`, `ANDROID_EMU`) × one kind (`Fake`, `Live`, `Replay`), declaring **as a
  literal** the states it reaches. It enters a state at construction or answers `Unreachable`. Bindings live beside
  their implementations.
- **Outcomes** are `Passed`, `Failed`, `NotRunHere`, `Diverged` (replay met an unrecorded OS call) and
  `NotWithin` (a real-clock bounded wait expired). `Failed`, `Diverged` and `NotWithin` fail the run on
  every binding kind.
- **Every clause runs against something real** on some host: a `Live` binding CI runs, or a committed
  device recording. `ContractCoverageTest` enforces this.
- **Every clause declares the port-grid cells it covers** (`covers = cells { … }`, typed references), and
  every declared cell is one the grid derives from `:core:ports`. `ClauseCoversTest` enforces this
  ("Every clause declares the cells it covers").
- **Every grid cell is covered**: declared outright by a clause that runs against something real, with no list
  of exceptions. `ClauseCoversTest` enforces this too, so new port surface without a clause fails the build
  ("Every cell is covered").
- **Every adapter is covered**: every production class implementing a grid port has a real binding that names it,
  and every cell it owes is proven by one, or claimed in a `@NeverAnswers` the compiled code is checked to support.
  The mocks and the simulator substitutes answer what the real adapters they stand in for are proven to answer.
  `AdapterCoverageTest` enforces this, reading the compiled code of every target ("Every adapter
  is covered").
- **A declared cell must occur.** Each binding wraps its implementation in the port's recording proxy, and
  the runner fails a clause whose declared cell never occurred during its body, on every host it runs.
  `ProxyCompletenessTest` holds every proxy to the grid ("A declared cell must occur").
- Hosts CI cannot reach are **recorded at the OS boundary** on a device (through the rig, under
  `-Psnapsync.rig=true`) into `test/contracts/recordings/<Contract>@<HOST>[.<GRANT>|.<PRECONDITION>].rec`, and
  **replayed** against the current adapter on every build. An adapter recorded this way routes its OS
  calls through an `internal` seam (`KeychainApi`, `AppAttestApi`, `BackgroundTaskApi`, ...).

- **An entry port's contract states what its adapter delivers, never what a delivery runs.** `LifecycleContract`,
  `LinksContract`, `PushNotificationsContract` and `ExtensionHostContract` hold each adapter to handing the platform's
  deliveries to the handlers registered on it — raw, once, in order, through the inbound kind each is typed by, a
  completion with the message it came with — driven through the adapter's own platform entries (the calls the OS's
  callbacks make). What an entry point promises — which work runs, when a completion is answered, which deliveries
  assemble the host — is the composition's, pinned by rig tests over the JVM root (`EntryIntegrationTest`,
  `OsCompletionIntegrationTest`) and `ExtensionEntryTest`.

Measured platform facts belong in clauses (so a fact that stops being true fails a test) or, where no
host can exercise them, in the adapter's KDoc with their evidence. The full mechanism, the host matrix
and the runners are in "Port contracts". Decision record:
`changes/archive/2026-09-22-establish-port-contracts`.

## Port contracts

A **port contract** states what every implementation of a port must do, as executable clauses. The same
clauses run against the mock and against each real adapter, so a double cannot quietly behave
differently from the system it stands in for. **The contract code is the specification of the port.** No
doc or spec restates its clauses. This section covers the testing mechanics. Which ports are contracted,
and why that matters for architecture, is above, in "Ports and contracts".

**Only ports have contracts, and a contract's subject IS the port.** A service built over a port is never a
subject, even when the service is all a caller ever sees of the port: its rules are tested over the mocks
(`docs/testing.md`, "Mocks"), which are bound to the same contracts as the real adapters, so the mocks' fidelity is held
where the adapters' is. What an entry port's handler RUNS is the composition's, pinned by rig tests over the JVM root
(`docs/testing.md`, "Integration tests and journeys"); an entry port's contract holds only its adapter's delivery to the
handlers, driven through the adapter's own platform entries. A format a port's answers are framed into is not a port:
the encrypted file format is held to shared reference vectors instead (below, `Crypto`).

**Every statement runs on every SQLite.** The services' SQL is tested over the `Databases` mock, which is real
SQLite — but the JVM's, and the mock suites run on the JVM only. What each platform's own SQLite makes of the
production schemas is `DatabasesContract`'s schema clauses (`SchemaClauses.kt`): for `ledger.db` and
`downloads.db`, every statement SQLDelight generates runs through the port (each read as it is, each write in a
rolled-back transaction with the reads inside it), and a database created at its first shipped version migrates to
the shape a fresh one has and then runs them all again. They assert that a statement RUNS, never what it answers —
that is the services'. The statement list is generated from SQLDelight's own output (`generateSchemaStatements`,
`SchemaStatementsTask` in `build-logic`) with a fixture per argument type, so a query added to a `.sq` file is run
with nothing to remember, and a type with no fixture fails the build naming it.

Decision record: `changes/archive/2026-09-22-establish-port-contracts`. Later extensions are listed at the
end of this section.

### Clauses, states, bindings

- A **contract** is a hand-written list of clause values in `:test:contracts` `commonMain`. Each clause
  has a stable id, the **state** it needs, and a body that asserts with plain `kotlin.test`. Nothing ever
  generates or rewrites a clause from observed behaviour. A person decides.
- Each contract has its own **state vocabulary** beside it. Production code never gains it.
- A **binding** pairs one implementation with one **host** and has a kind: `Fake`, `Live` or `Replay`.
  It declares, **as a literal**, the states it can reach. `create(state, clauseId, log)` returns a fresh
  implementation already in that state, or `Unreachable(reason)`. Each clause gets a fresh instance. The
  runner checks the declaration: a declared state answered `Unreachable`, or an undeclared one answered, is
  `Failed`. Its first act is to wrap the implementation in the port's **recording proxy** over `log`, and
  it builds everything else over the proxy ("A declared cell must occur").
- Where an outcome cannot be read through the port itself, the clause also gets an **observation
  handle**. Examples: a port method that returns nothing, a refusal that reaches the app only through
  the HTTP interceptor, or what a reporter transmitted to an endpoint. The handle reads **outcomes**
  (state reached, objects landed), never which collaborator was called.
- A scenario that needs the implementation to change state mid-run is not a clause. It is an ordinary
  fake-backed test of the project's own logic.
- Clauses that share a system that cannot be reset (the simulator's photo library) are isolated by
  **addresses derived from the clause id** (capture-date windows, titles, fixture routes). They never
  delete what they seed.

Where bindings live: beside their implementations.
- Fakes: `:adapter:generic:mock` `commonTest` — the backend mock's HTTP face (`BackendContractBindingTest`), the
  in-memory `DeviceIntegrity`, and the upload-job queue and download session mocks (`TransferContractBindingsTest`)
  among them.
- The backend is ONE contract (`BackendContract`, split into part files by area for size; `docs/backend.md`,
  "The backend boundary"), whose subject is the production gateway (`BackendClient` over `BackendGateway`), held by
  two bindings: over `KtorHttpTransport` to the real `api/` (`Live`, the coverage) and over the backend mock's HTTP
  face (`Fake`). Its clauses state each operation's OUTCOMES as `api/openapi.yaml` names them — `Full`,
  `EventNotFound`, `AppTooOld` — and its cells are those outcomes (`Backend.<operationId> → <Outcome>`, one
  `Backend.* → <Outcome>` for an outcome several operations share), which the port grid derives from the generated
  replies; what an outcome MEANS is decided above the gateway, and tested with what decides it (`:test:data`). A
  binding enters states through the backend's public surface, `EdgeSetup` over HTTP — the real `api/`'s and the mock's
  alike — each step carrying the token of the device it acts for, minted as a device mints one (`DeviceTokens`: a
  challenge, a proof, the mint) with the binding's keys: a software Android key the local `api/` accepts
  (`SoftwareKeyAttestation`), the mock's in-memory proofs (`InMemoryKeyAttestation`). Neither backend serves a gated
  request without a token (`A_GATED_ROUTE_REFUSES_A_REQUEST_WITHOUT_A_TOKEN`). The `HttpTransport` port beneath it has
  its own contract, held per engine (CIO and OkHttp on the JVM, OkHttp on `ANDROID_EMU`).
- The live backend: `:adapter:generic:app` `jvmTest` — so every `build` runs it, not only CI's simulator job.
- The iOS `Databases`, `Files` and `Preferences` adapters on Kotlin/Native: `:adapter:ios:ext-safe` tests.
- The Android `Files`, `Databases`, `Preferences` and `SecureStore` adapters on ART: `:adapter:android`'s device tests
  (`src/androidDeviceTest`), on `ANDROID_EMU` — the only place the production schemas meet Android's SQLite.
  The Android module has no `commonTest` — every binding there needs the platform — so the convention plugin declares
  the device test for a module with `src/androidDeviceTest` too.
- `DeviceIntegrity` on Android: its clauses but the vendor's run live on `ANDROID_EMU` (a key is made, attested, named
  and signs; an unknown or unusable one refuses, and so does a process without the Keystore's provider) — which proves
  the adapter, never the hardware. The same test RECORDS a proof the api replays through its real routes
  (`api/test/android-emulator-proof.test.ts`), which is what checks that the bytes the adapter produces are the bytes
  the verifier reads. A real phone's chain first meets the production verifier in the closed test; until then Google's
  recorded device chains stand in (`api/test/android-attest.test.ts`).
- Receiving on Android: the `Download` contract runs live on `ANDROID_EMU` over DownloadManager against the transfer
  fixture (`AndroidDownloadContractTest`, which also shows a transfer finished while no broadcast arrived is delivered
  by the next start), and the `GalleryImport` contract over the MediaStore import (`AndroidImportContractTest`, which
  also pins what no shared clause states: fixtures carrying an iPhone's metadata — a HEIC with an offset, an HEVC MOV —
  and an Android MP4 land once in `DCIM/Camera` at their capture time; a JPEG with no date of its own gets the capture
  time as its modification time, since MediaProvider ignores an app's `DATE_TAKEN`; a Live Photo arrives as ONE JPEG
  motion photo — a HEIC still re-encoded with its date, offset, location and camera carried over and its rotation
  applied, a JPEG still kept byte for byte, both XMP tag sets, the MOV appended unchanged — or, when that cannot be
  built, as its still, once; a killed import's pending item reads absent and is cleaned; the fixtures live in
  `src/androidDeviceTest/resources/import/`; an import into an event album lands only in its folder, and a killed one
  there is cleaned too). The motion photo is asserted on its bytes: whether Google Photos PLAYS it is measured on a
  phone: a test cannot read what another app plays. The byte formats themselves are `:adapter:generic:motionphoto`'s,
  tested on the JVM. Whether a gallery app sorts by those dates, and whether a MOV plays, is the closed test's.
- The event album on Android: the `FolderAlbum` contract runs live on `ANDROID_EMU` (`AndroidGalleryContractTest`) and
  over the library mock playing an Android library: two albums of one title are two folders; an empty album folder
  does not resolve until a photo lands; a moved photo keeps its `_ID` (measured at API 30 and 36 before it was pinned)
  and stays in the default gallery's reads, like any folder's photo; an import into an album lands there. The one
  clause it cannot reach on the emulator is a camera photo **another** app owns being left in place (every photo the
  test seeds is its own): the core never hands one over (`AlbumUseCasesTest`), and the closed test observes the
  platform's refusal.
- The lesser photo grants on Android: a device-test APK is installed with every runtime permission it declares granted,
  and revoking one ends the process, so each grant is an APK of its own — `:adapter:android`'s holds the full grant,
  `:test:partial-grant`'s declares only `READ_MEDIA_VISUAL_USER_SELECTED` (the `Gallery` and `PhotoAccess` contracts'
  partial-grant clauses: the selection read, its observer's baseline), and `:test:no-grant`'s declares none (never
  asked; refused — the adapter's own record that it asked).
- `PlatformDeviceId`: its contract runs live on `ANDROID_EMU` over `ANDROID_ID` (an offered id is stable and
  canonical), and on the JVM over `NoPlatformDeviceId` (no id is `null`). "The same after a reinstall" is the property
  the id is chosen for and no process can test on itself; it is checked by hand on the emulator.
- `DateFormatting`: live on `JVM`, `IOS_SIM_KEXE` and `ANDROID_EMU` over each platform's real adapter — a skeleton's
  order, names and hour cycle in a pinned locale, a bare language, and the device's own. A space in an answer compares
  as a plain one (CLDR's no-break and narrow no-break spaces before `PM` differ by platform version). Its grid is two
  cells, `formats → returns` and the `DateFormats` handle's `format → returns`, recorded through the handle's proxy.
  The `:ui:components` tests render through the real JVM adapter, so a label is asserted as a locale writes it; the
  `:ui:screens` tests through it too (an `expect` whose one real `actual` is the JVM's: that suite runs on the JVM
  only).
- `Crypto`: live on `JVM`, `IOS_SIM_KEXE` and `ANDROID_EMU` — published known-answer vectors only (RFC 4231 HMAC, the
  GCM specification's AES-256 test cases), so every platform computes what the others do. The encrypted file format
  framed over it is not a contract: both its halves are held to `test/vectors/encrypted-file.json` (the Kotlin one by
  `EncryptedFileFormatTest` over the real JVM adapters, the TypeScript one by `api/test/encrypted-file.test.ts`), and
  on the JVM to Google Tink itself, which opens what `FileCipher` writes and the reverse; every read and write its
  files refuse is the cipher's own suite's (`FileCipherTest`, `:test:data`). The mock module's `fakeCrypto()` is not
  cryptography and is bound to nothing.
- `NetworkMonitor`: live on `ANDROID_EMU` in all four states — online, restricted (the emulator's Wi-Fi marked metered
  through `cmd netpolicy`), airplane mode (offline), and the package denied by the `OEM_DENY_3` firewall chain
  (blocked), each entered by the binding through the platform's shell; live on `IOS_SIM_APP` online; recorded on the
  SE2 online, in Low Data Mode (restricted) and in airplane mode, once each (`.ONLINE.rec`, `.RESTRICTED.rec`,
  `.OFFLINE.rec`).
- `DeviceConditions` (what a bug report says about power saving, the battery, the thermal state and the background
  allowance, capability `privacy-security`): live on `ANDROID_EMU` as an Android device and on `IOS_SIM_APP` as an
  iPhone, each clause holding a platform to its own facts and to answering the other's unsupported. The upload
  extension's `IosProcessConditions` runs live on `IOS_SIM_KEXE` as an iPhone process without UIKit: Low Power Mode and
  the thermal state known, everything UIKit answers unsupported. The simulator has
  no battery, so its battery reads failed — the contract holds the battery only to its range. That `IosDeviceConditions`
  leaves `UIDevice`'s battery monitoring as it found it is unobservable through the port and is stated on the adapter;
  how a report renders each fact, and a read that stalls, run on the JVM (`AssembleBugReportTest`).
- A transfer held to unrestricted networks (capability `mobile-data`): `TransferSession`'s and `Download`'s
  `A_TRANSFER_HELD_TO_UNRESTRICTED_NETWORKS_WAITS_FOR_ONE` run live on `ANDROID_EMU` (metered Wi-Fi, via the shared
  `MeteredWifi` entry) and over the transfer mocks; `AndroidWorkContractTest` pins that an unrestricted wake waits out a
  metered network. iOS has no host for them — the simulator shares its Mac's network, and the device's transfer
  recordings go to the rig's loopback receiver, which no network restriction touches — so the iOS request flags are
  pinned by `UploadUrlRequestTest` and what iOS does with them is the measurement recorded in
  `changes/archive/2026-10-04-mobile-data-for-photos/design.md` (SE2: Low Data Mode and a hotspot; XS: cellular).
  iOS's blocked path (the per-app Cellular switch) has no host — no phone the project drives has a SIM — so its
  mapping is pinned by `IosNetworkMonitorTest` and documented, unmeasured, on `IosNetworkMonitor`.
- The install referrer on Android (the invite a Play install carried, capability `invite-link`): which referrers are an
  invite is pure and runs on the JVM (`LinkReadingTest`); the once-per-install bookkeeping runs on `ANDROID_EMU` over
  a scripted Play answer behind the reader's internal `ReferrerSource` seam and the real `SharedPreferences`
  (`AndroidInstallReferrerTest`). The reader is a part of the Links adapter, which asks it once per process, as the
  first screen is created; that the referrer arrives is the Links contract's (`AndroidLinksContractTest`). What the
  real Play client answers on a Play-installed build is reachable only once the listing is public (production launch),
  and is checked then by hand.
- The legacy copy's and the stores' suites — their rules, their migrations (each entered at its version through the
  `Databases` port, so the service's own open runs the chain) and their answers to every port failure:
  `:test:data` (`data/legacy/`), over the storage mocks, which `DatabasesMockContractBindingTest` and
  `StorageMockContractBindingsTest` hold to the platform adapters' clauses. The upload rows — their reads, the walk's
  record and the guarded transitions — are the data layer's, over the real `ledger.db` schema in `:test:data`
  (`OwnUploadRowsTest`, `RowsResetAndProgressTest`), and the use cases over them `UploadUseCasesTest`'s.
- Keychain and App-Group stores: `:adapter:ios:ext-safe` tests.
- Simulator-app PhotoKit and URLSession: `:adapter:ios:app-only` `src/rig`.

### Outcomes

Every clause ends in exactly one outcome:

| outcome | meaning | fails the run? |
|---|---|---|
| `Passed` | | no |
| `Failed(msg)` | implementation (or recorded answer) violates the clause | **yes** |
| `NotRunHere(reason)` | binding cannot reach the clause's state; the body never ran | no, but see coverage |
| `Diverged(msg)` | on replay, the adapter made an OS call the recording lacks | **yes**, so re-record |
| `NotWithin(T)` | a bounded wait on an OS callback expired | **yes**, on every binding kind |

Whether a clause runs is decided **before** its body runs. A body cannot skip itself, so an unexercised
clause cannot report `Passed`. On CI there is one test per (contract, binding). It runs every clause and
fails once with the full outcome table. A wait on an OS callback is bounded on the **real** clock, because
the test scheduler's virtual clock would expire the wait before a main-queue callback could arrive
(`changes/archive/2026-09-23-notwithin-fails-run`).

### Coverage: every clause runs against something real

`ContractCoverageTest` fails the build for a clause that no real implementation reaches. "Real" means one
of these:
- a `Live` binding on a host CI runs that declares the clause's state, or
- a `Replay` binding whose recording holds a block for the clause.

A host that some `Replay` binding names counts **only through its recording**. So a device-only clause
fails the build until someone records it, and declaring a state unreachable cannot hide a failing clause.
If no host can exercise a platform fact, it belongs in the adapter's KDoc with its evidence, not in a
clause.

A clause must be able to FAIL: a do-nothing implementation of the port has to break it. A clause a stub
would satisfy states nothing about the real system.

Where a port's own surface cannot enter a clause's state, an external OS stimulus may drive it —
`simctl openurl/push/launch/terminate`, a `BGTask` simulation the rig triggers, an XCUITest host.

A real adapter still counts as real when its location or configuration is injected: a temp directory
instead of the App-Group container, a loopback reporting endpoint instead of the baked DSN, or the
simulator's default `URLSession` instead of the device's background session. **The one lookup it bypasses
is not covered.** A clause about that lookup being *unavailable* is entered through the production default,
so the host's own answer drives it. An injecting constructor is `internal` to the adapter's module.

Where production reaches a port only through a composition that owns part of the port's contract, the
Live binding binds **that composition**. An example is a grant-aware wrapper that answers "not readable"
where the bare adapter would answer "empty". An adapter bound bare must pass the whole contract itself.

### The port grid

`ContractCoverageTest` asks whether each clause reaches something real. `PortGridTest` asks the reverse
question: what could an adapter answer at all? It reads `:core:ports` by reflection and lists every
**cell** an adapter can produce:
- `Port.member → Variant`: a member crossed with each variant of its return type. A sealed type gives one
  cell per leaf subtype (only the outer type of a generic), an enum one per entry, `Boolean` a `true` and
  a `false`, a `Flow<T>` the variants of `T`, and any other type a single `returns`. A nullable type adds
  `null`.
- `Port.handlers.field(Arg, …)`: a delivery an event port's adapter makes, crossed with the variants of
  every argument it passes — a `Background` or `Granted` delivery's `Completion` among them.
- `Port.member.param(…)`: the same, for a callback handed to a member.
- `Port.Handle.member → Variant`: a handle (`Completion`, the `Running` a `Granted` delivery answers or
  `BackgroundTime.begin` is handed, …) counted under each port that hands it out or is handed it.

A throw is never a cell: a port answers every expected failure as a value in its signature
(`docs/architecture.md`, "Ports"), and the test **fails** on a
port member that declares `@Throws` — the one assertion it makes beyond its own scan. A member with a
default body in the interface is not the adapter's answer, so it gets no cell. The test writes
`build/reports/port-grid/port-grid.txt`. It also writes an estimate that marks a cell with `~` where a
port contract's source mentions the member and the variant. That is a mention, not a clause asserting the
cell. Otherwise a **report**: it fails nothing but its own scan and a declared throw.

### Every clause declares the cells it covers

Each clause names the grid cells it checks, by typed reference, in a required `covers`:

```kotlin
clause(
    "INACCESSIBLE_READ_IS_UNAVAILABLE",
    SecureStoreState.INACCESSIBLE,
    covers = cells { on<SecureStore>().answers(SecureStore::read).with(SecureStoreRead.Unavailable::class) },
) { store -> … }
```

The forms are `answers(member).with(LeafClass::class | ENUM_ENTRY | true | null)`, `.withGenericLeaf(…)`
(a leaf of a generic sealed type such as `FileResult.Ok`, which the compiler cannot check), `.returns()`,
`backend(Routes.<Op>.ID, Outcome::class)` for one of the backend's outcomes,
`emits(flowMember)` for a `Flow`, `calls(XHandlers::field, args…)` for an event port's
handler, `callsBack(member, "param", args…)` for a callback handed to a member, and `handle<H>()` for a
handle's members. The port is a reified `on<P>()` because a Kotlin/Native member reference carries only its
name. The variant is fixed against the member's return type in two steps, so a wrong leaf, enum or `null`
fails the compile; handler arguments and the member's owning port are not type-checked.

A clause claims a cell only where its body **checks** that answer: it asserts it, or asserts an effect
only that answer produces (one pending wake after a `schedule`). A call made for setup whose answer the
clause never checks is not a claim. A clause that accepts either of two answers (a grant that reads
`NOT_DETERMINED` or `DENIED`, a `start` that may or may not begin) declares them as a **one-of group**:
`oneOf { on<P>()…; on<P>()… }`. One run sees one of them, so a cell claimed only inside groups is a
**weak claim** and does not count as covered.

The declarations render through `:test:contracts`' common code (`Covers.kt`), the same on every host.
`ClauseCoversTest` loads every contract as a value (`ContractCatalog`, by reflection over the contracts'
JVM classes) and holds the declarations to the grid. It **fails** on a clause with no cell and on a
declared cell the grid does not hold. It **reports** the unclaimed cells, the cells claimed only by
clauses no real implementation runs, and the cells claimed only weakly, in
`build/reports/port-grid/clause-covers.txt`.

### A declared cell must occur

A declaration is checked on every host a clause runs, `Fake` included: a clause's state is fixed, so its
answers do not depend on the host, and one check keeps the mock and the adapter honest to the same claim.

- The runner makes one `CallLog` per clause and passes it to `create`. The binding wraps its
  implementation in the port's **recording proxy** (`adapter.recorded(log)`, `:test:contracts`
  `proxy/`) before anything else, and builds the subject over the proxy only — the `EdgeSubject`, the
  `SeededLibrary`, each `Download` a factory opens.
- A proxy forwards every call unchanged and records the cell it saw as the grid's own text, rendered by the same
  `Covers.kt` the declarations use: the instance's class is the class the declaration names, on the JVM and
  Kotlin/Native alike. It wraps what it hands on, too: the handlers passed to `inbound` (logged as
  `Port.handlers.field(…)`, one wrapper per inbound kind), the callbacks handed to a member, and the handles a member
  returns, takes or a handler receives (`Completion`, `Running`, `BackgroundTimeHold`, `LibraryChangeToken`), each
  under the port that hands it out. A throw is never recorded — no port declares one — and passes unchanged.
- Only the clause's **window** counts: from just before its body to the end of the binding's `dispose`.
  What `create` does to enter the state (seeding writes, `inbound`) satisfies no claim; a handler the
  adapter calls late, during the body or the disposal, does. A call after the window is dropped. So a
  binding's own cleanup in `dispose` goes through the bare implementation: a cleanup `delete` through the
  proxy would satisfy a clause that claims a delete its body never made.
- After a body that passed, a declared cell that never occurred is `Failed("declared <cell> never
  occurred")`, and a one-of group none of whose cells occurred is `Failed("none of … occurred")`. A cell
  that occurred undeclared is ignored.

`ProxyCompletenessTest` (`:test:architecture`) holds every proxy to the grid: each grid port has one;
it drives **every** cell of the grid through it, over a reflective double that answers the cell's
variant or calls its handler, callback or handle, and requires exactly that cell to be recorded. A proxy for a
port no contract binds yet is held to the grid all the same. `ProxyRenderingTest` runs the rendering on
the JVM; on the iOS simulator every binding in an iOS adapter module's `iosTest` renders through the same
common code, and a declared cell rendered differently from the one recorded fails its clause there.

### Every cell is covered

A cell is **covered** when a clause that runs against a real implementation on some host
(`ContractCoverageTest`'s reading) declares it. A claim by a clause only a mock answers does not count,
and neither does a claim inside a one-of group. `ClauseCoversTest` fails on any grid cell that is not
covered. There is no list of exceptions, no annotation and no opt-out: new port surface (a member, a
variant, a handler) needs its clause in the same change, or the port changes so the cell does not exist.
`ClauseCoversTest` also fails on any file beside the contracts module's build file, sources and
recordings, and `DeletionLedgerTest` fails on a list of open cells.

The one reading of "covered" is `ContractCoverage.coveredCells`, so a rule that counts a claim for less
changes that function only. A renamed port member moves its cells, so it fails twice: its old cells are
declared by clauses but no longer in the grid, and its new cells are uncovered.

### Every adapter is covered

A cell covered by one adapter says nothing about a port's other adapters. `AdapterCoverageTest`
(`:test:architecture`) holds every **adapter** to its own cells. It reads the compiled code of every target (JVM
and Android bytecode through ASM, the iOS klibs through `klib dump-ir`), so its facts are the compiler's, not a
reading of source text.

- **The adapters are derived.** An adapter is every production class, in any module, that implements a grid port. Rig
  code, `:test:*` modules and the mocks are not adapters (the mocks are held below).
- **Each binding names the class it proves:** `override val adapter = IosFiles::class`. The runner checks it at
  run time. Each recording proxy notes the class it wraps (`CallLog.wraps`), and a clause whose binding wrapped
  anything else fails. A wrapper the binding needs (a composition, a decorator) makes the wrapper the adapter.
- **What an adapter owes** is each grid cell of each port it implements. A cell is owed by, and credited to, the
  class whose code answers it: an inherited member is the superclass's, and a delegated one is the delegate's.
- **A cell is covered for an adapter** when a real binding of that adapter (`ContractCoverage`'s reading:
  `Live` on a host CI runs, or `Replay` through its recording) reaches a clause that declares it. The one
  exception is the backend's `Backend.*` cells, which any real binding covers.
- **A cell the code cannot answer is claimed, never listed.** `@NeverAnswers` (`:adapter:generic:app`) on the adapter
  class names the member (or `handler`) and the answer, typed as the grid writes it:

  ```kotlin
  @NeverAnswers(
      Never(member = "schedule", answer = "ScheduleResult.Unsupported"),
      Never(handler = "onBackgroundEvents"),
  )
  class AndroidWake(…) : Wake
  ```

  The gate checks every claim against the compiled code, and fails closed. An answer claim holds only when no
  return path of the member can produce that variant. Every value it returns is followed through locals,
  fields, casts and calls into the same target's production code. A call it cannot follow (an SDK, a
  lambda) refuses the claim if its return type could carry the answer. A constant claim (`null`, `true`,
  an enum entry) holds only when every return is the opposite literal; for `null` that means a non-null
  declared return type. A handler claim holds only when no code of the adapter calls that handler. A claim
  that names no owed cell is refused too.
- **A simulator substitute is a regular adapter.** `SimulatorSecureStore`, `SimulatorUploadJobQueue` and
  `SimulatorExtensionRegistry` stand in on `iosSimulatorArm64` for what the simulator lacks. They are paired
  with their iPhone counterpart through the same `expect`/`actual` factory. Each must also answer every
  cell its counterpart is proven to answer.
- **The mocks answer what the real system answers.** Every named mock class that implements a grid port
  has a binding (its `Face`, not an anonymous object). For each port a mock binding covers, the mocks
  together answer every cell any real adapter of that port is proven to answer, on any platform.

It writes `build/reports/port-grid/adapters.txt`: each adapter with its targets, what it owes, its claims and
what it leaves uncovered. A new adapter, a new port member or a new variant therefore needs one of three
things in the same change: a binding that proves it, a claim the code supports, or a port that no longer
asks for it.

### Hosts

A `Host` is identity that changes which states are reachable: platform × process kind × entitlements. OS
version, device model and date are provenance, not identity. A photo grant is not identity either. It is a
**precondition**: a binding declares the one grant it runs under and refuses the whole run in a process
holding a different one.

| host | process | what matters |
|---|---|---|
| `JVM` | JVM test | no Keychain, no App Group, no photos |
| `IOS_SIM_KEXE` | K/N `test.kexe` under `simctl`, unentitled | Keychain answers `-25291`, App-Group lookup `nil`, photos `DENIED` with no route to a grant |
| `IOS_SIM_APP` | rig build of the app on a simulator, ad-hoc signed (`scripts/sim-sign`) | App Group available; photo grant via `applesimutils` (`simctl privacy grant` does not work for PhotoKit), set before each launch — the job relaunches the app under a partial grant, a refusal and never asked, after the full grant's run; no Keychain group |
| `IOS_DEVICE_APP` | entitled app on a device | Keychain, App Group, any grant a person sets. The **only** place a partial grant exists |
| `IOS_DEVICE_PHOTOKIT_EXT` | the upload extension on a device, launched by the OS | about 60 s per `process()` call, then killed; 6–11 min back-off after a kill |
| `ANDROID_EMU` | a device-test APK (or the rig app) on the Android emulator | app-private storage and the Keystore; its KeyMint attests in SOFTWARE under a per-AVD "Google Test LLC" root (measured 2026-09-29), so no hardware attestation |

A backend a binding launches is **not a host**. It is part of the implementation. The real `api/` makes a
binding `Live`, and the in-memory mock makes it `Fake`. An endpoint
the binding stands up only to *receive* (the Sentry ingest), or to *answer with a status the clause chose*
(the transfer fixture `scripts/transfer-fixture.py`, an upload receiver answering 200/403/500), is a clause
input or observer. It does not change the binding's kind. A receiving endpoint must not be more lenient
than production on a limit production is measured to enforce.

One exception is deliberate and narrow: a **wire fixture** for the backend gateway. A loopback server answering every
route one way — success in bytes no backend version this build speaks would send, a `502` failing store, or a `503`
maintenance window with its `Retry-After` — stands in for a backend in that condition, and its binding counts as `Live`
for `BackendState.UNREADABLE_SUCCESS`, `SERVER_FAILING` and `IN_MAINTENANCE` alone — states whose clauses judge only
what the client's own reading makes of the answer (`Malformed`, `ServerError`, `Maintenance`), never what a backend
decides. The local `api/` never enters them on request, so nothing else could produce those answers; every other
backend state stays the real `api/`'s or the backend mock's.

No host can enter "protected data unavailable before first unlock", and the reason is mechanical rather than a gap in
the fleet: before first unlock the App-Group file the launch-time adapters read sits in a class the OS will not
decrypt, so the choice reads `LaunchAdapters.Refused` and a rig build composes nothing — the observer is disabled by
the very condition it would observe. A clause conditioned on it has no real host, so it is not written. What that
state would prove is covered where a host CAN enter it: `SecureStoreContract`'s `INACCESSIBLE` clauses, reached on
`IOS_SIM_KEXE`, where every `SecItem*` call answers `-25291` — the store the attestation token and keyId live in
(`SecureCredentialStore`, whose own suite holds that an unreadable item is never read as absent).

### How each host is run

- **JVM:** ordinary test tasks in `build`.
- **`IOS_SIM_KEXE`:** `iosPlatformTest`, in the `ios-build` job.
- **`ANDROID_EMU`:** every module's `connectedAndroidDeviceTest` on one emulator in the `android-build` job
  (`androidPlatformTest`, a Gradle-managed emulator per module, locally).
- **`IOS_SIM_APP`: live on every push.** The `journeys (ios)` job builds the app under
  `-Psnapsync.rig=true`, applies the declared grant, launches it, and `journeys run --platform ios` runs every
  entry of the host's in-app registry (`contract.list`) through the rig's typed `contract` service. It fails on any
  run-failing outcome, any refusal, or an empty registry. Each run starts from a fresh simulator. A host CI
  can run is **never** recorded.
- **`IOS_DEVICE_APP`, `IOS_DEVICE_PHOTOKIT_EXT`: recorded on the device, replayed on every build.**

One contract may be registered on a recorded host and on `IOS_SIM_APP` at once, when its states split
between them. For example, a state that would push the app out of the foreground is recorded on the
device and the rest runs live. The verb runs the entry for the host it is on. A contract asked to record
for a host it is not running on **refuses**, so a recording can never be filed under the wrong host.

The JVM rig host refuses the `contract` service (`LeverRefused`, naming `JVM`), as the Android app host does. JVM
bindings run in `build`. The refusal exists so that "run everything the host lists" cannot pass with nothing run.

### Record and replay

For a host CI cannot run, the contract runs in-app on demand and records, per clause, **every call the
adapter makes to the OS and the OS's answer**. It never records the port's answers. Each CI build replays
the recording through the **current** adapter's `internal` OS seam (`KeychainApi`, `AppAttestApi`,
`BackgroundTaskApi`, …), with the current clauses judging. State seeding goes through the same seam. A
recording is input to a clause, never an expectation.

- Matching is **exact and in order** within a clause. Reordered or changed calls give `Diverged`, and the
  fix is to re-record. The same calls with an answer that violates a clause give `Failed`, a finding
  against the code or the clause that re-recording will not fix.
- Answers are recorded in full, so a newly read attribute is present on replay. Only a named list of
  volatile keys is masked. An OS-minted id that the adapter sends back is masked to the same placeholder
  in both places. **Credential material (attestations, assertions, tokens) is always masked**, because
  recordings are public.
- **What the OS delivers unasked is recorded too, as an event** — a `<- text` line where it arrived among the
  calls: an expiration handler fired, a relaunch's session events, a report handed over. On replay the replaying
  seam takes the events due after each call it answers (`Replayer.takeEvents`) and delivers them to the adapter as
  the OS did, on another thread. A call made while an event is still due, or an event never delivered, is
  `Diverged`. A recording may hold no events.
- Clause inputs are deterministic: fixed values, a fixed id generator, and addresses derived from the
  clause id.
- A missing recording, or a missing block for a declared-reachable clause, is `Failed`, not `NotRunHere`.
- Files: `test/contracts/recordings/<Contract>@<HOST>.rec`, or `<Contract>@<HOST>.<GRANT>.rec` when the
  binding declares a grant (for example `UploadExtensionRegistry@IOS_DEVICE_APP.LIMITED.rec`), or
  `<Contract>@<HOST>.<PRECONDITION>.rec` when it declares another condition of the device a person sets before the
  run (`NetworkMonitor@IOS_DEVICE_APP.OFFLINE.rec`: airplane mode). Each file
  has a provenance header, then one `[CLAUSE_ID]` block per clause, sorted, of `call -> answer` lines. A
  run overwrites the file. **Commit it unedited.** Git holds its history, and an iOS update that changes
  an answer shows up as a diff on the same host.

**Recording.** Build with `-Psnapsync.rig=true`, install on the entitled device, and call `contract run --name <name>`
over the rig (`rig`, `:test:cli`). It answers with the recording text and the live outcome table, and keeps it in the
app's `Documents/contracts/` too. A production build contains none of the contract module, the bindings or the
recorder.

Some states exist only once the app has left the person's hands, and their runs wait for it: the app sent to the home
screen until its background time runs out (`BackgroundTime`). Each holds background time and waits — reading the app's
own state, unrecorded — for the person to put the phone there. Two span launches, and are asked for in two steps (the
run's `params`: `step` `arm`, then `collect`): the relaunch, where the app prepares a transfer in a session of its own
and exits, and iOS relaunches it in the background to deliver the transfer's end
(`TransferSession@IOS_DEVICE_APP.rec`, and `SharePresenter@IOS_DEVICE_APP.rec` from the same windowless launch); and
MetricKit's delivery, which the run waits for across launches, about a day (`ProcessMetrics@IOS_DEVICE_APP.rec`). A
step that records nothing is refused, so it never lands in a `.rec`.

The extension cannot be reached by the rig directly. The verb writes a run request into the shared App
Group and re-registers the extension. The OS invokes it, and the rig build's extension runs the contract
**instead of** its upload cycle and writes the result back. The verb answers that file, or a timeout status
with no recording (never a partial one). Where a state exists only after the OS acts *between* two
`process()` calls, the binding prepares it in earlier calls and runs the clause in a later one. The
preparing calls head the clause's block in call order. Clauses entered this way that share one OS queue
run alone. The recording procedure itself is in `.claude/skills/rig-channel`.

Decision records for the extensions: `2026-09-23-contract-app-group-stores` (injected locations),
`2026-09-23-contract-backend-clients` (external service, observation handle),
`2026-09-23-photokit-contracts` (simulator-app host, grants, binding the production composition),
`2026-09-23-device-credential-contracts` (masking), `2026-09-23-contract-platform-handoffs` (two-host
registration, real-clock bound), `2026-09-23-diagnostics-reporter-contracts` (injected build value,
receiving endpoint), `2026-09-23-contract-background-transfers` (per-target adapter, transfer fixture),
`2026-09-23-contract-upload-job-tier` (extension host, grant-keyed recordings, cross-call states). All
are under `openspec/changes/archive/`.
