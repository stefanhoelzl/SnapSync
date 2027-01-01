package app.snapsync.data.process

import app.snapsync.domain.report.Platform
import app.snapsync.ports.AppPlatform
import app.snapsync.ports.BuildInfo

/** The platform a build is for, in the domain's words. */
internal object RunningPlatform {
    fun of(build: BuildInfo): Platform = when (build.platform) {
        AppPlatform.IOS -> Platform.IOS
        AppPlatform.ANDROID -> Platform.ANDROID
    }
}
