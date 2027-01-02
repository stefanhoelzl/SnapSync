plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("snapsync.targets")
}

// `:test:ids` — the fixture ids alone (`testEventId("E1")`): what a test names an event, a device or a photo by. Its
// own module, so every test source set spells one name as one id without linking any other test support.
//
// Support group (`docs/architecture.md`, "The module set: three groups"): it links into no shipped-format binary.
kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:domain"))
        }
    }
}
