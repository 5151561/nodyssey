package io.github.nodyssey

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.StrictMode
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.transitionFactory
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.data.offline.OfflineImageInterceptor
import io.github.nodyssey.data.offline.OfflineWork
import io.github.nodyssey.data.offline.RoomOfflineLibrary
import io.github.nodyssey.di.AndroidAppContainer
import io.github.nodyssey.di.DefaultAppContainer
import io.github.nodyssey.image.AvifImageDecoder
import io.github.nodyssey.image.EinkAwareCrossfade
import io.github.nodyssey.image.ImageCallRouter
import io.github.nodyssey.image.ImageNetworkPolicyInterceptor
import io.github.nodyssey.image.WebmStickerDecoder
import io.github.nodyssey.notifications.NotificationChannels
import io.github.nodyssey.notifications.NotificationPollScheduler
import io.github.nodyssey.platform.AdaptiveSvgDecoderFactory
import io.github.nodyssey.platform.hasValidatedUnmeteredNetwork
import io.github.nodyssey.ui.settings.AndroidActiveSite
import io.github.nodyssey.ui.settings.AndroidAppLanguage
import io.github.plaza.designsys.image.LongLivedImageCacheStrategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import java.io.File

// Open only so the unit tests can install a subclass carrying Robolectric's teardown hook; see
// RobolectricApp in the test sources. Nothing in the app subclasses this.
open class NodysseyApp :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {
    /** The one place the dependency graph is built. Everything else receives it. */
    lateinit var container: AndroidAppContainer
        private set

    /**
     * On-demand WorkManager initialization — the androidx.startup initializer is removed in the
     * manifest. On demand means the same code path initializes it in production and under
     * Robolectric, where the startup provider does not run before the Application does.
     *
     * The factory is what hands each worker its repositories out of [container]; as a lambda so the
     * read happens when a worker is built, which is always after `onCreate` has assigned it.
     */
    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setWorkerFactory(NodysseyWorkerFactory { container })
                .build()

    /** Lives as long as the process; the launch update check and the settings watcher below use it. */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Hot replay-1 mirror of 仅 Wi-Fi 加载图片 so [ImageNetworkPolicyInterceptor] reads the current
     * value synchronously once DataStore has emitted its first snapshot, instead of suspending on
     * DataStore on every memory-cache hit.
     */
    private val imagesOnWifiOnly by lazy {
        container.settingsRepository.settings
            .map { it.imagesOnWifiOnly }
            .distinctUntilChanged()
            .shareIn(applicationScope, SharingStarted.Eagerly, replay = 1)
    }

    /**
     * 语言, put in force before anything can read a string.
     *
     * Here rather than in `onCreate` because it has to be earlier than the application context
     * exists in its final form: what this returns is the context every resource lookup in `:app`
     * goes through, including the notification channel names `NotificationChannels.ensure` writes
     * below and the bodies the poll worker builds. `AndroidAppLanguage.wrap` reads the choice out of
     * a `SharedPreferences` mirror rather than out of DataStore, which is the whole reason that
     * mirror exists — see the note on it.
     */
    override fun attachBaseContext(base: Context) {
        // 站点 before anything else, and before the graph exists: which site is active decides which
        // *files* the graph opens — the Room database's name and the two composer stores' — so an
        // answer that arrived any later would be an answer to a question already asked. Same reason
        // 语言 is read here, and by the same kind of synchronous mirror. See [AndroidActiveSite].
        AndroidActiveSite.install(base)
        super.attachBaseContext(AndroidAppLanguage.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(this)

        // Installed before anything that could crash gets to run. Chained onto whatever handler was
        // there first — the system's, which still shows the dialog and kills the process.
        Thread.setDefaultUncaughtExceptionHandler(
            NodysseyCrashHandler(
                directory = File(filesDir, "crash"),
                versionName = container.appVersion.name,
                next = Thread.getDefaultUncaughtExceptionHandler(),
            ),
        )
        enableDebugStrictMode()

        NotificationChannels.ensure(this)
        // Warm the hot replay-1 mirror before the first image request arrives so memory-cache hits
        // do not wait on DataStore.
        imagesOnWifiOnly
        // Warm Room and OkHttp on a single IO thread before MainActivity mounts so multiple
        // startup repositories do not contend on SQLiteConnection.nativeOpen and the first feed
        // refresh finds the HTTP client ready.
        applicationScope.launch(Dispatchers.IO) {
            container.warmUp()
        }
        // Defer WorkManager initialization, update-client graph creation, and background schedulers
        // off the main thread so Application.onCreate() finishes before the first frame without
        // blocking on SQLite, JobScheduler, Keystore, or OkHttp construction.
        applicationScope.launch(Dispatchers.IO) {
            // 离线内容保留 has to sweep a device nobody has opened 收藏 on for a fortnight, which is
            // exactly the case a check at screen-open misses. Scheduled unconditionally and cheap: the
            // sweep does nothing on a device that has downloaded nothing.
            OfflineWork.ensureMaintenance(this@NodysseyApp)
        }
        applicationScope.launch(Dispatchers.IO) {
            // `container.appVersion` was already resolved above for the crash handler, so resolving
            // `appUpdateRepository` here does not touch PackageManager on a background thread while
            // keeping gitHubClient / appDns / proxySettings off the main thread at launch.
            if (container.settingsRepository.settings.first().updateCheckOnLaunch) {
                container.appUpdateRepository.checkOnLaunch()
            }
        }
        // The scheduler follows the settings SSOT rather than being poked from the settings screen,
        // so the schedule is correct even when a setting changes without that screen ever opening.
        applicationScope.launch(Dispatchers.IO) {
            container.settingsRepository.settings
                .map(NotificationPollScheduler::specOf)
                .distinctUntilChanged()
                .collect { spec -> NotificationPollScheduler.sync(this@NodysseyApp, spec) }
        }
        // The image loader's fade, for the same reason and by the same route: it is a process-level
        // object that cannot read the setting itself. See [EinkAwareCrossfade].
        applicationScope.launch {
            container.settingsRepository.settings
                .map { it.einkMode }
                .distinctUntilChanged()
                .collect { eink -> EinkAwareCrossfade.crossfading = !eink }
        }
    }

    /**
     * StrictMode on debug builds only — the MAD review's F-15 asked for a performance canary that
     * costs release users nothing, and this is it. `penaltyLog` rather than `penaltyDeath`: a logged
     * violation during development is a lead to follow, a killed process during development is a
     * different bug report. Release builds never reach this line's policies.
     */
    private fun enableDebugStrictMode() {
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy
                .Builder()
                .detectAll()
                .penaltyLog()
                .build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy
                .Builder()
                .detectAll()
                .penaltyLog()
                .build(),
        )
    }

