package io.github.plaza.core

/**
 * The installed build's own version, and what it calls itself.
 *
 * Read through `PackageManager` rather than `BuildConfig` — see [readAppVersion], which is where
 * that argument and the platform call both live.
 */
data class AppVersion(
    val name: String,
    val code: Long,
    /**
     * The app's own displayed name — "Nodyssey", or "Nodyssey·D" for a debug build.
     *
     * Here rather than in the string resources because the debug suffix is a *build* fact: on
     * Android it is a build-type override of `app_name`, which the launcher and the task switcher
     * read. Compose resources have no build types, so screens use the platform label too.
     */
    val label: String = "",
)
