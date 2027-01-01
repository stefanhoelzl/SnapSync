plugins {
    alias(libs.plugins.kotlin.jvm)
    application
    // `fetchMotionPhotos`, the journeys' Android motion photos.
    id("snapsync.journey-fixtures")
}

// `:test:journeys` — the device runs of the `journeys (ios|android)` CI jobs (`docs/testing.md`, "All-real journeys are
// the contracts' safety net"): the program that runs them, and the journeys it runs.
//
// - `main`: the program — `journeys <command>` — over the typed client (`:test:client`). Run as a bare JVM from its
//   installed start script, never by Gradle: a Gradle daemon and a test JVM beside the live simulator pushed the 7 GB
//   macOS runner into swap, and the app missed its 5 s HTTP timeout on a request the backend had answered in 132 ms
//   (run 36173548419; decision record `changes/archive/2026-09-25-one-simulator-journeys`, D5).
// - `journeys`: the all-real journeys — A, the rig build of the app on ONE simulator or emulator; the real backend,
//   served locally; the second member played over the backend's public HTTP surface (`Member`) — and the entry point
//   that runs them in the program's own JVM through JUnit. Compiled by `build`, run only by the program.
// - `test`: the program's own tests, run by `build`.
//
// Install it with the app's `-Psnapsync.deployment` (`local`), in the same Gradle call as the app, as
// `scripts/journeys-build` does: the journeys read A's invite with the link origin `:core:model` generates from the
// deployment, and a program installed for another one cannot decode the invite the app shares.
//
// Support group (`docs/architecture.md`, "The module set: three groups"): it links into no
// shipped-format binary.
kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
}

val journeys: SourceSet = sourceSets.create("journeys") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[journeys.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[journeys.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

dependencies {
    implementation(project(":test:client"))
    implementation(libs.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    "journeysImplementation"(project(":test:control"))
    "journeysImplementation"(project(":core:domain"))
    // An invite link's text and an event key's: the codecs the app shares them in.
    "journeysImplementation"(project(":core:format"))
    // The version header's one name, generated from `api/openapi.yaml`.
    "journeysImplementation"(project(":core:wire"))
    "journeysImplementation"(project(":ui:state"))
    "journeysImplementation"(project(":core:presentation"))
    "journeysImplementation"(libs.kotlinx.datetime)
    "journeysImplementation"(kotlin("test-junit"))
    "journeysImplementation"(libs.ktor.client.cio)
    // The member attests as a device does, with the software key the local backend's `any` trust accepts.
    "journeysImplementation"(project(":test:contracts"))
    "journeysImplementation"(project(":core:ports"))
    "journeysImplementation"(project(":adapter:generic:app"))

    testImplementation(kotlin("test"))
}

// The journeys' Android motion photos, fetched. (The iPhone Live Photo is our own capture, committed under `moving/`.)
journeys.resources.srcDir(tasks.named("fetchMotionPhotos"))

// The program's start script runs the JOURNEYS' classpath: the journeys run in the program's own JVM, so no second
// JVM sits beside the simulator, while `main` itself compiles against no test framework. 512 MB, as the bare `java`
// the journeys ran in before.
val journeysJar = tasks.register<Jar>("journeysJar") {
    archiveClassifier.set("journeys")
    from(journeys.output)
}
application {
    applicationName = "journeys"
    mainClass = "app.snapsync.journeys.MainKt"
    applicationDefaultJvmArgs = listOf("-Xmx512m")
}
val journeysRuntime = configurations[journeys.runtimeClasspathConfigurationName]
// The program runs on the build's own JDK: the classes are its bytecode, which the machine's default `java` may be too
// old to load. The install is this machine's, never shipped, so the path is baked in (as `rig`'s is).
val toolchainHome = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(libs.versions.jdk.get()) }
    .map { it.metadata.installationPath.asFile.absolutePath }
tasks.startScripts {
    classpath = files(tasks.jar, journeysJar) + journeysRuntime
    inputs.property("toolchainHome", toolchainHome)
    doLast {
        val home = toolchainHome.get()
        unixScript.writeText(unixScript.readText().replaceFirst("\n", "\nJAVA_HOME='$home'\n"))
    }
}
distributions.main {
    contents {
        from(journeysJar) { into("lib") }
        from(journeysRuntime) { into("lib") }
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
}
// Installed on demand (`installDist`), never archived: `build` compiles the journeys, but needs no zip of the program.
tasks.distZip { enabled = false }
tasks.distTar { enabled = false }
tasks.named("check") { dependsOn(tasks.named(journeys.getCompileTaskName("kotlin"))) }

tasks.test {
    // JUnit 4, as the journeys run: the contracts module (on their path) binds kotlin-test to JUnit 4 in its main code.
    useJUnit()
}
