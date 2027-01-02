plugins {
    alias(libs.plugins.kotlin.jvm)
    // The JVM host's tests start the real backend (`liveEdge.consumedBy`, below).
    id("snapsync.live-edge")
}

// `:test:control` — what a test says over the control channel's typed client (`:test:client`;
// `docs/control-channel.md`, "The control channel (`:test:rig`, `:test:control`)"): a person's forms (`Person`), the
// behaviour DSL, `@Verifies` — and the home of the JVM host's tests.
//
// Support group (`docs/architecture.md`, "The module set: three groups"): it links into no
// shipped-format binary. JVM-only because every caller of the protocol is: a test drives the simulator app over
// HTTP from the build host exactly as it drives the JVM host.
//
// THE COMPILE BOUNDARY IS THE READ-MODEL RULE. The wire types are `:test:levers`' — the device build needs them
// without a client — and the rig declares its core dependencies `implementation()`, so none of them reaches here.
// `RigState` embeds the real `UiState`, so this module declares `:ui:state` itself, and `:core:domain` for the values
// a person's choices name. Nothing on this compile path exports the ports, the entry points or the composition, so a
// client or test naming one fails to compile: the compile boundary is the whole rule.
kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
}

dependencies {
    // The hosts' vocabulary (and, for the tests, the JVM host they start).
    api(project(":test:rig"))
    // The client (`RigClient`, `:test:client`) and the typed services it calls.
    api(project(":test:client"))
    api(project(":test:levers"))
    // `@Verifies`, which every test driving the protocol carries: its own module so a Compose test can carry it too.
    api(project(":test:verifies"))
    // `RigState.ui` is the real `UiState` (`:ui:state`), decoded by its compiler-generated serializer. A person's
    // choices name the domain's values (`Choices.direction`).
    api(project(":core:domain"))
    api(project(":ui:state"))
    api(libs.ktor.client.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coroutines.core)

    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}

// The JVM host's tests start the real backend for their `deno` half (`:test:edge`'s consumer contract).
tasks.test {
    // JUnit 4, not the platform: the contracts module (on the runtime path through the rig) binds kotlin-test to
    // JUnit 4 in its main code, and two kotlin-test framework bindings cannot coexist.
    useJUnit()
}
liveEdge.consumedBy(tasks.test)
