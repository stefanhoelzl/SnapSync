# The control channel (`:test:rig`, `:test:control`)

How the protocol is built and why. To drive an app over it, load the `rig-channel` skill.

**One HTTP protocol, served by two hosts** from the same server, routes and `RigState`:
- the **app host**: the rig build of the iOS app (`-Psnapsync.rig=true`) on a device or simulator, over
  real ports. It is contained at compile time.
- the **JVM host**: the app the JVM root composes (`docs/testing.md`, "The JVM root (`:app:jvm`)") over the mocks, with
  the backend mock or the real `api/` behind the HTTP transport:
  `./gradlew :test:rig:runJvmHost -Psnapsync.rigBackend=mock|deno`. No device and no lock needed.

The hosts differ only in the hook they hand the server. They never differ in a route or in the state
encoding. Both bind loopback only.

**On the app host the rig is an adapter set, chosen at build time.** The root builds its real adapters as one lazy
bundle (`AppDevicePorts`, `:core:composition:app`) and calls `platformAdapters(real, …)`, which a rig build compiles
from `:test:rig`'s hook directory instead of the app's `src/prod`: the ports are the launch-time adapters' (below),
the UI is decorated (`RigUi`, which forwards everything to the screen it wraps), how the build creates events is the
launch's choice, and the server starts once the root has finished initializing. Nothing runs at image load and the
root holds no rig field. The extension's rig build hands its root the adapter choice's ports too, and decorates its
`ExtensionHost` so a requested contract runs in place of a cycle.

Verbs:
- the **typed services** over kRPC (below) — a person's taps (`screen.tap`), the host's state and process (`host`), its
  photo library, adapter choice, in-app contracts and played upload-job queue, and the mocks' operator faces,
  the operating system's entry points among them: `os` — each an `EntryDriver` delivery (`:test:contracts`); the app
  host drives the iOS adapters' own `deliver…` methods, the JVM host the entry mocks' deliveries (`MockEntryDriver`) —
  `played-os` (its expiry) and `extension-host` (its invocations of the upload extension),
- `GET /device` for what this host honours and refuses (the same as `rig.advertise()`),
- `/health`.

There is no other route. A delivery the OS hands a completion handler answers once delivered, or —
`awaitRelease = true`, for a caller with no event stream — once the app released the handler, with how long it held it
and what the device held then (`Released.atRelease`: the files staged, the upload session's handbacks, read on the
releasing thread).

