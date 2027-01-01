package app.snapsync.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * No component of the merged app starts before the device's first unlock: the `ProcessInfo` adapter answers protected
 * data available on that ground, so a library update that brings a direct-boot-aware component back must fail the build
 * rather than make that answer untrue.
 */
abstract class DirectBootTask : DefaultTask() {
    /** The merged manifest of the release, every library's components in it. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun judge() {
        val aware = DirectBoot.aware(manifest.get().asFile.readText())
        check(aware.isEmpty()) {
            "the merged manifest declares direct-boot-aware components; declare each otherwise in " +
                "AndroidManifest.xml:\n  " +
                aware.joinToString("\n  ")
        }
    }
}

object DirectBoot {
    private val TAG = Regex("""<(\w+)\b[^>]*>""")
    private val NAME = Regex("""android:name="([^"]+)"""")

    /** The components of [manifest] that start before the first unlock, each as `<tag> <class>`. */
    fun aware(manifest: String): List<String> = TAG.findAll(manifest)
        .filter { """android:directBootAware="true"""" in it.value }
        .map { "${it.groupValues[1]} ${NAME.find(it.value)?.groupValues?.get(1) ?: "(unnamed)"}" }
        .toList()
}
