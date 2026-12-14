package com.wave.data

import android.app.Application
import com.wave.data.account.AccountStore
import com.wave.data.autoeq.AutoEq
import com.wave.data.covers.AlbumCovers
import com.wave.data.download.Downloads
import com.wave.data.history.History
import com.wave.data.innertube.InnerTubeXResolver
import com.wave.data.innertube.UpgradedTracks
import com.wave.data.lastfm.LastFm
import com.wave.data.library.LibraryStore
import com.wave.data.listenbrainz.ListenBrainz
import com.wave.data.settings.AppSettings
import com.wave.data.subsonic.Subsonic
import com.wave.playback.QueueStore

/** Starts the shared services, in the order they depend on each other. */
object Core {
    /**
     * [phone] is false on the watch, which leaves out what only the phone
     * and TV app does: new-release alerts, update checks and usage counts.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun init(app: Application, phone: Boolean = true, form: String = if (phone) "phone" else "tv") {
        // Media3's warnings and errors (a failed load, a decoder that won't
        // start) into the app's own log as well as logcat, for "Copy log".
        androidx.media3.common.util.Log.setLogger(object : androidx.media3.common.util.Log.Logger {
            private val system = androidx.media3.common.util.Log.Logger.DEFAULT
            override fun d(tag: String, message: String, throwable: Throwable?) = system.d(tag, message, throwable)
            override fun i(tag: String, message: String, throwable: Throwable?) = system.i(tag, message, throwable)
            override fun w(tag: String, message: String, throwable: Throwable?) {
                AppLog.add('W', tag, message, throwable)
                system.w(tag, message, throwable)
            }
            override fun e(tag: String, message: String, throwable: Throwable?) {
                AppLog.add('E', tag, message, throwable)
                system.e(tag, message, throwable)
            }
        })
        AppSettings.init(app)
        DataPolicy.init(app)
        com.wave.data.lyrics.LyricsTranslator.init(app)
        com.wave.data.config.RemoteConfig.init(app)
        com.wave.data.addons.AddonStore.init(app)
        com.wave.data.addons.AddonOutput.init(app)
        com.wave.data.addons.AddonStore.onChanged = com.wave.data.lossless.ExternalStreams::retryLookups
        History.init(app)
        com.wave.data.history.ListenedCollections.init(app)
        com.wave.data.covers.ArtistPhotos.init(app)
        com.wave.data.metadata.ArtistGenres.init(app)
        com.wave.data.history.MixSnapshots.init(app)
        com.wave.data.reco.HomeEngagement.init(app)
        LoudnessStore.init(app)
        UpgradedTracks.init(app)
        QueueStore.init(app)
        com.wave.data.together.Together.init(app)
        com.wave.data.connect.Connect.init(app, form)
        LastFm.init(app)
        Subsonic.init(app)
        // Only where the app set a Telegram client (the phone); a no-op elsewhere.
        com.wave.data.telegram.Telegram.init(app)
        ListenBrainz.init(app)
        com.wave.data.discord.DiscordRpc.init(app)
        com.wave.data.config.HomeDismissals.init(app)
        com.wave.data.reco.TasteModel.init(app)
        com.wave.data.reco.ListeningHabits.init(app)
        com.wave.data.reco.SongTraitStore.init(app)
        com.wave.data.reco.PlaylistListens.init(app)
        com.wave.data.audiobooks.Audiobooks.init(app)
        com.wave.data.radio.Radio.init(app)
        if (phone) {
            com.wave.data.addons.AddonRefreshWorker.schedule(app)
            com.wave.data.releases.NewReleases.init(app)
            com.wave.data.UpdateCheck.init(app)
            com.wave.data.UpdateLock.init(app)
            com.wave.data.UpdateCheck.schedule(app)
            com.wave.data.Usage.init(app)
        }
        // Spotify sign-in is gone; drop any tokens an earlier version kept.
        app.deleteSharedPreferences("spotify")
        // The waveform seek bar is gone; drop the waveforms an earlier version saved.
        java.io.File(app.filesDir, "waveforms").takeIf { it.exists() }?.let { dir -> Thread { dir.deleteRecursively() }.start() }
        com.wave.data.podcasts.Podcasts.init(app)
        com.wave.data.library.ResumePoints.init(app)
        com.wave.data.innertube.VideoAvailability.init(app)
        AlbumCovers.init(app)
        com.wave.data.spotify.SpotifyWebPlayer.init(app)
        com.wave.data.spotify.SpotifySync.init(app)
        AutoEq.init(app)
        // Not on a watch: nothing there reads the kept covers, and at every start it went through the
        // whole library's (a hash and a file each) and fetched the missing ones at full size.
        if (form != "watch") com.wave.data.library.LibraryArtwork.init(app)
        LibraryStore.init(app)
        Downloads.init(app)
        com.wave.data.lyrics.LyricsDisk.init(app)
        com.wave.data.lossless.SaavnMatches.init(app)
        com.wave.playback.PreloadPlanner.init(app)
        if (phone) com.wave.data.download.SmartDownloads.init(app)
        com.wave.data.download.DownloadedLists.init(app)
        AccountStore.init(app, KeystoreSealer("opentune.account.session"))
        com.wave.data.library.LibraryCache.init(app)
        // After library and account: it sends playlist changes still waiting, when signed in.
        com.wave.data.library.PlaylistSync.init(app)
        // On a watch a little after it opens: the whole liked list, page by page, took the CPU from its first screens.
        com.wave.data.library.LikedSync.init(startAfterMs = if (form == "watch") 20_000 else 0)
        // After the account and the followed artists: it keeps them in step with YouTube Music's subscriptions.
        if (phone) com.wave.data.releases.ArtistSync.init(app)
        InnerTubeXResolver.init(app)
    }

    /**
     * Saves at once what's still waiting for its save (each store waits a moment
     * after a change, so a run of changes is written once): the app is leaving
     * the screen or the player is closing, and the process may go any moment.
     */
    fun flush() {
        LibraryStore.flush()
        History.flush()
        com.wave.data.history.ListenedCollections.flush()
        Downloads.flush()
        com.wave.data.telegram.Telegram.flush()
        com.wave.data.settings.AppSettings.flush()
    }
}
