package app.snapsync.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.net.URI
import java.security.MessageDigest

/**
 * Files a build uses and may not commit, fetched from [source] into [into] and each held to the SHA-256 it was pinned
 * at. A changed or missing file fails the build naming it; nothing falls back.
 */
abstract class PinnedFilesTask : DefaultTask() {
    /** The URL every file's name is appended to. */
    @get:Input
    abstract val source: Property<String>

    /** Each file's name, and its SHA-256. */
    @get:Input
    abstract val files: MapProperty<String, String>

    @get:OutputDirectory
    abstract val into: DirectoryProperty

    @TaskAction
    fun fetch() {
        val dir = into.get().asFile.apply { deleteRecursively() }
        files.get().forEach { (name, sha256) ->
            val url = "${source.get()}/$name"
            val bytes = URI(url).toURL().openStream().use { it.readBytes() }
            dir.resolve(name).apply { parentFile.mkdirs() }.writeBytes(Pinned.checked(url, bytes, sha256))
        }
    }
}

/** A download held to its pin. */
object Pinned {
    /** [bytes] as they came from [url], if they are the ones pinned at [sha256]. */
    fun checked(url: String, bytes: ByteArray, sha256: String): ByteArray {
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(actual == sha256) { "$url has SHA-256 $actual, pinned $sha256" }
        return bytes
    }
}
