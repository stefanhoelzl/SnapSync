plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // The allowed targets, declared once (`docs/architecture.md`, "The core and its layers").
    id("snapsync.targets")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
    // The text the OS shows outside the screens, generated from this module's strings (`docs/architecture.md`,
    // "Localization").
    id("snapsync.native-strings")
}

kotlin {
    jvm {
        testRuns["test"].executionTask.configure {
            // Skiko loads native libs via a restricted method; future JDKs block it by default.
            jvmArgs("--enable-native-access=ALL-UNNAMED")
            // Compose's test renderer draws offscreen; headless skips AWT's display probe so the
            // tests need no X server on Linux (no Xvfb, no stale-lock hang).
            jvmArgs("-Djava.awt.headless=true")
            // One locale for every run (`docs/architecture.md`, "Localization"): the strings resolve to the base
            // language and a date reads as en-GB writes it, whatever machine runs the suite.
            jvmArgs("-Duser.language=en", "-Duser.country=GB")
            // Two JVMs: the suite's time sits evenly across a few screen classes, so a second fork halves it while
            // each fork pays Compose's start once (75–97 s in one, 56–59 s in two, 2026-10-13).
            maxParallelForks = 2
        }
    }
    sourceSets {
        commonMain.dependencies {
            // The screen's vocabulary — what it draws (`UiState`) and what a tap means (`UiIntent`). Never the domain:
            // presentation maps the domain into these, and a screen draws only what it is given.
            api(project(":ui:state"))
            implementation(project(":ui:components"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.components.resources)
        }
        // The screen tests live in commonTest, which CI runs on the JVM only (`build`; offscreen —
        // see the jvm block above). The simulator runs platform-bound tests only (`docs/testing.md`,
        // "Where each test runs"), so this suite never sees the Compose backend iOS renders these
        // screens through; only the simulator app's runs (journeys, screenshots) render that one.
        commonTest.dependencies {
            // Fixture ids: `testEventId("E1")`.
            implementation(project(":test:ids"))
            implementation(kotlin("test"))
            // The multiplatform `runComposeUiTest` API (no JUnit4 rule — that artifact is JVM-only).
            implementation(libs.compose.ui.test)
            // The real container the screen is clicked over where a test asserts the container's answer to a tap — the
            // tap → intent table (`HostStatusActionsTest`) and the create form (`CreateFlowTest`). A test edge only:
            // the screens' own code sees no presentation.
            implementation(project(":core:presentation"))
            implementation(project(":core:query"))
            implementation(project(":core:domain"))
            implementation(project(":core:format"))
            implementation(libs.orbit.core)
            // `@Verifies`: a requirement only a drawn screen shows is claimed here, by the test that draws it.
            implementation(project(":test:verifies"))
        }
        jvmTest.dependencies {
            // The JVM's real date formatting (`JvmDateFormatting`), the one the screen tests render through: a date
            // is asserted as en-GB writes it, and how it reads is the platform's, behind the `DateFormatting` port.
            implementation(project(":adapter:generic:app"))
            // Skiko's desktop native binaries — the JVM renderer the offscreen scene draws into.
            implementation(compose.desktop.currentOs)
        }
    }
}

// The module's strings (`docs/architecture.md`, "Localization"): `src/commonMain/composeResources/values/`
// is the base language, `values-<lang>/` a translation. The generated `Res` is public only so tests can name the
// words a screen shows (`:adapter:android`'s Ui contract binding taps the real screen by them); production code passes
// a screen its state, never borrows its words.
compose.resources {
    packageOfResClass = "app.snapsync.ui.resources"
    publicResClass = true
}

// The languages the app ships (`docs/architecture.md`, "Localization"): the first is the base, in `values/`. Adding
// one is a `values-<lang>/strings.xml` in BOTH UI modules plus its tag here, and its store locale with a
// `metadata/{listing,screenshots}/<store-locale>.json` (the store pages speak the same languages); `./gradlew
// nativeStrings` then writes what each OS needs to offer it, and fails while any of these disagree.
nativeStrings {
    locales.set(listOf("en", "de"))
    storeLocales.set(mapOf("en" to "en-US", "de" to "de-DE"))
    otherResources.add(rootProject.file("ui/components/src/commonMain/composeResources"))
}

// Coverage (`docs/architecture.md`, "Coverage").
coverage {
    skipped(
        "Compose Resources' generated `Res` accessors, one per string: measuring them would hold the module to " +
            "which strings a test reads",
        packages = listOf("app.snapsync.ui.resources"),
    )
    unit()
    integration { skipped("Compose: the suite stays at the intent level; its own Compose tests cover it") }
}
