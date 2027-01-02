plugins {
    // A core layer (`snapsync.layer`): targets, the shared test dependencies.
    id("snapsync.layer")
    // `UiState` is `@Serializable` so the dev/test control channel can serve the REAL reduced state
    // rather than a hand-written mirror of it (`:test:rig`). Annotations only — the encoder is
    // compiler-generated, so there is no projection that could drift from what the screen renders,
    // which is what lets the rig hold no tests. A rig-side DTO was the alternative and was rejected
    // for exactly that reason.
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        // The core's `presentation` layer (`docs/architecture.md`, "The core and its layers"): the UI-state
        // reduction, over the domain's vocabulary and the query layer's state. Every edge is `implementation()` — a
        // consumer that needs Orbit or kotlinx-datetime declares it, rather than receiving it from here.
        commonMain.dependencies {
            implementation(project(":core:domain"))
            implementation(project(":core:query"))
            // The command door's entry points (`UserCommand`): fired, never awaited.
            implementation(project(":core:inbound"))
            // The screen's vocabulary this layer reduces into (`UiState`) and hears (`UiIntent`).
            implementation(project(":ui:state"))
            implementation(libs.orbit.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.coroutines.core)
            // `@Serializable` on the reduction's own serializable types (see the plugin note above).
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            // Fixture ids: `testEventId("E1")`.
            implementation(project(":test:ids"))
            implementation(libs.orbit.test)
            // `@Verifies`: a scenario the presentation layer's own state decides (the create form's draft) is claimed
            // here, by the test that reduces it.
            implementation(project(":test:verifies"))
        }
    }
}

// Coverage (`docs/architecture.md`, "Coverage").
coverage {
    unit(alsoCoveredBy = listOf(":ui:screens"))
    integration() // at the goal
}
