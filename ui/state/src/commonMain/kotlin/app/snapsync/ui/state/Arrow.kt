package app.snapsync.ui.state

/**
 * A sync direction arrow's render state: absent, shown-idle, or shown-and-animating. Shown tracks completeness (work
 * remains), pulsing tracks live activity — each arrow derives from its own counts alone. The one declaration both
 * `:core:presentation` (`SyncHealth.Syncing`) and `:ui:components` (`AppSyncStatus.Syncing`) render from, so the two
 * can never drift — presentation is Compose-free and components is presentation-free, so `:ui:state` is the one
 * module both name.
 */
enum class Arrow { HIDDEN, STATIC, PULSING }
