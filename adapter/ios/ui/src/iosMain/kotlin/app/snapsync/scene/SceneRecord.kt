package app.snapsync.scene

/**
 * What this **process** knows about its scenes — shared by the iOS `Lifecycle` and `Ui`
 * adapters, and touched only on the main thread (UIKit's notifications and SwiftUI's calls both arrive there).
 *
 * [everActive] is the input `UIApplication` cannot supply: it reports the current state only, and "has been active
 * at least once" is precisely what separates a background-woken process from an ordinary backgrounded one. Written
 * when the app becomes active — by the `Lifecycle` adapter before its handler runs, and by SwiftUI's own
 * `didBecomeActive` call — and never reset, because a scene once composed is kept.
 *
 * [generation] is the value SwiftUI binds to `.id(…)`: it counts **placeholders retired**, never activations, and
 * never decreases — the pure [sceneGenerationAfter] advances it as [scene] hands a scene out, the one way to get one, so
 * the count is complete by construction. It is independent of the mode handed out, so a process whose first pull is already live — Kotlin's
 * `didBecomeActive` observer ran before SwiftUI first evaluated its body — stays at `0` with a live scene, which is
 * correct: nothing needs rebuilding. An earlier revision that answered from the mode instead left a rebuild armed
 * but unfired, which the next ordinary foreground fired, blanking the screen (Bugsink SNAPSYNC-15, SNAPSYNC-24).
 */
class SceneRecord {
    var everActive: Boolean = false
        private set

    var generation: Int = SCENE_GENERATION_INITIAL
        private set

    /** The app became active. */
    fun markActive() {
        everActive = true
    }

    /**
     * The scene to install now, built by [live] or by [placeholder], and counted in [generation]. Which one the
     * platform's current application state (its raw value) and [everActive] decide ([resolveScene]). A [live] that
     * answers `null` cannot build its screen yet: the placeholder is installed instead, and counted as one, so the next
     * activation replaces it.
     */
    fun <S : Any> scene(rawApplicationState: Long, live: () -> S?, placeholder: () -> S): HandedOutScene<S> {
        val screen = when (resolveScene(appVisibilityFrom(rawApplicationState), everActive)) {
            SceneMode.Live -> live()
            SceneMode.Deferred -> null
        }
        val mode = if (screen == null) SceneMode.Deferred else SceneMode.Live
        generation = sceneGenerationAfter(generation, mode)
        return HandedOutScene(mode, screen ?: placeholder())
    }
}

/** A [scene] to install, and the [mode] it was built in — what the device log names. */
class HandedOutScene<S : Any>(val mode: SceneMode, val scene: S)
