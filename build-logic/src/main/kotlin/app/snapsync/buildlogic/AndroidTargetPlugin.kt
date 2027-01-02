package app.snapsync.buildlogic

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Named
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * The `android` target, declared once (`docs/architecture.md`, "The core and its layers"): every
 * multiplatform module the Android app links compiles for it — the core and `:ui:*` modules through [TargetsPlugin],
 * which applies this, and the modules that declare their own `jvm`/iOS list (`:adapter:generic:*`, the rig and what it
 * links) by applying this plugin beside it. A module declares no Android configuration of its own.
 *
 * Every value comes from `libs.versions.toml`: the SDK levels, and the bytecode the compilation emits — lowered from
 * the toolchain's `jdk` to `android-jvmTarget`, because D8 dexes it and the Android runtime runs it; the toolchain that
 * compiles it stays the one every other target uses.
 *
 * A module's DEVICE tests (`src/androidDeviceTest`) are what only the platform can answer — an Android adapter's
 * contract bindings, over ART, the platform's SQLite, Keystore, MediaStore and WorkManager. `commonTest` is NOT among
 * them: the shared logic runs once, on the JVM, under `./gradlew build` (`docs/testing.md`, "Where each test runs").
 * They need an emulator, so `build` does not run them; `./gradlew androidPlatformTest` does, on the managed device
 * declared here ([MANAGED_DEVICE], booted and torn down by the Android Gradle plugin), and `connectedAndroidDeviceTest`
 * on an emulator you booted yourself. Either way the upload contract's transfer fixture is served on the host for the
 * run ([TransferFixtureService]) and handed to the tests as the `fixture` instrumentation argument.
 */
class AndroidTargetPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            project.pluginManager.apply("com.android.kotlin.multiplatform.library")
            enableLint(project)
            val versions = project.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
            fun version(name: String): String = versions.findVersion(name).get().requiredVersion
            val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
            kotlin.extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
                namespace = namespaceOf(project.path)
                compileSdk {
                    version = release(version("android-compileSdk").toInt()) {
                        minorApiLevel = version("android-compileSdkMinor").toInt()
                    }
                }
                minSdk = version("android-minSdk").toInt()
                compilerOptions.jvmTarget.set(JvmTarget.fromTarget(version("android-jvmTarget")))
                // A module with strings (`docs/ui.md`, "Localization") must package them: the KMP
                // Android library ships no resources unless asked, and the app then renders every string blank.
                val strings = listOf("src/commonMain/composeResources", "src/androidMain/res")
                if (strings.any { project.file(it).isDirectory }) androidResources.enable = true
                if (hasDeviceTests(project)) {
                    // The `test` tree names the source set `androidDeviceTest`. It would also pull in a `commonTest`,
                    // which is why a module declares device tests only where it holds no common tests (the adapters).
                    withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
                        instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                        instrumentationRunnerArguments["fixture"] =
                            TransferFixtureService.emulatorAddress(TransferFixtureService.port(project))
                        managedDevices {
                            localDevices.create(MANAGED_DEVICE) {
                                // The phone the screen tests are measured on, and the one the `snapsync-android` skill
                                // creates. The GPU mode is the root `gradle.properties`' (SwiftShader's JIT segfaults).
                                device = "Pixel 6"
                                apiLevel = version("android-targetSdk").toInt()
                                systemImageSource = "google"
                                require64Bit = true
                                testedAbi = "x86_64"
                            }
                        }
                    }
                }
            }
            // Compose Multiplatform 1.11 registers a resource copy for the device test and leaves its output unset,
            // which fails validation; no test here carries Compose resources.
            project.tasks.matching { it.name == "copyAndroidDeviceTestComposeResourcesToAndroidAssets" }
                .configureEach { enabled = false }
            if (hasDeviceTests(project)) {
                kotlin.sourceSets.named("androidDeviceTest") {
                    dependencies {
                        implementation(versions.findLibrary("androidx-test-runner").get())
                        implementation("org.jetbrains.kotlin:kotlin-test")
                    }
                }
                serveTransferFixture(project)
                // What `./gradlew androidPlatformTest` runs in each module with device tests; `android-build` in CI.
                project.tasks.register("androidPlatformTest") {
                    group = "verification"
                    description = "Runs this module's device tests on the managed emulator ($MANAGED_DEVICE)."
                    dependsOn("${MANAGED_DEVICE}AndroidDeviceTest")
                }
            }
        }
    }

    /**
     * Make this module's Android code visible to the app's lint gate (`:app:android`'s `lintRelease`, with
     * `checkDependencies`). The KMP Android library plugin publishes no lint model of its own, so without
     * `com.android.lint` the gate silently read the app's shell alone: an API above minSdk in an adapter shipped
     * (`Stream.toList()`, API 34, failed every staging sweep on the A40's Android 11 — SNAPSYNC-69).
     *
     * The app's run stays the ONLY gate: the plugin also hangs this module's own `lint` on `check`, and that pass
     * judges the module without the app's merged manifest (a permission the app declares reads as missing) while
     * re-reading what `lintRelease` already gates.
     */
    private fun enableLint(project: Project) {
        project.pluginManager.apply("com.android.lint")
        project.tasks.named("check") {
            setDependsOn(dependsOn.filterNot { it == "lint" || (it as? Named)?.name == "lint" })
        }
    }

    /** The device-test runs — on the managed device, or a connected one — start the host's transfer fixture first. */
    private fun serveTransferFixture(project: Project) {
        val fixture = TransferFixtureService.registered(project)
        val emulator = project.gradle.sharedServices.registerIfAbsent("oneEmulator", OneEmulator::class.java) {
            maxParallelUsages.set(1)
        }
        project.tasks.matching { it.name in DEVICE_TEST_TASKS }.configureEach {
            usesService(fixture)
            doFirst { fixture.get().ensureStarted() }
        }
        // One device run at a time across the whole build, whatever `org.gradle.parallel` schedules beside it: each
        // module's managed run boots an emulator of its own, and four booted at once took CI's runner down (run
        // 38326650673); a connected run shares the one emulator someone booted. Setup installs the shared image.
        project.tasks.matching { it.name in DEVICE_TEST_TASKS || it.name == "${MANAGED_DEVICE}Setup" }.configureEach {
            usesService(emulator)
        }
    }

    /** Holds nothing: a lease of one, so only one task using it runs at a time. */
    abstract class OneEmulator : BuildService<BuildServiceParameters.None>

    private companion object {

        /** The managed device `androidPlatformTest` runs the device tests on: `<name>AndroidDeviceTest`. */
        const val MANAGED_DEVICE = "pixel6"

        private val DEVICE_TEST_TASKS = setOf("connectedAndroidDeviceTest", "${MANAGED_DEVICE}AndroidDeviceTest")

        /** A device test is a platform-bound test: only a module with `src/androidDeviceTest` declares one. */
        fun hasDeviceTests(project: Project): Boolean = project.file("src/androidDeviceTest").isDirectory

        /**
         * `:adapter:generic:mock` → `app.snapsync.adapter.generic.mock`: unique per module, as an AAR's namespace must
         * be.
         */
        fun namespaceOf(path: String): String =
            "app.snapsync" + path.split(':').filter { it.isNotEmpty() }.joinToString("") { "." + it.replace('-', '_') }
    }
}
