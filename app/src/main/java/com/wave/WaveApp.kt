package com.wave

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.wave.data.Http
import com.wave.data.MusicRepository
import com.wave.data.subsonic.Subsonic
import com.wave.ui.ScreenCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath

class WaveApp : Application(), SingletonImageLoader.Factory {
    /**
     * Artwork on the app's shared HTTP client (warm connections to Google's
     * image hosts), a fifth of memory for decoded images and 100 MB on disk,
     * with a short cross-fade as each one lands.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                // The same picture asked for several times at once is downloaded once.
                add(com.wave.ui.components.OneFetchPerImage())
                add(OkHttpNetworkFetcherFactory(callFactory = { Http.client }))
                add(coil3.svg.SvgDecoder.Factory())
                add(coil3.map.Mapper<String, String> { data, _ -> com.wave.data.library.LibraryArtwork.local(data) })
                // A cover on your own server is stored without credentials; sign it here.
                add(coil3.map.Mapper<String, String> { data, _ -> if (Subsonic.isCoverRef(data)) Subsonic.resolveCover(data) else null })
            }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.2).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(100L * 1024 * 1024)
                    .build()
            }
            .crossfade(200)
            .build()

    override fun onCreate() {
        super.onCreate()
        // First, so a crash anywhere after this is kept for Export diagnostics.
        com.wave.data.CrashLog.install(this)
        // The listener's country for YouTube's suggestions, also when the app starts from
        // Android Auto or the widget and the activity (which sets it again) never opens.
        com.wave.data.innertube.Innertube.regionOverride = com.wave.data.UserCountry.quick(this)
        // The home-screen widget follows the shared player service.
        com.wave.data.AppHooks.onPlayerChanged = { context, player ->
            com.wave.widget.NowPlayingWidget.refresh(context, player)
            com.wave.lyrics.LyricsOutside.onPlayer(player)
        }
        // The notification's covers through the app's image cache, shared with the player's.
        com.wave.playback.PlaybackHooks.sessionArtwork = { SessionArtwork(it) }
        com.wave.data.AppHooks.onPlayerStopped = { context ->
            com.wave.widget.NowPlayingWidget.stopped(context)
            com.wave.lyrics.LyricsOutside.onPlayer(null)
        }
        java.util.Locale.setDefault(com.wave.ui.theme.AppLanguages.wrap(this).resources.configuration.locales[0])
        // The words on every screen, in the chosen language (the phone's own when none is chosen).
        com.wave.i18n.Tr.use(this, com.wave.ui.theme.AppLanguages.selected(this).tag)
        // Telegram as a music source runs on TDLib, which only the phone app carries, and only a
        // build with the library in it (see third_party/tdlib): without it Telegram shows as unavailable.
        if (com.wave.telegram.TdlibPresence.packaged(this)) {
            com.wave.data.telegram.Telegram.clientFactory = { com.wave.telegram.TdlTelegramClient() }
        }
        com.wave.data.Core.init(this)
        // Tips at first use: which were seen, and none while the welcome is up.
        com.wave.data.tips.Tips.init(this)
        com.wave.data.tips.Tips.welcoming = {
            com.wave.data.settings.AppSettings.ui.value.welcome == com.wave.data.settings.WelcomeState.DUE
        }
        // Settings › Equalizer › Each output its own: follows the output from now on.
        com.wave.playback.OutputEqualizer.start(this)
        // A launcher icon that's no longer offered (Kitty, Chef, Ember) becomes Classic.
        com.wave.ui.settings.retireAppIcons(this)
        // The icon's long-press shortcuts, published again only for a new version or language.
        com.wave.ui.LauncherShortcuts.update(this)
        // The "What's this song?" widget's tap: the card over other apps, or the app, as allowed now.
        com.wave.widget.RecognizeWidget.refresh(this)
        // Lyrics on widgets and floating over other apps; each does nothing until turned on.
        com.wave.lyrics.FloatingLyrics.install(this)
        com.wave.lyrics.LyricsOutside.install(this, com.wave.widget.WidgetLyrics, com.wave.lyrics.FloatingLyrics)
        // Spotify's personal song radio, when Spotify is connected; the cookie stays with the WebView.
        com.wave.data.spotify.SpotifyWebPlayer.account = {
            if (com.wave.ui.spotify.SpotifyConnection.connected.value) com.wave.ui.spotify.SpotifyConnection.cookie() else null
        }
        val upgradePrefs = getSharedPreferences("app_upgrade", MODE_PRIVATE)
        val previousVersionCode = upgradePrefs.getInt("version_code", -1)
        val whatsNewPrefs = getSharedPreferences("whats_new", MODE_PRIVATE)
        val justUpdated = when {
            previousVersionCode in 1 until BuildConfig.VERSION_CODE -> true
            previousVersionCode == -1 -> whatsNewPrefs.contains("seen") || runCatching {
                val info = packageManager.getPackageInfo(packageName, 0)
                info.lastUpdateTime > info.firstInstallTime
            }.getOrDefault(false)
            else -> false
        }
        if (previousVersionCode != BuildConfig.VERSION_CODE) {
            upgradePrefs.edit().putInt("version_code", BuildConfig.VERSION_CODE).apply()
        }
        if (justUpdated) {
            ScreenCache.clear()
            MusicRepository.clearHomeCache(this)
            com.wave.data.UpdateCheck.onInstalled(this)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                com.wave.data.config.RemoteConfig.refresh(force = true)
            }
            MusicRepository.refreshHomeRecommendations()
        }
        // Last session's Home, shown at once and refreshed in the background.
        // Kept under the country and language it was made for: opened somewhere else, Home is fetched afresh.
        MusicRepository.init(this)?.let { saved ->
            ScreenCache.put(com.wave.ui.home.homeCacheKey(locale = MusicRepository.savedHomeLocale ?: MusicRepository.homeLocale()), saved, at = MusicRepository.homeSavedAt)
        }
        // After history, library, downloads and account: they tell an existing user from a new one.
        com.wave.data.Welcome.settle(this)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The phone's language changed: follow it, when the app is set to.
        com.wave.i18n.Tr.use(this, com.wave.ui.theme.AppLanguages.selected(this).tag)
        com.wave.ui.LauncherShortcuts.update(this)
    }
}
