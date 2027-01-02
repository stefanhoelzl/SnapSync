# The build and its ratchets

What `./gradlew build` measures and may only tighten, the build logic, and the files the build writes. What a gate must
be is `docs/architecture.md`, "How a gate is written".

## Complexity and coverage ratchets

Both are **ratchets carried by a written contract, not proofs**. A number may move one way. Nothing
mechanical stops a change from moving it the other way, and a diff shows it if one does. An exact-match
("fail when you improve") check was rejected for both, because it teaches people to route around the
gate.
Coverage's unit measurement is not a ratchet: a module at zero is held there by a gate with no number to move. Its
integration measurement's exceptions are one.

### Complexity ceilings (fall only)

- The detekt tier tasks gate `build`, one per scope, registered by build-logic's `snapsync.quality` plugin
  (`QualityPlugin`): `detektShellTier`, `detektCompositionTier`, `detektEntryPointsTier`, `detektSchedulingTier`,
  `detektDomainTier`, `detektPortsTier`, `detektDataTier`, `detektQueryTier`, `detektApplicationTier`,
  `detektPresentationTier`, `detektCoreTier`, `detektUiTier`, `detektHarnessTier`, `detektTestsTier`,
  `detektBuildScriptsTier`. There is one task per scope because a detekt 1.x rule carries one threshold
  per config.
- Every tier layers `config/detekt/_base.yml` (readings of a rule, uniform everywhere, **never** a
  number) under its own `config/detekt/<tier>.yml` (ceilings). A tier's own file is **optional**, and
  its absence means the scope sits at the baseline. A file present holds its scope's debt, or the claim its layer is
  written to (below). Each file opens with the contract: lowering is ordinary work, and raising needs a stated forcing
  proof in the PR. Per-site rules ratchet by a scope exclusion list that may only shrink.
