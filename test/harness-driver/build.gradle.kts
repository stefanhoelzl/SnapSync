plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
    // `driveWorld` and `driveMirror`.
    id("snapsync.harness-driver")
}

// Test-only dev infrastructure (no spec — rationale in `Driver.kt`).
//
// Serves the desktop world harness over HTTP to a headless caller (an agent). It composes the SHIPPED
// harness root — `WorldHarnessRoot()`, or its mirror of a remote host — into an OFFSCREEN Compose scene, so
// there is no window, no X server, and no Wayland screen-capture portal prompt. Clicks go through the
// real buttons; pixels come out of the real render.
//
// This module exists rather than a `main()` in the harness modules because the harness is thin test equipment
// carrying no logic (`docs/testing.md`, "The desktop harness (`:app:desktop`)") — the HTTP surface, the command loop,
// and the ui-test dependency belong outside them.
kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
}

dependencies {
    // The harness roots this drives, in `:app:desktop`.
    implementation(project(":app:desktop"))
    implementation(libs.compose.runtime)
    // `runDesktopComposeUiTest` + `captureToImage` — an `implementation` dep (not `testImplementation`):
    // the driver is a `main()`, not a test. The offscreen Compose scene it renders into is a CPU raster
    // Skia surface, which is exactly what the ui-test artifact provides and nothing else does.
    implementation(libs.compose.ui.test.junit4)
    implementation(compose.desktop.currentOs)
}
