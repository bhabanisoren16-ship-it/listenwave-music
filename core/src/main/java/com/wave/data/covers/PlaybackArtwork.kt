package com.wave.data.covers

import com.wave.data.download.Downloads
import com.wave.data.model.PLAYER_ART_PX
import com.wave.data.model.Song
import com.wave.data.model.artworkAt

/**
 * One high-resolution image per playing track, even if metadata arrives again
 * later. The one exception is [better]: a sharper catalogue cover found for
 * this very track while it plays, which replaces the first image once.
 */
class PlaybackArtwork(
    // A catalogue cover found before isn't started with: it comes as [better] once it has
    // loaded, as a link that no longer worked left the player with no cover at all.
    private val preferred: (Song) -> String? = { song -> Downloads.artFor(song.videoId)?.toURI()?.toString() },
) {
    private var id: String? = null
    private var title: String? = null
    private var url: String? = null
    private var upgraded = false
    fun choose(song: Song, better: String? = null): String? {
        if (id != song.videoId || (title != null && title != song.title) || url == null) {
            id = song.videoId
            title = song.title
            upgraded = false
            url = (preferred(song) ?: song.thumbnailUrl).artworkAt(PLAYER_ART_PX)
        }
        // A downloaded song's own saved cover stays: it's what was kept with the file.
        if (better != null && !upgraded && url?.startsWith("file:") != true) {
            upgraded = true
            url = better.artworkAt(PLAYER_ART_PX)
        }
        return url
    }
    fun clear() { id = null; title = null; url = null; upgraded = false }
}