**A person has one verb: a tap** (`ScreenLevers.tap(UiIntent)`) — the very value the platform's screen hands the `Ui`
port's `onIntent` handler (through `RigUi` on a device, the screen mock on the JVM host). There is no excluded tap and
no named command on the host: a form a person fills in several taps is those taps, named on the caller's side
(`:test:control`'s `Person` and `Taps`: `createEvent`, `confirmJoin`, `setRange`, `reconfigure`, `rename`), so a test,
a journey and a script tap the same sequences. Only `reconfigure` waits between taps — for the settings to be on screen,
as a person waits — and the caller says how: on the world's events in a behaviour, by polling the state elsewhere.

**The state read is narrow** (`host.state()`, `RigState`): the `UiState` the app last showed — none until a screen was
built, and reading it builds none, so after a cold background launch a caller sends `os.foreground()` first — the
readiness derived from it, the
download progress read-model, the build's facts and the OS's extension answer. It reads nothing of its own: the screen
follows the stores while the app is in front, as on the phone, so its counts move then and stand still while the app is
away. It reports no ledger count: the ledger is the app's own bookkeeping, and bytes that landed — the app away
included — are read from the backend.

**On the JVM host every lever and read is a mock's operator face** — the backend's, the photo library's, the upload
queue's, the download session's, the disk's, the clock's, the reporter's, the screen's — never the composed core. What
the app makes of a lever is observed, not awaited: `download-session`'s `finish` finishes the OS's transfers and
answers; the staging and the import it starts are read off the staging directory and the library. The reconcile and
the status read are the foreground entry's (`os.foreground()`), so the protocol has no verb for either. The gallery
read is the library's own answer under the person's grant, through the selection policy — the whole library under a
full grant, the person's selection under a partial one. Over the real backend, a lever or read only the backend mock's
operator has is refused with the reason.

**The JVM host plays the operating system, its expiry and its record included:**
- `played-os.expire` is the OS saying time is up: every wake it granted is withdrawn (the `Running` each delivery
  answered is expired) and every background-time hold expires; `played-os.expireNext` hands the next wake over already
  withdrawn, and `background-time.refuseNext` refuses the next hold,
  as the OS does with no time left to give. `played-os` needs the background-time holds mocked, so the app host honours
  it only when its adapter choice mocks them — a real OS's expiry is its own.
- `played-os.forceQuit` is the member force-quitting the app. The process dies, and the session's transfers are
  cancelled; their ends are reported when the member next opens the app (measured on the SE2). Until then the OS
  launches the app for nothing: a background task, a silent push, session events, a push token or a move to the
  background is refused with the reason. The extension is still invoked, and the app's pending wakes are kept.
  `os.foreground` or an opened link is the opening, and it builds the screen. Only a host that owns the app's process
  honours it, which is the JVM host's (`WorldEvent.ForceQuit`).
- What follows from a change, the played OS does as the change lands, never on a lever of its own (the LEVER RULE). A
  photo added to the library (`library.add`) runs the library-change wake where the OS carries it
  (`wake.carriesLibraryWake`, Android's content-URI trigger, read at launch) and the app's request for it stands. A
  grant revoked from a usable one (`library.permission(DENIED)`) ends the app's process where the platform does so
  (`played-os.revokingAccessEndsTheProcess`, Android's), and the app starts again over what it left. Where the upload
  session lives in the process (`upload-session.inProcess`, Android's), a process that ends takes its live transfers
  with it, and the next process hears each one ended, failed, as it listens; that session is Android's WorkManager,
  which also sends a library item straight from its content URI (`TransferSession.takesResources`). Background App
  Refresh switched off (`device-conditions.set`, `background_refresh` denied or restricted) refuses every background
  task the app asks iOS for, as `BGTaskScheduler` answers `unavailable`. A start that Google Play answers a referrer to
  (`links.startInstalled`) is an Android one, whose activity is first created with the launcher's intent, no link. The
  photo library's export writes the photo's bytes where the app asked, on the device's own disk — its stand-in, or
  `library.add`'s `size` of them, as a camera's photo is megabytes. A download's signed link opens for a week
  from its transfer's start, on the mocked clock, as the backend signs it: a transfer performed after that is refused
  `403`, and the next read plans the photo again.
- What the OS recorded of the app is each system's own read: `played-os.completions` (the completion handlers handed
  over, released, released a second time, still held), `wake.wakes` (the heartbeat requests accepted and every request
  pending now, with its cadence and delay), `background-time.holds` (by the name each was begun under, verbatim — the
  name `beginBackgroundTask(withName:)` gives the system, which is the trigger's: `OnForeground`, or the trigger a
  detached run was started by), `push.push` (the registrations, the service's kind and its refusal) and
  `extension-registry.registered`. The same changes reach the world stream as they happen (`WorldEvent.Os`:
  `WakeScheduled`, `WakeCancelled`, `HoldBegun`, `HoldEnded`, `CompletionReleased`, `PushRegistered`,
  `ExtensionRegistered`), so "released after the wake's own work" is an order of events.
- What the device holds of the rest is a value read on the service that owns it: `screen.shown()` (`null` until a
  screen was shown anything), `download-session.downloads()` (up, started, in flight), `upload-session.session()` (its
  handbacks among them), `databases.opened()` (every database any process opened, in order), `files.stagedFiles()` and
  `files.appStorageBytes()` (the storage the app's files take, its diagnostics left out — `Settled.state` carries it
  too). A delivery awaited to its release answers what was staged and handed back **as read at the release**
  (`Released.atRelease`).
- `host.relaunch(scene = false)` is a cold **background** launch: the process starts with no scene, so nothing builds
  a screen. A test about what a wake must not build starts there and reads only `screen.shown()` and the OS's own
  reads — the state read and a tap read the screen, and asking would assemble it.
- `host.reinstall()` deletes the app and installs it again: its files, databases and user defaults go, while the
  Keychain (the device id), the photo library and the backend keep theirs, and a cold foreground launch follows.
  Relaunch and reinstall are the JVM host's alone; both app hosts refuse them, since the process they would end serves
  the channel.

There are **no click, semantics or pixel verbs**. Taps and pixels belong to the UI tier
(`docs/testing.md`, "The desktop harness (`:app:desktop`)").

- The typed services' methods form **one closed vocabulary** (`RigVocabulary`, derived from the interfaces). Every host
  classifies every entry as honoured or refused, with a reason. `GET /device` lists that classification. A refused
  method throws `LeverRefused` with its reason, never a silent success. An entry a host leaves unclassified makes
  `GET /device` fail naming it, and the JVM host's tests then fail in `build`.
- Each service names what it needs (`LeverNeed`, mapped onto the world by `WorldNeeds.kt`): a mocked system, the backend
  mock's operator, a reachable backend or a changeable build version. A host honours a service exactly when its needs
  are met — the JVM host all of them (the backend mock's operator aside over the real `api/`), the app host those over
  the systems its adapter choice mocks — and refuses the rest naming the real system.
- **A device's durable sync state has no reset verb.** Uninstall and reinstall the app **whenever a
  build crosses backends** (for example device ↔ local rig). Otherwise leftover `COMPLETED` rows make the device upload
  nothing, with no error anywhere. The runbook is in `rig-channel`, "Resetting durable state".
- `:test:client` holds `RigClient` (a typed method's refusal a `LeverRefused`). Its one connection is replaced when it
  drops: a call whose connection never opened is sent once it opens, a call that may have reached the host is never
  sent again, and a wait on the host's events (`awaitScreen`) follows the stream again until its bound — an app a caller
  stopped and started, or one the operating system suspended, comes back with its sockets gone.
- `:test:control` holds `Person`, the behaviour DSL and the JVM host's tests. Those tests run over **both** backends
  and prove the protocol is faithful to the application: routes, state encoding, the vocabulary advertisement,
  refusals. The only untested code in the channel is the iOS gallery seeder and wiper, for the reason its build file
  gives.

## Typed services

A mock's operator face becomes a **typed service**: a Kotlin interface in `:test:levers`, annotated `@Rpc`, whose
companion object names the service once — its name, what a host must offer before any of its methods is honoured
(`LeverNeed`: a system mocked, the backend reachable, the build's version a cell the channel may change, the clock owned
by no loop, or the host itself), and which of its methods only read (run unannounced; the rest are acts). The mock's
operator implements the interface; a test calls the same interface. A method's return type is its reply: `Unit` for a
lever, the value for a read. Nothing is echoed back. The backend is two services, and the photo library one:

- `backend` (`BackendLevers`) — the backend operator's levers and reads, implemented by `BackendOperator`. It needs the
  backend mocked, so over the real `api/` every method is refused, with the reason. An operation fails in one of the
  ways a service fails (`fail`), or answers exactly what a test spells out (`answer`): a body that decodes and still
  says nothing the app can use — an id that is no id, a name no key opens — which no row the backend would store makes.
- `public-backend` (`PublicBackendLevers`) — the backend's public surface as another member or the operator's seeding
  reaches it: the union, the event, a device's objects, a fellow member joining, leaving, reporting what it received.
  It needs only the backend reachable, so it holds against the real `api/` too. Each method names the operator members
  it stands in for (`@StandsInFor`, each as `<Face>.<member>`).
- `library` (`LibraryLevers`) — what the person holding the phone does to their library (a photo taken or deleted, the
  grant, the partial selection, another app's album, the app's album deleted or renamed) and how the library answers
  the app (a walk held or failed, an import refused or parked, an add held, how it holds an album), with three reads:
  the library, the app's albums, the imports. Implemented by `PhotoLibraryOperator`; it needs the library mocked, so a
  host whose library is real refuses it — a real library has no switch for how it answers. A photo is described by
  the kinds the selection policy decides on (`LibraryPhotoKind`), never in the platform's vocabulary; the library in
  that vocabulary is plumbing on `PhotoLibraryMock` (`contents`, `add`, `set`), for the rig's seed, the desktop
  inspector and the contract bindings. How it holds an album (`albumKind`) is read as the app starts, so it takes
  effect at the next relaunch, as on a device. The real library's own verbs are the host's `gallery` service
  (`seed`, `wipe`, `addMoving`, `read`).

The operating system's background transfers each need their system mocked (`LeverNeed.*_MOCKED`), so a device host
honours one only where its adapter choice mocks that system:

- `upload-queue` (`UploadQueueLevers`) — the OS's upload-job queue: the cap, a create that fails, a job performed or
  failed, a retry or an acknowledgement the queue refuses, a job presented under an address the app never gave it, and
  the queue as a read.
- `upload-session` (`UploadSessionLevers`) — the app uploader's background session: a transfer landed, one cut off on
  the way, and the session as a read. What the service keeps of a cut upload follows from what its request declared,
  as the real route keeps it; a test only says how many bytes arrived.
- `download-session` (`DownloadSessionLevers`) — the background download session: a transfer finished (healthy, an
  error answer, a short body, or bytes the operator chooses), the drain report, and the session as a read. The bytes
  are what the member uploaded (`base64Bytes`, sealed here in an encrypted event) or what the storage holds
  (`base64Stored`, as they are — a damaged file, one sealed under another key).

The operating system's relaunch for a session's events hands the app a live completion, which does not cross a wire: it
stays the played OS's (the `os` service, `MockEntryDriver`), on the mock rather than its face.

The device's surroundings (`SurroundingsLevers.kt`, `BuildLevers.kt`) each need their system mocked: `network`,
`device-conditions`, `integrity` (whether the vendor's attestation server answers a fresh key's attestation; the kind
of proof the phone makes follows from the build's platform, never from a lever), `process-info`, `crash-reporter`
(what its backend received: the dumps, and the automatic events with the contexts that rode them) and `system-ui`
(what the app handed the share sheet, the URL opener and the Settings page, and the levers that refuse a hand-over).
Four differ:

- `process-metrics` (`ProcessMetricsLevers`) needs the app composed over the process-metric reports' mock, which only
  the JVM host does: a device's reports are the platform's own (MetricKit's on an iPhone, none on Android). It delivers
  one report of a kind — quiet, a run the system ended, a freeze — and the app accounts for it inline, as on a phone.

- `clock` (`ClockLevers`) also needs a clock no loop owns, so the JVM host refuses it: its loop moves the clock with
  the timers due on the way (`world.advanceTo`), and a lever that set the clock alone would leave them behind — the
  app would read one time while its timers ran on another. A device host whose adapter choice mocks the clock serves
  it.
- `build` (`BuildLevers`) declares another marketing version, where the backend is the mock that reads it; and, where
  the build itself is the mock (`BuildInfoMock`), names another store page, or none, plays the platform the build
  is for (`platform(IOS|ANDROID)`) and how it creates events (`newEvents(PLAIN|ENCRYPTED)`) — the JVM host only, since a
  device's store page and platform are its bundle's and its events its launch's choice, so a device host refuses those
  three methods. The app reads them as it starts, so a test relaunches after them. The device's
  integrity mock proves as the played platform does, from the same cell (`MockDevice.platform`), never on a lever of
  its own: an iPhone's App Attest proof carries no certificates, an Android phone's is a Keystore certificate chain the
  backend mock verifies, whose summary a report offered for a refused phone carries. (Over the real `api/` the app
  proves with a software Android key whatever the platform: App Attest needs a device.)

A face's typed values are its own (`NetworkState`, `Footprint`, `ReceivedDump`, …): `:test:levers` sees only the
screen's vocabulary, so a domain type crosses as the service's word for it. The typed accessors a host or an in-process
test needs (the network's `NetworkAccess`, the clock's `Instant`) are plumbing on the mock, not on its face.

The device's stores each need their system mocked (so a device host whose adapter choice mocks it honours it too):

- `databases` (`DatabasesLevers`, `DatabasesOperator`) — the read `opened()` (every database any process opened, in
  order), and `fail(database, table, kind, times?)`: the next statements of that kind on that table fail as SQLite
  fails a write whose lock another process holds. **The fault is held to the real adapters**: the `Databases`
  contract's `CONTENDED` state takes a real write lock through a second connection on every platform's SQLite (JVM,
  Android, iOS), and the mocks enter it through `fail` itself — so the lever offers exactly the writes a real SQLite
  was shown to refuse, and no read (under iOS's write-ahead log a reader is never blocked). The fault lives in each
  process's driver; the inspector's own reads (`DatabasesMock.inspectorPort()`) go around it.
- `files` (`FilesLevers`), `keychain` (`KeychainLevers`), `preferences` (`PreferencesLevers`) and `older-install`
  (`OlderInstallLevers`) — implemented by the rig, which sees the app's services and so maps a device log to its file,
  the staging directory and the diagnostics to theirs (`files`: text a process's device log carries, the memory trail a
  report reads back, and the reads
  `stagedFiles()` and `appStorageBytes()`), a Keychain item or a preference, named by what it is, to its address, and
  writes what an older build left over the device's own stores. Their faults follow `databases.fail` — `fail(item,
  kind, times?)`, a `StoreFault` READ or WRITE, each refusal a world event — addressed by a named item rather than the
  store's own key: a Keychain slot or a lazily created preference cannot be checked the way a table or an
  `operationId` is, so a raw key would let a renamed one silently disarm a test, while a renamed item breaks the rig's
  build. The mocks enter the contracts' `INACCESSIBLE`, `FOREIGN` and `UNWRITABLE` states through the same plumbing.
  - `older-install.installedAt(ledgerBehind?, downloadsBehind?)` rewrites what the device holds now as an install
    whose database is that many versions older held it — the moment before an update; the relaunch after it is the
    update (`AppUpdateIntegrationTest`, one case per version). The older database is **built by this build's own
    migrations** from the oldest version the chain still builds, never written as SQL by a test, and as each version is
    passed the rows its build wrote are added — that version's *layer* (`OlderInstalls.kt`). So a new migration is a
    new case by itself, and only one that brings a new kind of record adds a layer. What lived outside a database is a
    layer too: the shared records' legacy files and keys, a transfer an earlier build started on the address it gave
    it. Every format cites the release source it copies (`v0.4:<path>:<line>`); each layer is deleted with the shim
    that reads it, and squashing a chain folds the layers below its new baseline into the baseline's.
  - `older-install.refusedShareRange()` stretches the joined membership's share range past 30 days on the device's own
    ledger: a row a build with looser rules could have stored, which this build refuses
    (`MembershipRead.Unavailable.refused`). The relaunch after it is the update (`RefusedMembershipIntegrationTest`).
  - `older-install.membershipFile(bytes)` replaces what 0.4's membership file (`eventconfig.json`, which `installedAt`
    left) holds: whatever corruption or a damaged backup left. No build wrote such a file; the update must keep the
    event whatever it holds (`LegacyRecordsFaultIntegrationTest`).
- `device` (`DeviceLevers`) — a phone before its first unlock since it restarted, implemented by the rig over three
  mocks at once: the Keychain, the databases and the files sealed together, never one without the others, so it needs
  all three mocked. What each store answers then is Apple's documented semantics for the classes the app writes —
  after-first-unlock for the Keychain, until-first-user-authentication for the files — and was never measured: an
  app running in that window cannot write its own log. The preferences are left alone, their sealed answer being
  unmeasured too. A running phone cannot enter the state, so a test plays the restart — `device.lock()`, then the
  host's cold background relaunch — and a phone locked after a first unlock is no state at all here: every store the
  app writes stays readable in it (`changes/archive/2026-10-15-unavailable-keychain-and-preferences`).

**Plumbing stays on the mock, never the face**: what the channel and the other mocks need of a system — the disk's
read, write and list, the databases' opens and their deletion — is a member of the mock class, which the face gate
(`LeverFacesTest`) does not look at, as `BackendMock.watch` is. A face is only what a test may pull.

The operating system as the app meets it:

- `os` (`OsLevers`) — the deliveries to the app's entry points: foreground, background, a push token or its failure, a
  Universal Link, a silent push, a background task, a transfer session's relaunch. A host implements it itself, over
  its entry driver (`PlayedEntries`), so it needs nothing: every host serves it, each delivery through the system's mock
  where the host mocks it and the platform's adapter where it is real (`ChosenEntryDriver`), on the lane the platform
  delivers on. A delivery the OS hands a completion handler answers once delivered — its release is the world's
  `CompletionReleased` — or, with `awaitRelease` `true` for a host with no event stream, once released, with how long
  the app held it.
- `played-os` (`PlayedOsLevers`) — the expiry, the completion record, the force-quit and whether a revoke ends the
  process, implemented by `PlayedOs`; it needs the background-time holds mocked, and its `forceQuit` and
  `revokingAccessEndsTheProcess` a host that owns the app's process.
- `extension-host` (`ExtensionHostLevers`) — the OS invoking the upload extension's `process()`, and ending it. A host
  implements it itself: the JVM host on the OS thread it owns, the iOS app host over the real extension root; Android,
  which has no extension, refuses it.
- One service per OS system's face, each needing its system mocked: `lifecycle`, `links` (the install referrer only a
  store delivers), `push` (its kind — read as the app composes, so it takes effect at a relaunch — and whether it issues
  tokens), `wake`, `background-time`, `extension-registry` (whether the OS carries the extension — `carried`, read at
  launch — and the registration).

A delivery hands the app a live completion handler, a thread or a run to expire, none of which crosses a wire, so the
deliveries are plumbing on the mocks (`LifecycleMock.foreground`, `WakeMock.fire`, `ExtensionHostMock.process`, …),
called by the played OS and the desktop harness, never members of a face; the extension host's mock has no face at all.

**A verb whose subject is the host** — its screen, its process, its launch, its platform — is a typed service too,
whose need is the host itself (`LeverNeed.HOST`): every host serves it and classifies it **method by method**, each
honoured or refused with the host's reason (`HostServices.kt`: a host states each verb as `honoured { … }` or
`refusing("why")`, and a refused one is never invoked). A host that serves no implementation of such a service leaves
its methods unclassified, which its advertisement names. They are:

- `screen` (`ScreenLevers`, implemented by `ScreenOperator`) — `tap(intent)`, `shown()`; `live()` only where the screen
  is the mock's.
- `host` (`HostLevers`) — `state()`; `logs(process?, bytes?)` (an agent's read: `TestsWaitOnEventsTest` keeps tests off
  it); `relaunch(scene?)`, `reinstall()` and `invite(event?)` (the JVM host's); `disk(depth?, largest?)` and
  `processMetrics(fields)` (the iOS app host's: the real disk per container, a synthetic MetricKit report through the
  app's own handler).
- `gallery` (`GalleryLevers`) — the photo library a camera fills: `seed(n, kind)`, `wipe(scope, limit?, offset?)`,
  `addMoving(photo)`, `read(cutoff?, resources?, downloadOnly?)`; PhotoKit's or MediaStore's where the library is real,
  the mock's otherwise (no wipe, no camera file there).
- `adapters` (`AdaptersLevers`) — the launch-time adapter choice: `current()`, `choose(choice)` and `clear()`, which
  exit the app once the answer has left. The app hosts'.
- `contract` (`ContractLevers`) — `list(grant?, precondition?)` and `run(name, host?, grant?, params?)`, which answers
  the recording or the outcome table and is refused on a host whose bindings run elsewhere (JVM, Android).
- `upload-jobs` (`UploadJobLevers`) — the OS's upload-job queue, played where the channel plays it (the iOS simulator
  app): `process(finished, jobLimit?)`, `perform(job, fail?)`, `extensionRecord(registered?, failNextWith?)`.

**They are served over kRPC**, kotlinx-rpc's protocol, on a WebSocket at `ws://<host>:<port>/rpc` beside the rig's
HTTP routes. The plugin generates the client a test calls (`client.levers(BackendLevers).offline(true)`,
`:test:control`) and the stub the rig registers the implementation under, so no message format, route or dispatch is
written by hand. There is no readable HTTP form of a typed service: `rig` (`:test:cli`) drives them from a shell.

- **The rig registers every declared service on every host** (`LeverDispatch.kt`), each behind one wrapper written
  for all of them. The wrapper refuses every method with `LeverRefused` and the reason when the host cannot meet the
  service's needs — kRPC rebuilds the exception on the client by its class name, so a caller tells a refusal by its
  type — and otherwise calls the implementation through the descriptor's invoker. A service left unregistered would
  not be refused: kRPC's client waits for it.
- **An omitted argument is `null`.** The interface's default values live in the caller's compiled code; the rig
  sees only what arrived. A parameter may be omitted only when it is nullable, and the method says what `null` means
  (`fail`'s `times`: once). An omitted `event` marked `@JoinedEvent` is the event this device is joined to — an
  `IllegalArgumentException` when it is joined to none — and an omitted `device` marked `@ThisDevice` is this device;
  the wrapper resolves both before the call reaches the implementation, which never sees a `null` there.
- **The advertisement is a typed service too** (`RigLevers.advertise()`): every typed service's methods as
  `<service>.<method>` entries, honoured or refused with the reason. `GET /device` answers the same document, for a
  caller with no kRPC client.
- An argument an implementation refuses (an `operationId` the device API does not declare) reaches the client with
  its message naming what is accepted — as the `IllegalArgumentException` it threw from a JVM or Android host, and as
  kRPC's stand-in exception from an iOS host, since a Kotlin/Native class name (`kotlin.IllegalArgumentException`)
  names no JVM class. `LeverRefused`, declared in `:test:levers`, arrives as itself from every host.
- **Measured on every host, 2026-10-13:** the JVM host (both backends), the Android rig release (R8) on the emulator
  and on the A40 over `adb forward`, the iOS simulator over its loopback, and the SE2 over `usbmux forward` — the
  advertisement, levers, reads, an implementation's refusal and a host's refusal each crossed.

**`rig`, the typed services from a shell** (`:test:cli`): its commands are derived from the declared services'
descriptors — `rig <service> <method> --<parameter> <value>` — so a service or method added in `:test:levers` is a
command with no edit, and it sends each call through kRPC's client as a test does. A flag's text decodes by its
parameter's serializer: an enum by its name in any case or its serial name, a list by a repeated or comma-separated
flag, a bare `Boolean` flag as `true`, an omitted nullable as `null`. The host is `--url`, required. It prints a
lever's `ok` and a read's JSON (`--json`: one line), and exits 1 on a host's failure (its message as it arrived), 2 on
a usage error and 3 on a refusal (`LeverRefused`, with the host's reason); `rig run <file>` runs a command per line
over one connection. Help is derived the same way and carries names and types, not the interfaces' KDoc. A call costs
about 0.6 s, measured on the JVM host (2026-10-13), most of it the JVM's start.

**The gate** (`LeverFacesTest`, `:test:architecture`) derives the faces from `MockDevice`'s mocks — each one's
`operator` — and holds every face that implements a declared service to it: each public member is a method of its
interface or is named, as `<Face>.<member>`, by the `@StandsInFor` of a method on a surface every host serves.
Nothing else excuses a member; plumbing between mocks (the byte route an OS upload lands on, the deliveries the played
OS makes) lives on the mock, not its face. A face no service declares fails. The same test holds the null rule (an
omittable parameter is nullable) and that every `@Rpc` interface is declared in `LEVER_SERVICES`.

The plugin is experimental and must list the Kotlin version in `gradle/libs.versions.toml` (its versions page): a
Kotlin bump waits for a kotlinx-rpc release that supports it. It runs on `:test:levers` alone; the rest of the build
uses its descriptors (`@ExperimentalRpcApi`) and kRPC's Ktor modules, which are built against an older Ktor than ours
(3.3.0 against 3.6.0, measured working on the JVM host, the Android emulator and the iOS simulator). On the JVM and
Android the descriptor is found by NAME — `<interface>$$rpcServiceStub`, read through kotlin-reflect — so
`:test:levers` publishes R8 rules that keep the stubs and the names of their interfaces. Without the second, the
Android rig release crashed at start (`Unable to find a service descriptor of the class jv`: R8 had renamed the
interface, measured 2026-10-13); the `journeys (android)` job runs that release, so a rule that stops holding fails
there.

## The world's events

The **`world` service** (`WorldLevers`) is the channel's own, beside the advertisement: the host's event stream
(`events()`, a `Flow` over kRPC, served from the host's start so a late subscriber misses nothing), the acts' tags
(`tagActs`, `actsTagged`: a caller finds where its own acts begin and end), the clock (`advance` by a duration and
`advanceTo` an instant, each an act; under the legacy real-time loop `advanceTo` moves only the clock the app reads) and
`whyNotSettled()`. Every host serves the events; only the JVM host, whose loop runs every task (`docs/testing.md`, "How
a test waits"), serves the clock and settling.

**A device host** (the iOS app host, the Android app host) serves `events()`, `tagActs` and `actsTagged`, and refuses
`advance`, `advanceTo` and `whyNotSettled` with their reasons: its operating system runs work the channel cannot see, so
it cannot say when the app is settled, and it has no loop to fire the app's timers at their instants (where the launch
mocks the clock, the `clock` service moves the time the app reads). Its stream carries what its **mocked** systems
record — the same mocks, telling the same events as on the JVM host — and each state the screen shows, told by the
decorated screen (`RigUi`), which sees the real screen too; a system the launch leaves real tells nothing, so a wait for
a real system's outcome stays a read of its state. Its app's runtime tells every entry point's work too (`Delivered`,
`Answered`, `Done`), whichever adapter delivered it, real or mocked — so on a device, where nothing settles, an act's
tagged `Done` is "the app finished what this caused". The upload extension, its own process, tells only its own log.
There is no `Settled`. Each act (a typed service's call
that is no read) is announced (`Acted`) and run where its request arrived, and **a stream starts where the latest act
began**: a device's app outlives any one caller, so the host keeps only what came since the act before the latest (at
most `WorldEvents.KEPT_AT_MOST` events) — a wait that follows its caller's act misses nothing of it and replays nothing
older, and the same wait read twice reads the same. A shell waits on it with `rig world events` (the `rig-channel`
skill).

**On the JVM host every request is a task of the loop**, on the channel's own lane: a `POST` and a typed service's call
are **acts**, announced (`Acted`) before they do anything; a `GET` is a read, run there unannounced, because the loop
must see all the work it runs. The mocks tell the stream what they record as they record it — the screen mock each
state the app shows, the backend mock each request that reaches it, each one an operator's hold parks and each change
it stores, the transfer mocks each upload job, session transfer and download the app hands them and each one's end,
the library mock each hold it parks, each photo it creates and each album change, the system UI each hand-over
(`Shared`, `UrlOpened`, `SettingsOpened`), the crash reporter each dump and each automatic event its backend received
(`DumpReceived`, the whole dump; `EventReceived`, the event with its contexts) — on the thread that did it, so the
order is the app's.

## Launch-time adapters

**A rig build of the real iOS app — on a simulator or the phone — runs with some systems mocked and the rest real,
chosen at launch**: its launch adapters. The systems are the mocks of `MockDevice`, one key each (`MockedSystem`):
`backend`, `library`, `files`, `databases`, `preferences`, `keychain`, `integrity`, `crash-reporter`, `process-info`,
`network`, `device-conditions`, `clock`, `wake`, `background-time`, `extension-registry`, `upload-queue`,
`upload-session`, `downloads`, `lifecycle`, `links`, `push`, `screen`, `system-ui`. Not among them: the extension's
entry port (the channel already plays its invocations through the real adapter) and MetricKit (`host.processMetrics`
feeds the real handler; the JVM host plays reports through `process-metrics` — a recorded one by kind — and through
`host.processMetrics`, a bag of any shape, both into the mocked provider). Code: `:test:launch-adapters`.

- **The adapters file** is `rig/adapters` in the App Group — the adapter choice: one `system=mock|real` per line, `#`
  comments, a missing system real; and two more lines, each with a default. `uploaders=both|app|extension` says which
  uploaders can work (`Uploaders`): the one taken away is an adapter that cannot do it, over the real system or its
  mock, and `extension` is refused where the operating system has none. `new-events=encrypted|plain` says how the
  build creates events (`BuildInfo.newEvents`). A member of an event may change these two, never which systems are
  mocked. `adapters.choose(choice)` takes it, checks it, writes it and **exits the app**; the next start of any
  process — a manual launch, a BGTask, a URLSession relaunch, a silent push, the upload extension — reads it, and the
  app and the extension compose over ONE adapter choice. `adapters.current()` reads it (and names the folder it lives
  in); `adapters.clear()` deletes the `rig/` folder — the choice and every mocked system's state — and exits. On a
  simulator a script may write the file itself, into the `folder` that verb names (`simctl` does not list an
  ad-hoc-signed app's App Group). On the phone the App Group is not reachable over USB, so only the verb writes it,
  and the relaunch is the `snapsync-device` launch step. The verb refuses to change which systems are mocked while the
  device is a member of an event, since the membership would be carried into another set of systems: leave first.
- **Only the rig build reads it.** The rig variants of `platformAdapters()` and the extension's `extensionPorts()` read
  it through a real files adapter of their own (never a port the choice may have mocked) and hand each root its ports;
  production has no code for it and links no mock (`MockContainmentTest`).
- **Coherence** (`AdapterChoice.incoherence`, JVM-tested beside it) — a choice that breaks a rule is refused, one
  reason per rule: a mocked backend needs mocked transfers (upload queue, upload session, downloads), push service and
  Secure Enclave; a mocked Secure Enclave, upload queue or upload session needs the mocked backend (placeholder proofs
  and bytes never reach the real one); a mocked library needs mocked uploads (a mocked photo has no bytes); and a REAL
  extension registration keeps every system the extension writes real (backend, library, upload queue, files,
  databases, preferences, keychain) — the operating system runs a real registration in the extension's own process,
  and a mocked system would then have two writers. Mock the registration and the channel invokes the extension inside
  the app (`extension-host.process()`). Anything no rule names may be chosen freely — real photos with a mocked
  backend included.
- **Refused means nothing composes.** A choice that does not parse, is incoherent, or whose state does not restore makes
  the launch compose NOTHING: every entry point still reaches its real adapter, which completes the OS's handler at
  once; the channel's server starts, `/health` says `adapters=REFUSED …` and every host method that would reach the
  app is refused naming why, the adapter verbs aside. Never a fall-back to real: a run believed mocked that reached a
  real system could write to the shared `snap-sync-dev` zone.
- **Mock state persists** in `rig/state/<system>.json` (the app writes each changed system every 500 ms and before an
  exit) and `rig/databases/` (a mocked database is a file). The extension, in its own process, never writes: the
  coherence rules keep every system it would write real there. A relaunch finds what the last launch left.
- **Everything mocked is operator-driven**: nothing a mock plays happens on its own. A mocked wake cancels the real
  heartbeat and answers a real one at once; a mocked upload session holds the app's uploader's transfers until the
  channel lands them (`upload-session`'s `complete`), as on the JVM root, and a mocked upload-job queue holds the
  extension's until `upload-queue`'s `completeJob`. The `os` service delivers through each system's mock
  where it is mocked (`ChosenEntryDriver`) and through the iOS adapter otherwise; the typed reads report the mocked
  systems' part. A mocked download stages a 16×16 JPEG, which a real library imports.
- **Memory**: the extension, in its own process, restores only the systems its choice mocks — under the rules above,
  none that hold photos or bytes — so a launch with mocked systems adds no photo state to its 32 MB.
- **Measured** 2026-09-28 on an iOS 26 simulator and the SE2 (iOS 26.6.2): real photos with a mocked backend —
  create, join, a cycle through the mocked queue, the objects in the mocked backend, all surviving a relaunch (a
  SIGKILL on the phone); an all-mock launch on the simulator; a misspelt file composing nothing.

## The Android emulator host

The Android rig build (`:app:android` under `-Psnapsync.rig=true`) serves the same protocol from inside the app on an
emulator or the A40, reached over `adb -s <serial> forward tcp:<host port> tcp:18099` (load `snapsync-android`). It
reads its adapter choice from the adapters file as the iOS app host does (`adapters.choose`/`clear` write it, and the
app exits), with two differences that both come from Android not having every real adapter yet (today it has the
screen, the lifecycle, the clock, the storage, attestation, the backend, links, the photo library, the system UI, the
wakes, the background-time holds, the upload session, the downloads, push, the process info, the network, the device
conditions and the crash reporter). **No file is not all real**: it is every system mocked but the screen and its
foreground life, fresh in memory at every start — what every launch without a file composes. And **a choice may leave
real only the systems Android has an adapter for** (`AndroidRig.kt`'s list; naming another `real`, or omitting it,
refuses the launch, which then composes nothing). A file-chosen launch saves its mocks' state beside the file, as on
iOS, because a real store then outlives the process. It refuses `host.relaunch`, `host.reinstall` and the
`extension-host` service (Android has no upload extension), and is contract host `ANDROID_EMU` in `GET /device` — the
host the device tests run on too. The `journeys (android)` CI job drives it over every real adapter Android has
(`journeys run --platform android`, `:test:journeys`). A build without the property composes every real adapter and
starts; its crash reporter starts only on a distributed build, which carries a DSN.

The Android adapters' contract bindings (`:adapter:android`'s `src/androidDeviceTest`) are device tests, never host
tests (that is the JVM again), at the app's own minSdk (30 — D8 writes a backtick name's spaces only from DEX 040). An
ASCII apostrophe or a comma in a backtick name is never representable in DEX: write `’`, and `—` for the comma.
`./gradlew androidPlatformTest` runs them on a Gradle-managed Pixel 6 / API 36 emulator it boots and tears down itself
(`snapsync.android`, `android.testoptions.manageddevices.emulator.gpu=swangle_indirect`);
`./gradlew connectedAndroidDeviceTest` on an emulator you booted. Either way the build serves
`scripts/transfer-fixture.py` on the host for the run and passes the address an emulator reaches it at
(`http://10.0.2.2:<port>`) as the `fixture` instrumentation argument the upload contract needs. The port is a free one
each build chooses, never a fixed one: every checkout on a host shares its loopback, and a fixed port let one build's
device tests exchange with another build's fixture until that build ended.

**A force-stop is checked from outside the process** (`ForceStopJourney`, the last journey `journeys (android)` runs
on every push): a contract clause runs inside the app, and a force-stop kills the process that would observe it. Over
every real adapter and the local backend, with A joined, it reads JobScheduler's own record (`dumpsys jobscheduler`):
the heartbeat pending, gone after `am force-stop`; then a photo is taken while the app is stopped (pushed into
`DCIM/Camera` and published by a synchronous MediaStore scan), and once the app is opened the photo is shared — the
screen's count, then the event's union — and the heartbeat is pending again. The iOS force-quit has no such check:
only a person's swipe records one, so it rests on Apple's documented behaviour. Decision record:
`changes/timely-background-receiving` (D8).

**A swipe from the recent apps is checked from outside the process too** (`SwipeAwayJourney`, run just before the
force-stop journey): with A joined, it goes home and removes A's task with `am stack remove` — the system's own removal,
which leaves the exit record a swipe out of the launcher's Recents leaves (`USER REQUESTED` / `REMOVE TASK`; `am kill`
leaves `KILL BACKGROUND`, `am force-stop` `FORCE STOP`; measured 2026-11-07, API 36; an injected swipe reaches the
launcher but does not dismiss the card). It reads that record, the heartbeat and the library watch still pending in
JobScheduler, takes a photo, and waits for the backend's request log to tell the photo's upload, with the launcher
still focused; then the event's union. It never asks the control channel while A is closed: Android freezes the
backgrounded process whenever no job runs it, and the channel answers nothing there. It is how the WorkManager
misreading fixed in `70c91887c` would show: a restart after a swipe that cancels the job which woke it.

**Photos on the emulator are seeded by the process that reads them**: a photo-library contract inserts its own fixture —
which it reads with no grant and deletes with no confirmation — with the capture date in the file's EXIF as well as
`DATE_TAKEN`, since publishing re-derives it. An end-to-end run seeds through the rig's `gallery.seed`, which inserts
the app's own photos into `DCIM/Camera` where the library is real. A photo `adb push`ed there is PENDING — unseen by
every app — until MediaStore scans it, and then the app reads it like its own (measured 2026-10-25, API 36; the
2026-09-29 reading that a shell-owned photo stays hidden was of an unscanned one): `content call --uri content://media
--method scan_file --arg <path>` scans it synchronously, as the force-stop journey does for the photo it takes while
the app is stopped. The grant is the
test process's own and revoking one kills it, so `NO_GRANT` clauses stay the iOS test executable's; the clauses of an
album a photo is added to are iOS's too (`GRANTED_SEEDED_COLLECTION_ALBUMS`; an Android album is a folder, held by
`FolderAlbumContract`). The mocks' SQLite reaches the platform through a context their AAR's `MockAndroidContext`
provider takes at process start.

The client compiles against the typed services (`:test:levers`) alone, and `:test:control` also against the domain and
the screen's vocabulary (`:ui:state`), never `ports/`, `entrypoints/` or the composition. **That compile boundary is
the read-model rule.** Decision record: `changes/archive/2026-09-23-add-rig-jvm-host`.
