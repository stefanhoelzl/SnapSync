import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kover)
}
// NOT INSTRUMENTED (`docs/build.md`, "Coverage"):
// structural guards over the repository's own text. A guard passing is not evidence that the
// code it inspects is tested - measured, it adds zero incremental coverage anywhere.
//
// `disabledForAll` - note the spelling, not `disableForAll` - means this module is not instrumented,
// its coverage data is omitted from every report, and its test tasks are not triggered by report
// generation.
kover {
    currentProject {
        instrumentation {
            disabledForAll = true
        }
    }
}

// Test-only ARCHITECTURE GUARDS (`docs/architecture.md`, "The gates themselves"): structural invariants the compiler
// cannot express, enforced as ordinary tests so they run under `./gradlew build` — the canonical check.
//
// JVM-only on purpose. The guards read the repository's SOURCE TEXT, which reaches `iosMain` — Kotlin/Native
// code that has no JVM bytecode and cannot even be compiled on Linux — from a plain JVM test. That is
// precisely why a linter could not do this job: detekt has no type resolution for Kotlin/Native source
// sets, so on the one source set where every `SecItem` call lives it degrades to import-checking, and a
// fully-qualified `platform.Security.SecItemAdd(…)` call would sail past it.
//
// This module deliberately depends on NO Kotlin-parsing library either. A PSI parser does the work of
// `File.walkTopDown()` for a guard that reads only a path and its text, and not for free: it embeds a Kotlin compiler
// of its own, older than the one this project builds with. See `SourceScan`.
//
// Most guards read the repository's source and entitlements files rather than depend on a project module, so a
// guard can never be defeated by a dependency edge. The ones that need a compiled shape say why at their dependency.
kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
}

dependencies {
    testImplementation(kotlin("test"))
    // Fixture ids: `testEventId("E1")`.
    testImplementation(project(":test:ids"))
    // ProducerExclusivityTest drives the REAL ReconcileUploader and ExtensionRegistrar over the ports' mocks
    // (`docs/architecture.md`, "Steps and scheduling") — the one guard here that executes domain code rather than
    // reading source: the invariant is behavioral (no reachable sequence orphans in-flight work), which no text scan
    // can see.
    testImplementation(project(":core:domain"))
    testImplementation(project(":core:format"))
    testImplementation(project(":core:data"))
    testImplementation(project(":core:application"))
    // The generated wire (`api/openapi.yaml`): the limits and routes the client's mirrors are pinned to.
    testImplementation(project(":core:wire"))
    // The screen's vocabulary: the name cap the event-name gate pins, and the types `AppPorts` binds `Ui` to.
    testImplementation(project(":ui:state"))
    // `@Verifies`: a requirement held by the platform shells' declarations (the orientation lock, the launch window's
    // colour) is claimed by the guard that reads them.
    testImplementation(project(":test:verifies"))
    // The transitions read the membership and the grant through the data layer's repositories, built over the ports'
    // mocks.
    testImplementation(project(":core:ports"))
    testImplementation(project(":adapter:generic:mock"))
    // The composition layer's bundles `PortBundleTest` reads by reflection.
    testImplementation(project(":core:composition:process"))
    testImplementation(project(":core:composition:app"))
    testImplementation(project(":core:composition:extension"))
    // LeverFacesTest holds every operator face to its typed interface, through the interfaces' descriptors.
    testImplementation(project(":test:levers"))
    testImplementation(libs.coroutines.test)
    // The zone a `Clock` answers, which the proxy drive hands out as a real one.
    testImplementation(libs.kotlinx.datetime)
    // PortGridTest reads the ports' compiled shapes — sealed subtypes, enum entries, handler bundles — by reflection:
    // a text scan counts the generic `Reply<T>` as having no subtypes. Versioned by the Kotlin plugin.
    testImplementation(kotlin("reflect"))
    // ClauseCoversTest and ContractCoverageTest load every port contract as a VALUE: a clause's id may be computed and
    // its declared cells are rendered by the contracts' own common code, which a source scan cannot see.
    // Its JVM variant carries kotlin-test's JUnit 4 framework for the bindings' tests; this module runs JUnit 5.
    testImplementation(project(":test:contracts")) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-test-junit")
    }
    // The per-adapter gate reads the production code's compiled classes, as the coverage-zero gate in build-logic does:
    // ASM for the bytecode and the sources of each value a cast takes, Kotlin's metadata for what bytecode erases (a
    // suspend function's declared answer). Versioned by ASM's pin and by the Kotlin plugin.
    testImplementation(libs.asm.tree)
    testImplementation(libs.asm.analysis)
    testImplementation(libs.kotlin.metadata.jvm)
}

// The per-adapter gate's subject (`docs/contracts.md`, "Every adapter is covered"): every production module's compiled
// code, per target — JVM and Android classes, iOS klibs. Production is derived, never listed: every module but the
// test-only ones (`:test:*`), the mocks, and the desktop harness, which is test equipment. A module that
// gains a target is read the day it does. Resolved when the task graph is built, so every project has registered
// its tasks by then.
val codeModules = rootProject.subprojects.filter { p ->
    p.buildFile.exists() && !p.path.startsWith(":test:") &&
        p.path != ":adapter:generic:mock" && p.path != ":app:desktop"
}
val compiledCode = mapOf(
    "jvm" to listOf("compileKotlinJvm", "compileKotlin"),
    "android" to listOf("compileAndroidMain", "compileReleaseKotlin"),
    "iosArm64" to listOf("compileKotlinIosArm64"),
    "iosSimulatorArm64" to listOf("compileKotlinIosSimulatorArm64"),
).mapValues { (_, names) ->
    val compilations = provider { codeModules.flatMap { p -> names.mapNotNull { p.tasks.findByName(it) } } }
    files(
        provider {
            compilations.get().map { task ->
                when (task) {
                    is KotlinNativeCompile -> task.outputFile
                    is KotlinJvmCompile -> task.destinationDirectory
                    else -> error("${task.path} is neither a JVM nor a native Kotlin compilation")
                }
            }
        },
    ).builtBy(compilations)
}

