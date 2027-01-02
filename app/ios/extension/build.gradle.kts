import app.snapsync.buildlogic.rigEnabled

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // The rig switch, `rigEnabled` (`-Psnapsync.rig=true`).
    id("snapsync.rig")
}

kotlin {
    // Lean background-upload extension core: the core's upload layers + the extension-safe adapters, no Compose/UI,
    // so the extension binary stays small. Each target exposes a static framework "SnapSyncUploadKit" that the Xcode
    // app-extension target links — separate from the app's "SnapSyncKit", so the two process binaries never both
    // statically pull the core into one image.
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "SnapSyncUploadKit"
            isStatic = true
        }
    }

    // This module has NO test sources, by rule: `:app:*` is wiring-only and untested
    // (`app/ios/AGENTS.md`); an adapter's test sits beside the adapter, in `:adapter:ios:ext-safe`.
    //
    // So it carries no Sentry test-link provisioning. With no test sources Kotlin/Native reports
    // `compileTestKotlinIosSimulatorArm64` and `linkDebugTestIosSimulatorArm64` as NO-SOURCE and skips
    // `iosSimulatorArm64Test` outright — it does NOT link an empty test.kexe — so the `-F`/`-rpath` for Sentry and
    // `commonTest` dependencies would serve nothing (verified on a macOS-26 runner, 2026-08-09).

    // The entry port the root's composition registers on (`extensionHost()`) comes from ONE of two
    // directories (`docs/architecture.md`, "Platform, runtime identity and containment").
    // Without `-Psnapsync.rig=true`: `src/entries`, the adapter itself. With it: `:test:rig`'s
    // `src/ext-hook`, the adapter decorated so a port-contract run requested through the App Group takes
    // the place of a cycle. Exactly one is on the compile path, so a production extension carries no route to a
    // contract run — and the rig's wrapper reaches only `:adapter:ios:ext-safe`'s rig source set, which that
    // module compiles under the same property.

    sourceSets {
        iosMain {
            kotlin.srcDir(if (rigEnabled) "../../../test/rig/src/ext-hook/kotlin" else "src/entries/kotlin")
        }
        commonMain.dependencies {
            api(project(":core:ports"))
            api(project(":core:inbound"))
            // The extension's own composition (`docs/architecture.md`, "Composition and shells") and the process ports
            // it is built over — the root links no other composition (`ExtensionSafetyTest`).
            api(project(":core:composition:extension"))
            api(project(":core:composition:process"))
            // The extension-safe iOS adapters implement their ports and UploadExtensionRoot composes them.
            // The extension framework's contents are decided by linkage: the extension-safe iOS adapters
            // (:adapter:ios:ext-safe — the library reader, the SQLite `Databases` adapter, the Keychain store, the
            // Darwin client, the device-log writers) over the platform-free technology impls (:adapter:generic:app —
            // the Ktor clients).
            implementation(project(":adapter:generic:app"))
            implementation(project(":adapter:ios:ext-safe"))
            // The crash-reporting seat both platforms share.
            implementation(project(":adapter:generic:sentry"))
            // The rig's extension hook reads the launch-time adapters and composes its mocks
            // (`docs/control-channel.md`, "Launch-time adapters") — only under the same switch as its source directory,
            // never in a shipped extension (`MockContainmentTest`).
            if (rigEnabled) implementation(project(":test:launch-adapters"))
            // Ktor core for the backend calls a cycle makes itself (the Darwin client comes from
            // :adapter:ios:ext-safe); the byte uploads are the OS's job, not Ktor's.
            implementation(libs.ktor.client.core)
            implementation(libs.coroutines.core)
        }
        // No commonTest block: see the note above — this module has no test sources by rule.
    }
}
