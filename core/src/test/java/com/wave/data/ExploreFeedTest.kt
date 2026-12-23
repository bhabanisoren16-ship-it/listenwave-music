package com.wave.data

import com.wave.data.model.HomeShelf
import com.wave.data.model.MoodGenre
import com.wave.data.model.MoodGenreSection
import com.wave.data.model.ShelfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ExploreFeedTest {
    @Test fun weavesListsInTurn() {
        assertEquals(listOf(1, "a", 2, "b", 3, 4), ExploreFeed.weave(listOf(listOf(1, 2, 3, 4), listOf("a", "b"), emptyList())))
    }

    private val releases = listOf(HomeShelf("New albums", listOf(ShelfItem("GNX", "Album", null, null, "MPRE1"))))
    private val charts = listOf(
        HomeShelf("Top artists", listOf(ShelfItem("Artist", "", null, null, "UC1"))),
        HomeShelf("Top playlists", listOf(ShelfItem("Top 100", "", null, null, "VLPL1"))),
    )

    @Test fun moodsPageThatFailsLeavesTheRestOfTheBoard() {
        // YouTube's moods page answering 404 must not leave Explore blank.
        val canvas = ExploreFeed.assemble(Result.failure(RuntimeException("HTTP 404")), Result.success(releases), Result.success(charts))
        assertEquals(listOf(ExploreFeed.Kind.NEW, ExploreFeed.Kind.CHART), canvas.tiles.map { it.kind })
        assertEquals(listOf("UC1"), canvas.artists.map { it.browseId })
    }

    @Test fun everyPartFailingIsAnErrorToRetry() {
        val error = RuntimeException("offline")
        val thrown = assertThrows(RuntimeException::class.java) {
            ExploreFeed.assemble(Result.failure(error), Result.failure(RuntimeException()), Result.failure(RuntimeException()))
        }
        assertEquals(error, thrown)
    }

    @Test fun moodsAndGenresAreSortedByTheirSection() {
        val moods = listOf(
            MoodGenreSection("Moods & moments", listOf(MoodGenre("Chill", "FEmusic_moods_and_genres_category", "a"))),
            MoodGenreSection("Genres", listOf(MoodGenre("Haryanvi", "FEmusic_moods_and_genres_category", "b"))),
        )
        val canvas = ExploreFeed.assemble(Result.success(moods), Result.failure(RuntimeException()), Result.failure(RuntimeException()))
        assertEquals(listOf(ExploreFeed.Kind.MOOD, ExploreFeed.Kind.GENRE), canvas.tiles.map { it.kind })
    }

    @Test fun filtersRegionalVideoChartsAndPrioritizesOriginalArtistPlaylists() {
        val mixedCharts = listOf(
            HomeShelf("Top artists", listOf(ShelfItem("Arijit Singh", "", "https://img/a", null, "UC_a"))),
            HomeShelf("Charts", listOf(
                ShelfItem("Top Weekly Videos Telugu", "Chart • YouTube Charts", "https://img/te", null, "VLPL_te"),
                ShelfItem("Arijit Singh Essentials", "Playlist • YouTube Music", "https://img/arijit", null, "VLPL_ar"),
                ShelfItem("Top 100 Global", "Chart", "https://img/g", null, "VLPL_g"),
            )),
        )
        val canvas = ExploreFeed.assemble(Result.failure(RuntimeException()), Result.success(emptyList()), Result.success(mixedCharts))
        val titles = canvas.tiles.filterIsInstance<ExploreFeed.Tile.Item>().map { it.item.title }
        assertEquals(listOf("Arijit Singh Essentials", "Top 100 Global"), titles)
    }
}
