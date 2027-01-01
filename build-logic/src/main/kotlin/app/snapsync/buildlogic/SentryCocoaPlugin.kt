package app.snapsync.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable
import java.net.URI

/**
 * `snapsync.sentry-cocoa` — the sentry-cocoa framework a module's SIMULATOR TEST EXECUTABLE links. The sentry-kmp klib
 * references it; SPM provides it at Xcode link time for the shipped frameworks, but Gradle links the test executables,
 * so a framework must exist for that link.
 *
 * It must be the DYNAMIC variant: the static archive's Swift objects force-load Apple's Swift compatibility shims AND
 * platform overlays (swiftCompatibility56, swiftAVFoundation, …), whose search paths only a Swift-driven link supplies
 * — two CI rounds of -L whack-a-mole (measured 2026-07-21) ended by switching to the prebuilt dylib, which has all its
 * Swift deps already bound and so propagates no FORCE_LOAD symbols to the consumer. The test binary then needs an rpath
 * to the slice at runtime (a simulator process shares the host filesystem, so the absolute build/ path is loadable).
 *
 * One module fetches it ([OWNER]); every module applying the plugin links it. Only a Mac links iOS binaries, so only
 * there does the fetch run. iosArm64 tests don't exist: device binaries are linked only by Xcode.
 */
class SentryCocoaPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val version = project.extensions.getByType(VersionCatalogsExtension::class.java)
            .named("libs").findVersion("sentry-cocoa").get().requiredVersion
        val framework = project.project(OWNER).layout.buildDirectory.dir("sentry-cocoa/$version")
        if (project.path == OWNER) {
            project.tasks.register(TASK, SentryCocoaTask::class.java) {
                this.version.set(version)
                into.set(framework)
            }
        }
        val slice = "${framework.get().asFile}/$XCFRAMEWORK/ios-arm64_x86_64-simulator"
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            project.extensions.getByType(KotlinMultiplatformExtension::class.java).targets
                .withType(KotlinNativeTarget::class.java)
                .matching { it.name == "iosSimulatorArm64" }
                .configureEach {
                    binaries.withType(TestExecutable::class.java).configureEach {
                        linkTaskProvider.configure { dependsOn("$OWNER:$TASK") }
                        linkerOpts("-F$slice", "-rpath", slice)
                    }
                }
        }
    }

    companion object {
        const val OWNER = ":adapter:generic:sentry"
        const val TASK = "provisionSentryCocoa"
        const val XCFRAMEWORK = "Sentry-Dynamic.xcframework"
    }
}

/** Fetches the release's prebuilt dynamic framework, once per version. */
abstract class SentryCocoaTask : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:OutputDirectory
    abstract val into: DirectoryProperty

    @TaskAction
    fun provision() {
        val name = SentryCocoaPlugin.XCFRAMEWORK
        val dir = into.get().asFile
        if (dir.resolve(name).exists()) return
        dir.mkdirs()
        val zip = dir.resolve("$name.zip")
        val url = "https://github.com/getsentry/sentry-cocoa/releases/download/${version.get()}/$name.zip"
        URI(url).toURL().openStream().use { input -> zip.outputStream().use { input.copyTo(it) } }
        // Symlinks inside the xcframework make java.util.zip unusable here; the tool exists wherever this runs (the
        // link itself needs Xcode).
        val unzip = ProcessBuilder("unzip", "-q", "-o", zip.absolutePath, "-d", dir.absolutePath).inheritIO().start()
        check(unzip.waitFor() == 0) { "unzip of $name failed (${unzip.exitValue()})" }
        zip.delete()
    }
}