    /**
     * The forum's own images share the app's OkHttp client so avatars and attachments carry the same
     * cookies and browser headers as page requests — Cloudflare rejects them otherwise. Images a post
     * embeds from anywhere else go through [ImageCallRouter]'s cookie-less client instead; see
     * `imageContentClient` in `DefaultAppContainer` for why the jar is the one thing they must not
     * share.
     *
     * The cache strategy is neither of the two Coil offers. `DefaultCacheStrategy.read` hands back
     * the cached response whenever there is one and never asks the server about it, which is
     * invisible for an attachment — its URL changes when its bytes do — and wrong for an avatar,
     * which the site serves from `/avatar/<uid>.png` for the life of the account, so changing a
     * picture would change nothing here forever. `CacheControlCacheStrategy` alone goes too far the
     * other way: the site's own `max-age` on an avatar is four hours and most of it is spent in the
     * CDN before the response arrives, so every few hours every face in a list needs a round trip to
     * be told it has not changed. [LongLivedImageCacheStrategy] keeps the second one's behaviour and
     * gives avatars a lifetime of the app's own choosing; its note has the measurements.
     */
    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader
            .Builder(context)
            .components {
                // Ahead of the data-usage policy on purpose: a downloaded picture is already on
                // this device, so 仅 Wi-Fi 加载图片 has nothing to defer about it.
                add(
                    OfflineImageInterceptor(
                        files = container.offlineFileStore,
                        ensureMigrated = { (container.offlineLibrary as? RoomOfflineLibrary)?.ensureLegacyMigrated() },
                    ),
                )
                add(
                    ImageNetworkPolicyInterceptor(
                        // The interceptor is handed both rather than asking: which key means
                        // 仅 Wi-Fi 加载图片 is a settings question and what counts as Wi-Fi is the
                        // platform's, and it is testable without either.
                        imagesOnWifiOnly = imagesOnWifiOnly,
                        hasUnmeteredNetwork = context::hasValidatedUnmeteredNetwork,
                    ),
                )
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = {
                            ImageCallRouter(
                                forum = { container.okHttpClient },
                                elsewhere = { container.imageContentClient },
                            )
                        },
                        cacheStrategy = {
                            LongLivedImageCacheStrategy(
                                delegate = CacheControlCacheStrategy(),
                                isLongLived = NodeSeekSite::isAvatarUrl,
                            )
                        },
                    ),
                )
                // An account that never uploaded a picture is served a generated cartoon *SVG* from
                // `/avatar/<uid>.png` — the extension lies, the Content-Type does not. Without this
                // decoder those all failed and every such user wore an initial instead.
                //
                // [AdaptiveSvgDecoderFactory] rasterises fixed-size avatars to bitmaps once on the
                // decode thread (avoiding per-frame RenderThread path tessellation while scrolling)
                // and keeps larger SVGs such as 测评 reports as vector `Picture`s for sharp zoom.
                add(AdaptiveSvgDecoderFactory())
                // AVIF on the phones that cannot decode it themselves — a run of Huawei models ship
                // no AV1 decoder, and every AVIF attachment on them is 图片加载失败 and nothing else.
                // Ahead of the decoders below and of Coil's own because a factory only gets its turn
                // before the ones added after it; it declines every image the platform can handle,
                // including every AVIF once the platform has been seen decoding one. See
                // [AvifImageDecoder] for how that is decided.
                add(AvifImageDecoder.Factory())
                add(WebmStickerDecoder.Factory())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            // Not `.crossfade(true)`: 墨水屏模式 has to be able to turn it off, and this loader is
            // built once per process. See [EinkAwareCrossfade].
            .transitionFactory(EinkAwareCrossfade)
            .build()
}