- Tier membership is derived from the live Gradle model (the plugin's tier map).
  `DetektTierCoverageTest` fails if a subproject is in zero or two tiers, or if a config file belongs to
  no tier. Each task fails if it scanned zero files.
- Each layer has its own tier (`inbound`, `wire` and `format` share `core`; `ports` claims that it never branches);
  the composition modules share `composition`. The layers' files state a **claim**, written with the code, rather than
  debt measured after it: an entry point orders steps and decides nothing (thresholds 4 / 4), and the runtime stays
  small enough to read in one sitting (thresholds 7 / 9). `domain/` claims at most 4 / 4: a rule that needs more
  re-checks a nullable or sentinel input, which is a missing type (`docs/patterns.md`, "The domain"). `data/` claims 3
  / 3 — it translates, and a function that needs more is deciding (`docs/patterns.md`, "The data layer") — and
  `application/` the same. A `when` whose every entry is one expression counts once (`_base.yml`'s reading of
  `CyclomaticComplexMethod`): the exhaustive `when` the layer rules demand selects over a fact's cases, and counted
  per entry it would measure the fact's size, not a decision. `inbound/` sits in `core`.
- **`detektAppShell` is not a tier** and must never be folded into one. It is the shells' decision-free
  proof, and its value comes from the number being 2.
- Compose trades `LongMethod` against `LongParameterList`, which is why `ui.yml` still holds `LongParameterList`. A
  long parameter list is fixed by bundling, and a bundle is a constructor whose fields are counted; a long method is
  fixed by extracting composables, and each extraction is a new function with a new parameter list. Measured: two
  genuine extractions took `StatusScreen` from 138 statements to 71 while the tier's totals rose. Its numbers are not
  debt to grind down.
- `api/`: cyclomatic complexity only, via the project-local `deno lint` plugin
  `api/src/lint/complexity.ts` (tested by `lint-complexity.test.ts`). Length, parameter and nesting
  rules are deliberately not mirrored. Swift has no ceiling (it is pinned by `SwiftShellGuardTest`), and
  `site/` is out of scope.
- Constraint: detekt's embedded compiler lags the repo's Kotlin. Newer syntax can fail to parse
  everywhere at once. This expires with detekt's next stable major.

Decision record: `changes/archive/2026-08-27-add-repo-wide-complexity-gates`.

### Format, Compose and platform lint

- The same tier tasks also run ktlint's formatting rules (`detekt-formatting`) and Compose's rules
  (`compose-rules`, the 0.4 line, the last built for detekt 1.x). Their readings sit in `_base.yml`.
  A formatting finding is fixed by the tool: `./gradlew <tier task> -Psnapsync.detektAutoCorrect`.
  A source-scanning guard must tolerate the wrapped shape ktlint writes (one argument per line, a
  trailing comma), or it silently stops seeing what it scans.
- Android Lint gates `build` through `:app:android:check` → `lintRelease`: the store variant and every
  module it links (`checkDependencies`), any warning failing, no baseline. A multiplatform module's Android code
  reaches it only because `snapsync.android` applies `com.android.lint`: the KMP library plugin publishes no lint
  model of its own, and without one the gate read the app shell alone and missed an API above minSdk in an adapter
  (SNAPSYNC-69). That module's own `lint` is off `check` — the app's run is the one gate. It is the nearest local
  equivalent of Google Play's release recommendations, which have no API — it does not reproduce them
  (Play's SDK Index judges transitive dependencies; lint only the declared ones).
- Xcode treats warnings as errors in both iOS targets (`Config.xcconfig`), enforced where Xcode builds:
  CI's `ios-build`.

### Coverage

Every module describes its own coverage, in its own build file: a `coverage { }` block (`snapsync.coverage`,
`build-logic`'s `CoveragePlugin` and `CoverageDsl`, applied to every module by `snapsync.conventions`). It settles each
of two measurements, with a target or with a `skipped(…)` and its reason, and the comments beside a number record its
history:

```kotlin
// core/data/build.gradle.kts
coverage {
    skipped("generated by SQLDelight …", packages = listOf("app.snapsync.data.store.db", …))
    unit(alsoCoveredBy = listOf(":test:data"))
    integration()
}
// ui/screens/build.gradle.kts
coverage { unit(); integration { skipped("Compose: the suite stays at the intent level") } }
// adapter/generic/mock/build.gradle.kts
coverage { skipped("test equipment: …") }
// test/integration/build.gradle.kts — the goal, where it is judged
integrationCoverage { goal(instructions = 95, branches = 85) }
```

- **`unit(…)`: the ZERO gate.** The module's `coverageZero` task (on `check`) reads its own Kover `report.xml` and fails
  on any missed `INSTRUCTION` or `BRANCH`. No number, no percentage: a miss is fixed by a test. The report is filtered
  to the module's OWN classes, so another module's tests count only when its block names it in `alsoCoveredBy` (below,
  "Credit").
- **`integration(…)`: what `:test:integration` ALONE covers.** The suite's `integrationCoverage` task (on `check`,
  right after the suite) reads the suite's own Kover binary report through Kover's report library, against each
  module's JVM classes less its skipped packages, and compares whole percentages. It credits no module and changes no
  unit measurement: it judges the SUITE. The goal is the suite's `integrationCoverage { goal(…) }`; a target left out
  is the goal, a higher one is stricter, and a lower one is an **exception**: the module's measurement on the day it
  was set, rounded down. An exception only rises: lowering one needs a reason stated in its PR, a ratchet carried by
  review like the complexity ceilings, not by a check. What IS checked: an exception the module no longer needs (it
  meets the goal) fails the build, so the list shrinks on its own and cannot go stale. A module with no branches meets
  any branch target. Every run writes `test/integration/build/reports/integration-coverage/summary.md`: each module's
  measurement, its target, and the gap to the goal. A measurement that moves between two runs of the same code is a
  flaky test to fix, never a margin. Of what the zero gate excuses (below), a throw of `InvalidProgramState` and the
  dead arm of a `when` outside a composable are excused here, through the SAME reading (`CoverageZero.unreachable`) —
  taken out of the totals, so "make the state an `InvalidProgramState`" ends a branch for both gates alike; the other
  compiler glue is not, since a percentage absorbs it. What kotlinx-serialization's plugin writes INTO a
  `@Serializable` class — its deserialization constructor and `write$Self` — leaves the totals too, covered and missed
  alike (`SerializationGlue.generated`, read from the bytecode): it is generated code like SQLDelight's or the wire's,
  but sits in a class a person wrote, on its header line, where a package skip cannot reach it. In `:ui:state` it was
  most of the module's branches, so it both held the measurement down and hid what a person wrote. So does the async
  stack trace Kotlin 2.5 writes at every tail call of a suspend function (`TailCallTrace`): up to seventy instructions a
  call, in lines a person wrote. The zero gate leaves none of it out: the unit tests still cover it.
  The wiring modules are held at 100/100, the suite being the test written for them, and the entry points too.
- **`skipped(reason, packages)`: the one way to leave something out**, its reason read in review. WHERE it stands
  decides what it skips: at the top of the block, the module from every measurement; inside `unit { }` or
  `integration { }`, only that measurement. With `packages`, only those packages; without, everything at its level.
  Today it removes generated code (SQLDelight's, the wire's, Compose Resources' `Res` accessors), the integration
  measurement of the adapters and of the Compose modules, and the test equipment. A module whose measurement swings is
  skipped, never held at a lowest-seen floor.
- **Every module decides.** `coverageEntries` (on `check`) fails, naming it, when a module with a JVM target outside
  `:test:*` declares no `coverage { }`, or a module Kover cannot measure declares one; a block that leaves a measurement
  unsettled, or contradicts itself, fails configuration naming its build file. So no module is measured — or left out —
  by nobody's decision.

**What the zero gate excuses: compiler-generated glue, recognised by its shape — and a throw of
`InvalidProgramState`.** Glue is code a compiler emits that no input can reach. Besides that one throw, nothing a person
wrote is ever excused, there is no opt-in annotation or comment marker, and a shape joins only as code in
`CoverageZero` with tests pinning both what it excuses and what it must not. Every excusal is printed by the task, so
the glue's growth stays visible. The shapes today:

*A throw of `InvalidProgramState`, on its lines.* The one thing a person writes that no input may reach: a state
guaranteed never to happen (`docs/patterns.md`, "Invalid program state"), which no test can therefore reach. It is the
deliberate exception to "nothing a person wrote", and it is narrow: recognised in the bytecode as exactly `new
InvalidProgramState; dup; ldc "<because>"; invokespecial <init>(String); athrow` — an elvis's `pop` before it included —
and the ONE conditional arm (a jump's or a switch case's) that alone leads into it, each on the line it is attributed
to. A block entered by plain fall-through or a `goto` — something else runs on the way in — excuses nothing; a block
several arms lead into excuses its instructions only; an exception of any other type is never this shape. Whatever
else the line misses is judged as ever.

*Compose declaration glue, only on declaration lines.* The Compose compiler attributes its generated glue — restart
groups, the `$changed`/`$default` bits, `skipToGroupEnd`, `updateScope` — to the declaration lines of a `@Composable`
function, from `fun` through the body's opening `{`. Those lines' misses are excused and counted; the task prints, per
module, how many lines, instructions and branches it excused, so growth is visible. A body line is excused only by the
two shapes below. `@Composable` itself is the mark: there is no opt-in annotation and no comment marker. Composable
**lambdas'** own restart glue never shows as a miss — measured 2026-10-07, every miss inside one of `:ui:*`'s 67 is a
branch someone wrote (`if (body != null)`, `when (cause)`). The declaration ranges come from a source scan
(bracket-balanced, so a function-type parameter's `->` or a default value's `=` ends nothing), **checked against the
bytecode**: every composable method in the report must match a scanned declaration in the same file and the reverse,
or the gate fails. A scanner that misreads a signature therefore breaks the build rather than excusing the wrong
lines.

*A remembered lambda's arms, on body lines.* A lambda literal in a composable body is cached, and the cache's test — the
`$changed` mask checks (read through the compiler's `$dirty` copy) and `Composer.changed`/`changedInstance`, feeding one
stored boolean — takes its other arms only on a recomposition, which no screen test performs. The gate reads the shape
from the bytecode and allows the line at most that shape's instructions and two arms per jump; any more fails. Because
the allowance is an upper bound, it is withheld from a line that also holds a user branch, or code of another method the
report does not list as run in full. Kover leaves a lambda whose body sits on its caller's line out of its method list
while counting that body in the line (measured 2026-10-08), so **a lambda's body goes on its own line** — there an unrun
body is a miss of its own. The gate's failure says so.
The compiler's trace guard, `if (isTraceInProgress()) traceEventEnd()`, shares a composable's last body line (a
`return remember(…) { … }` included); Kover filters it, so it is not counted as that line's user branch — recognised
exactly, an `ifeq` on `isTraceInProgress` skipping only the trace call. A branch someone writes on it stays theirs.

*The dead arm of an exhaustive `when`, on body lines.* Kotlin ends a `when` over a sealed or enum subject with a
throw no value reaches (`throwNoWhenBranchMatchedException(subject)`); inside a composable the compiler wraps it in a
replace group. Kover reports the group calls missed, and a conditional jump into the block (a sealed `when`'s last `is`
arm). The allowance is exact: those instructions, and one arm per such jump. A word-picking `when` is not left to this
rule but restructured: a plain mapping function chooses (testable with no Compose) and the composable renders once —
`:ui:screens`' `Phrase`.

*The same dead arm outside a composable, until Kover filters it.* Kover filters the throw Kotlin wrote before 2.5 and
not yet the call 2.5 writes, so the gate recognises the block in the bytecode: the subject's load, boxed where the call
needs an object, straight into the call, entered only by a `when`'s jumps or switch. It excuses what Kover counts there —
the block's instructions on the line that leads into it, and one branch per conditional jump. Every other arm of the
`when` is judged as ever. Once a Kover filters the block, the task prints no "dead when arm" any more and the shape goes
(`PENDING_CLEANUPS.md`).

*kotlinx-serialization's zero-mask missing-field check.* In a `@Serializable` class whose every field has a default,
the plugin's deserialization constructor still opens with `if ((0 & seen) != 0) throwMissingFieldException(…)`: the
required-field mask is the constant 0, so no document can take that branch. It is recognised in the **bytecode** — a
constructor taking a `SerializationConstructorMarker` whose code opens `iconst_0; iload_1; iand; ifeq` and whose
skipped block ends in the plugin's throw — and only that block's instructions and its one branch are excused, on the
class's header line; whatever else the line misses still fails. A class with a required field has a non-zero mask,
and is never excused: its check is real, and a test that leaves the field out reaches it. The task prints each site.

The gate also
refuses a report whose per-line counts do not add up to its own totals, so a Kover upgrade that moves the counts fails
loudly instead of passing vacuously. Logic: `build-logic`'s `CoverageZero` (the report's judgement), `ComposeGlue` and
`ComposableDeclarations` (Compose's glue and the declarations it is checked against), `SerializationGlue`,
`InvalidProgramStateGlue` and `DeadWhenArmGlue` (the other shapes), over `Bytecode` (tested by
`CoverageZeroTest`, `ComposeGlueTest`, `DeadWhenArmGlueTest` and `TailCallTraceTest`, which the root `check` runs).

**Inline functions need no exemption.** Kover credits inlined execution back to the inline function's own source
lines; an uncovered inline helper is untested, not unmeasurable. An inline body with many branches is still awkward to
measure — the branches a test reaches through one copy were not credited together with another copy's (measured
2026-10-08) — so keep such decisions in an ordinary function the inline one calls.

**Credit: `alsoCoveredBy`, and only where a placement rule put the tests elsewhere.**
- A module's own tests always count. Another module's count only through its block's `alsoCoveredBy`, which merges
  that module's coverage data (Kover's `kover` dependency) — never its classes. The modules whose tests cover others
  apply Kover themselves: `:adapter:generic:mock`, `:test:data`, `:test:integration`.
- Unit placement: `:core:ports` is also covered by `:adapter:generic:mock` and `:test:data`, the data, application and
  query layers by `:test:data`, and `:ui:components` and `:core:presentation` by `:ui:screens`.
- **The wiring**: the composition modules, `:core:entrypoints` and `:app:jvm` are also covered by
  `:test:integration`. `docs/architecture.md`, "Composition and shells", says the wiring graph is not unit-tested and IS
  smoke-tested by the integration surface, so for these the integration tests are the tests written for the code. The
  entry points join them for the same reason (and, like the process's and the extension's composition, are covered by
  `:test:data` too, whose suites drive the metric-report entry point and the extension's): each orders its trigger's
  steps and decides nothing (the `entrypoints` tier and `EntryPointShape`), and the integration surface delivers every
  trigger from the operating system's side, which is exactly what they are for. The suite covers no other module's unit
  measurement: a thick integration suite cannot stand in for a thin unit suite — which is why what it covers of the
  rest is a measurement of its own (`integration`), judged apart. What integration reaches in the wiring is
  construction and connection only: it holds no decision (`CompositionIsWiringTest`; `detektAppShell` for `:app:jvm`),
  so every branch the graph needs is a unit-tested layer's, and the JVM root composes through the same device bundles
  (`AppDevicePorts`, `ExtensionDevicePorts`) the phone's roots do.
- A `:core:*` block names its covering modules as STRINGS, and that is no edge: the plugin adds the `kover` dependency,
  so the build file declares no `project(…)` outside its layer's law (`ModuleSetTest`, which reads exactly those), and
  the module graph leaves `kover*` configurations out. The covered module is where the measurement is merged, so the
  name stands in its block — not in the covering module's file, which would have to reach into another module's
  configurations.

**Declaring nothing**: the test modules (`:test:*`; the mocks and `:app:desktop` declare a skip, as test equipment), the
non-JVM shells (`:app:ios`, `:app:ios:extension`, `:app:android`) and the iOS/Android adapters, which Kover cannot see
(it is JVM-only) and which the port contracts hold to clause completeness instead (`docs/contracts.md`, "Ports and
contracts").

Decision record: `changes/archive/2026-08-28-add-coverage-bounds`, **partly superseded** by this section. D1 (Kover's
default engine), D3 (`INSTRUCTION` and `BRANCH`, never `LINE`) and D5a (credit follows placement) stand. D2 (aggregate
+ package-floor percentages) gives way to the own-`report.xml` gate — the very alternative D2 deferred — for every
module, with no floor. D4 stands except that integration now covers the wiring modules and the entry points, and has a
measurement of its own. D5 (the composition unbounded) does not hold: it rested on Kover crediting per project and the
composition sharing one with the core, and the composition has modules of its own, so it is measured. D6 (seed at
`floor(measured)`) gives way to zero.

## The build

Every piece of build logic lives in `build-logic/`, an included build: the convention plugins and their tasks
(`src/`), and the project's detekt rules (`detekt-rules/`, a library the detekt tasks load by coordinate). The root
build file holds only the dependency-analysis classpath force (`buildscript`) and its `plugins { }` block: every
plugin `apply false`, so each module shares one classloader per plugin, and `snapsync.conventions`.
`DeletionLedgerTest` fails on any other top-level statement there.

`snapsync.conventions` (`ConventionsPlugin`) is what every module has the day it is included, configured from the
root so no module opts in: warnings as errors, FULL test failures, the derived `iosPlatformTest`, the iOS test
compiles off a Mac, the Kotlin/Native backend threads, dependency-analysis, and the build logic's own tests on
`check`. It applies the root's other plugins:
- `snapsync.quality` — every detekt task: the shell proof and the tiers ("Complexity ceilings (fall only)"). The build
  logic itself is in the `buildscripts` tier, its tests in `tests`;
- `snapsync.archive-names` — archive names from the module path;
- `snapsync.coverage` — every module's `coverage { }` ("Coverage");
- `snapsync.diagrams` — the diagrams (below).

The plugins a module applies itself, by what it is: `snapsync.targets` / `snapsync.layer` / `snapsync.android` (the
targets a layer may compile for), `snapsync.wire`, `snapsync.native-strings`, `snapsync.rig`, `snapsync.sentry-cocoa`
(the framework a simulator test links), and the rest under `build-logic/src`. A task that needs a library the build
itself must not load runs it in a Gradle worker with classloader isolation, the library `compileOnly` in build-logic
(`snapsync.wire`'s generator).

### Generated files are written by the build

A file generated from the repository and committed — so it reads on GitHub, and so Xcode, which runs no Gradle, can
use it — is written by `./gradlew build`, by the build-logic task that owns it, only when its text changed. The task
says so (`rewrote <path>: commit it`). Those files are:
- the diagrams under `architecture/`;
- the OS-shown strings (`nativeStrings`; `docs/ui.md`, "Localization").

There is no freshness test per generator. One check after the build, in `ci.yml`'s `build` job and in `/ship`'s
local gate, asserts the whole working tree is clean (`git status --porcelain`, untracked files included). So a stale
file, a generator that is not deterministic, a new output nobody committed, or a test that leaves a file behind all
fail the same way, with the fix named: run `./gradlew build` and commit what it wrote. A generator is
byte-deterministic for that reason: code-point order, `\n`, UTF-8, no timestamp, no absolute path.

### Diagrams

`architecture/` is **generated, never drawn**: Mermaid-in-Markdown and tables, written by `snapsync.diagrams`
(`architectureDiagrams`, part of `build`).

| file | what |
|---|---|
| `modules.md` | the module graph, from the Gradle project model read at configuration time: every `project(…)` dependency of every configuration, each module in the subgraph of its top-level directory. `kover*` is excluded, and the file header says so |
| `ports.md` | every port — an interface of `:core:ports` extending the `Port` marker, directly or through another port — and every production class implementing it, by module, the mocks in their own column. An implementation counts where its file imports the port by name; implementing a port implements its super-ports. A scan that finds no port fails |

- No other diagram is kept. The layers ARE the module graph. The composition's graph classes read plainly
  (`docs/patterns.md`). What happens on each trigger is `entrypoints/`' files, read top to bottom. Which contract
  clauses prove a port is the port grid's (`docs/contracts.md`, "The port grid").
