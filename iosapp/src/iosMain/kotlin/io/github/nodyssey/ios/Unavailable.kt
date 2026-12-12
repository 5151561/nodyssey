package io.github.nodyssey.ios

import io.github.nodyssey.data.update.AppUpdateRepository
import io.github.plaza.core.update.ApkInstaller
import io.github.plaza.core.update.AppRelease
import io.github.plaza.core.update.AppUpdateState
import io.github.plaza.core.update.InstallOutcome
import io.github.plaza.core.update.ReleaseNote
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// iOS uses App Store updates. Keep the Android update actions in AppContainer safe to call.

/** There is no sideloading here, and no screen asks: `rememberInstallPermissionRequest` draws nothing. */
internal object NoApkInstaller : ApkInstaller {
    override fun canInstallPackages(): Boolean = false

    override suspend fun install(apkPath: String): Boolean = false
}

/**
 * 应用内更新 as this platform has it: it does not.
 *
 * Not a stub for something later. The Android app checks GitHub Releases because it is distributed as
 * an APK and nothing else would tell a user a new one exists; an iOS build arrives through the App
 * Store or TestFlight, both of which own that job and neither of which an app is allowed to bypass.
 * A permanently idle state is the honest answer, and every screen already draws it — it is the same
 * state the Android app is in for the whole of a launch where nothing newer was published.
 */
internal object NoAppUpdates : AppUpdateRepository {
    override val state: StateFlow<AppUpdateState> = MutableStateFlow(AppUpdateState())

    override val launchReminder: StateFlow<AppRelease?> = MutableStateFlow(null)

    override fun check(force: Boolean) = Unit

    override fun checkOnLaunch() = Unit

    override fun acceptLaunchReminder() = Unit

    override fun postponeLaunchReminder() = Unit

    override fun download() = Unit

    override fun cancelDownload() = Unit

    override suspend fun releaseNotes(force: Boolean): List<ReleaseNote> = emptyList()

    override fun onInstallOutcome(outcome: InstallOutcome) = Unit
}
