// `:adapter:generic:sentry` (`docs/architecture.md`, "Adapters"): the crash-reporting seat of BOTH platforms — the
// `CrashReporter` port over the Sentry KMP SDK. One module rather than a copy per
// platform, because the translation is where "nothing unshaped leaves" is enforced and two copies would drift. It
// reads no platform API: every fact of the build arrives in `CrashOptions`.
//
// Its contract bindings are platform-bound tests only — `iosTest` on the simulator, `androidDeviceTest` on the
// emulator — and it has no `commonTest` (a module with device tests declares none, `snapsync.android`). The wire
// parsing both bindings share is one source directory compiled into each.

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // The `android` target (`docs/architecture.md`, "The core and its layers").
    id("snapsync.android")
    // The sentry-cocoa framework this module's simulator test executable links.
    id("snapsync.sentry-cocoa")
}

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            // The crash channel's vocabulary and the shaping it applies (`domain/crash`).
            api(project(":core:domain"))
            api(project(":core:ports"))
            // sentry-cocoa itself is provided at EXECUTABLE link time — by SPM in iosApp.xcodeproj for the app/appex
            // (the exported frameworks are static, so Gradle's libtool "link" needs no Sentry symbols), and by
            // `snapsync.sentry-cocoa` for this module's own simulator test binary. On Android it brings sentry-android,
            // WITHOUT its native-crash module: SnapSync ships no native code, the module adds native libraries per ABI,
            // and its frames would need native symbol files no build produces.
            implementation(libs.sentry.kmp.get().toString()) {
                exclude(group = "io.sentry", module = "sentry-android-ndk")
            }
        }
        iosTest {
            kotlin.srcDir("src/wireTest/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(project(":test:contracts"))
                // The process-death clause's roads to the end of a process: the runtime's, and `objcBoundary`'s.
                implementation(project(":core:scheduling"))
                implementation(project(":adapter:ios:ext-safe"))
                implementation(libs.kotlinx.serialization.json)
            }
        }
        getByName("androidDeviceTest") {
            kotlin.srcDir("src/wireTest/kotlin")
            dependencies {
                implementation(project(":test:contracts"))
                // The process-death clause's roads to the end of a process: the runtime's.
                implementation(project(":core:scheduling"))
                // …composed as a shipped build composes it (`NoEntryEvents`).
                implementation(project(":adapter:generic:app"))
                implementation(libs.kotlinx.serialization.json)
            }
        }
    }
}
