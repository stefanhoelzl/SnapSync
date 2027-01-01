plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kover)
}

// test-only (`docs/testing.md`, "Service-backed suites compose real services over port mocks"): the data layer's
// repositories and the backend's protocol run over the ports' in-memory mocks — the real secure store, transport and
// integrity doubles — and are observed at the port. `:core:data` cannot name a mock (no core module may), so its suites
// live here; their coverage is credited to it and to `:core:application` and `:core:query` (their `coverage { }`).
// jvm()+iosSimulatorArm64, commonTest only.

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
    jvm()
    iosSimulatorArm64()
    sourceSets {
        commonTest.dependencies {
            implementation(project(":core:data"))
            implementation(project(":core:application"))
            implementation(project(":core:query"))
            implementation(project(":core:domain"))
            implementation(project(":core:ports"))
            implementation(project(":core:wire"))
            implementation(project(":core:inbound"))
            implementation(project(":adapter:generic:mock"))
            // What a played report is, as the mock's operator names it (`PlayedMetricReportsTest`).
            implementation(project(":test:levers"))
            // A process's start and the upload extension's graph over the mocks (`ProcessCompositionTest`,
            // `ExtensionEntryTest`), and an entry point over its runtime (`OnBackgroundTest`).
            implementation(project(":core:scheduling"))
            implementation(project(":core:entrypoints"))
            implementation(project(":core:composition:process"))
            implementation(project(":core:composition:extension"))
            // A timestamp's text, which the store's date columns spell.
            implementation(project(":core:format"))
            // A schema as it stood at an older version (`SqlSchema.at`), for the store's migration suites.
            implementation(project(":test:contracts"))
            implementation(libs.sqldelight.runtime)
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            // The structured log's severities, read back from what a suite records.
            // `@Verifies`: a scenario only a use case can be reached with is claimed by the test that shows it.
            implementation(project(":test:verifies"))
        }
    }
}
