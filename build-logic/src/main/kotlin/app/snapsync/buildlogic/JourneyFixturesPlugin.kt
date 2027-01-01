package app.snapsync.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * `snapsync.journey-fixtures` — the journeys' Android motion photos, as `fetchMotionPhotos` fetches them: REAL camera
 * files, a Pixel 6 Pro's and a Pixel 8a's (the second carries two video tracks), Samsung One UI 5 and 6 JPEGs (their
 * videos carry sound) and a One UI 6 HEIC, from Immich's test assets. Those are AGPL-3.0, so they are FETCHED, never
 * committed: pinned to one commit, each to its SHA-256. The module adds the task's output to its resources, where they
 * are under `motionphoto/`.
 */
class JourneyFixturesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.tasks.register("fetchMotionPhotos", PinnedFilesTask::class.java) {
            description =
                "Fetches the journeys' real Android motion photos (Immich test assets, pinned by commit and SHA-256)."
            source.set("$IMMICH_ASSETS/formats")
            files.set(MOTION_PHOTOS.mapKeys { (name, _) -> "motionphoto/$name" })
            into.set(project.layout.buildDirectory.dir("journeys-fixtures"))
        }
    }

    private companion object {
        const val IMMICH_ASSETS =
            "https://raw.githubusercontent.com/immich-app/test-assets/ec56cc6c1d76c45bc9615dc6ea232470a2b0a3a1"
        val MOTION_PHOTOS = mapOf(
            "pixel-6-pro.jpg" to "4944eb4bb29ebf15dc342ab6d56399ab32efdfa78612bf08a9f53b1338c324bc",
            "pixel-8a.jpg" to "c0f8317d1c2fca83df19aa2108d4754faf70d60a1baab60f7220a5d463dad1d0",
            "samsung-one-ui-5.jpg" to "abfa7937af1c3dc2e4321dd713c7041c6871c21772d671d065b059ec07779537",
            "samsung-one-ui-6.jpg" to "d193cbfc1967b8c319569fdb3c6e0c3ec5a5ebbe4f47080e9c6a86e8c6d327b3",
            "samsung-one-ui-6.heic" to "4a604f5f28dee41565f766585ab4b29026e0031389504a0d2152a3b844a7e19c",
        )
    }
}
