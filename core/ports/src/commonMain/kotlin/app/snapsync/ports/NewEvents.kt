package app.snapsync.ports

/** How the events a build creates are stored: a fact of the build ([BuildInfo.newEvents]), like its version. */
enum class NewEvents { PLAIN, ENCRYPTED }