// What the guards read of the repository, by its path from the root. `SourceScan` is their only way to a file and
// refuses one no pattern here covers: a guard whose subject is undeclared leaves this task UP-TO-DATE while that
// subject changes, which is a guard that fails open.
val guardedSources = listOf(
    "**/*.kt",
    "**/*.kts",
    // The backend's and the web pages' sources: the `@Verifies` comments, and the lists pinned to the client's.
    "**/*.ts",
    "**/*.astro",
    "**/*.mjs",
    // The Swift shells, which nothing in the Kotlin toolchain parses, and what signs and configures them.
    "iosApp/**/*.swift",
    "iosApp/**/*.entitlements",
    "iosApp/**/*.plist",
    "iosApp/**/*.xcconfig",
    // The Android shell's: what the OS is told before any code runs.
    "app/android/src/main/AndroidManifest.xml",
    "app/android/src/main/res/**/*.xml",
    // The deployment this build resolved (`EventLinkDomainTest`), written while the build is configured.
    "build/deployment.properties",
    // The contracts module, whose top level holds no list of exceptions (`ClauseCoversTest`), and its recordings.
    "test/contracts/**",
    // The migration chains (`MigrationPinTest`), and the files of queries that docs name (`NamesExistTest`).
    "core/data/src/commonMain/sqldelight/**/*.sqm",
    "core/data/src/commonMain/sqldelight/**/*.sq",
    "config/detekt/*.yml",
    "gradle.properties",
    // The Kotlin version fixes Apple's declared enum set too, which ships in the Kotlin/Native distribution.
    "gradle/libs.versions.toml",
    // The scripts a program replaced stay dead (`DeletionLedgerTest`), as do these three diagrams. The rest of
    // `architecture/` is another task's output.
    "scripts/**",
    "architecture/zones.md",
    "architecture/di.md",
    "architecture/.modules-inputs.txt",
    // The specs every `@Verifies` names a heading of.
    "openspec/specs/*/spec.md",
    // The runbook pointers and the skills they name (`RunbookSkillsTest`).
    ".claude/skills/*/SKILL.md",
    // What a person or an agent reads: its pointers into `docs/` and the names it uses (`DocPointersTest`,
    // `NamesExistTest`) — and the configuration, whose comments point there too.
    "docs/*.md",
    "api/README.md",
    "api/deno.json",
    "metadata/messaging.md",
    "metadata/listing/en-US.json",
    "**/AGENTS.md",
    ".ship/*.md",
    "PENDING_CLEANUPS.md",
    "settings.gradle.kts",
    "**/*.yml",
    "**/*.yaml",
    "**/*.py",
    "**/*.sh",
    "**/*.toml",
    "**/*.xml",
    "**/*.plist",
    "**/*.entitlements",
    "**/*.xcconfig",
    "**/*.properties",
)

// Other tasks' outputs, and what a package manager installed: no guard reads them, wherever they are.
val unguardedDirs =
    listOf("build", ".git", ".gradle", ".kotlin", "node_modules", ".astro", "dist", "gen", ".localstore")

// Handed to every JVM that reads the repository through `SourceScan`.
val scanProperties = mapOf(
    "snapsync.guardedSources" to guardedSources.joinToString(File.pathSeparator),
    "snapsync.unguardedDirs" to unguardedDirs.joinToString(File.pathSeparator),
)

tasks.test {
    useJUnitPlatform()
    compiledCode.forEach { (target, code) ->
        inputs.files(code).withPropertyName("compiledCode.$target").withPathSensitivity(PathSensitivity.RELATIVE)
        jvmArgumentProviders += CommandLineArgumentProvider {
            listOf("-Dsnapsync.code.$target=" + code.files.joinToString(File.pathSeparator) { it.absolutePath })
        }
    }
    inputs.files(
        fileTree(rootDir) {
            include(guardedSources)
            exclude(unguardedDirs.map { "**/$it/**" })
        },
        rootDir.resolve("build/deployment.properties"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
        .withPropertyName("guardedSources")
    systemProperties(scanProperties)
}

// `./gradlew :test:architecture:verifiesReport` — which requirements a test claims with `@Verifies`, and which none
// does (`docs/architecture.md`, "Tests verify requirements"). Non-gating and never committed: it is in no lifecycle
// task, and it reads the same text the gate does, through the gate's own parser on the test classpath.
tasks.register<JavaExec>("verifiesReport") {
    group = "verification"
    description = "Lists the requirements no test @Verifies (build/reports/verifies.md)."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.snapsync.architecture.VerifiesReportKt")
    workingDir = rootDir
    systemProperties(scanProperties)
    val out = layout.buildDirectory.file("reports/verifies.md")
    args(out.get().asFile.absolutePath)
    outputs.upToDateWhen { false }
}
