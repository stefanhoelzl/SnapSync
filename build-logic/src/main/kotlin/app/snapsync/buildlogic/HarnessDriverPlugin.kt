package app.snapsync.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService

/**
 * `snapsync.harness-driver` — the tasks that serve a desktop harness headlessly over HTTP: `driveWorld`, and
 * `driveMirror` of a remote host (`-Psnapsync.attach=<url>`).
 *
 * The port file is written under the module's build directory, i.e. inside this git worktree. That is what makes
 * concurrent workspaces safe: each drives its own harness on its own OS-assigned port, and the discovery path is
 * workspace-relative, so no two agents can collide on a fixed port.
 */
class HarnessDriverPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.drive(
            "driveWorld",
            "world",
            "Serve the full-stack world harness (:app:desktop:run) headlessly over HTTP.",
        )
        project.drive(
            "driveMirror",
            "mirror",
            "Serve the world harness mirroring a remote host (-Psnapsync.attach=<url>) headlessly over HTTP.",
        )
    }

    private fun Project.drive(taskName: String, harness: String, blurb: String) {
        val jdk = extensions.getByType(VersionCatalogsExtension::class.java).named("libs").findVersion("jdk").get()
        val portFile = layout.buildDirectory.file("harness-driver.port")
        val attach = providers.gradleProperty(ATTACH)
        tasks.register(taskName, JavaExec::class.java) {
            group = "harness"
            description = blurb
            mainClass.set("app.snapsync.harness.DriverKt")
            classpath = project.extensions.getByType(SourceSetContainer::class.java).getByName("main").runtimeClasspath
            // Compose Desktop's run tasks do NOT inherit kotlin { jvmToolchain(...) }; without an explicit launcher
            // they start on the Gradle JVM -> UnsupportedClassVersionError. (Same as the harness modules.)
            javaLauncher.set(
                project.extensions.getByType(JavaToolchainService::class.java).launcherFor {
                    languageVersion.set(JavaLanguageVersion.of(jdk.requiredVersion.toInt()))
                },
            )
            // Skiko loads native libs via a restricted method; future JDKs block it by default.
            jvmArgs("--enable-native-access=ALL-UNNAMED")
            // Proves the point: the scene renders with no display at all.
            jvmArgs("-Djava.awt.headless=true")
            systemProperty("harness.name", harness)
            systemProperty("harness.portFile", portFile.get().asFile.absolutePath)
            if (attach.isPresent) systemProperty(ATTACH, attach.get())
            outputs.upToDateWhen { false }
        }
    }

    private companion object {
        /** The remote host the mirror follows. */
        const val ATTACH = "snapsync.attach"
    }
}
