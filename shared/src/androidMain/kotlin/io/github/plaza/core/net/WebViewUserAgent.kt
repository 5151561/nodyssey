package io.github.plaza.core.net

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView

private const val UA_CACHE_PREFS = "nodyssey_user_agent_cache"
private const val KEY_UA_VALUE = "ua"
private const val KEY_UA_STAMP = "stamp"

/**
 * Asks the WebView what it is, rather than telling the site what we wish it were.
 *
 * This is the fix for the infinite Cloudflare checkbox. A managed challenge cross-checks the
 * `User-Agent` header against the JavaScript environment — `navigator.userAgentData` and the
 * `Sec-CH-UA` hints, which WebView derives from its *real* Chromium version and which
 * `setUserAgentString` does not touch. A header claiming "Chrome 126 on a Pixel 8" on a device
 * running something else is a contradiction, and a managed challenge answers a contradiction with
 * another challenge, forever.
 *
 * OkHttp then has to send the same string, because `cf_clearance` is issued against the UA that
 * solved the challenge and is rejected for any other. One source, both consumers.
 *
 * The resolved string is cached in SharedPreferences keyed by the OS build fingerprint and the
 * installed WebView package version (`WebView.getCurrentWebViewPackage()` does not load Chromium).
 * On subsequent cold starts this avoids eagerly initializing the WebView provider on the main
 * thread while still guaranteeing an exact match after any OS or WebView update.
 */
fun resolveUserAgent(context: Context, config: SiteConfig): UserAgent {
    val stamp = currentWebViewStamp()
    val prefs = runCatching { context.getSharedPreferences(UA_CACHE_PREFS, Context.MODE_PRIVATE) }.getOrNull()
    if (prefs != null && stamp != null) {
        val cachedStamp = prefs.getString(KEY_UA_STAMP, null)
        val cachedUa = prefs.getString(KEY_UA_VALUE, null)
        if (cachedStamp == stamp && !cachedUa.isNullOrBlank()) {
            return UserAgent(value = cachedUa, isWebViewDefault = true)
        }
    }

    // Throws on devices where the WebView provider is missing or mid-update. Not a suspend call, so
    // `runCatching` is safe here — there is no cancellation to swallow.
    val default =
        runCatching { WebSettings.getDefaultUserAgent(context) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    return if (default != null) {
        if (prefs != null && stamp != null) {
            prefs.edit().putString(KEY_UA_STAMP, stamp).putString(KEY_UA_VALUE, default).apply()
        }
        UserAgent(value = default, isWebViewDefault = true)
    } else {
        // The WebView is unusable anyway; what matters is that both sides still agree.
        UserAgent(value = config.fallbackUserAgent, isWebViewDefault = false)
    }
}

private fun currentWebViewStamp(): String? {
    val pkg = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull() ?: return null
    val versionCode =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkg.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkg.versionCode.toLong()
        }
    return "${Build.FINGERPRINT}|${pkg.packageName}|${pkg.versionName}|$versionCode"
}
