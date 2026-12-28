package subflow.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnimeFollowTest {
    private val rule = AnimeFollowRule(10, "Anime", "Anime", "", language = "es-419", translate = true)

    @Test
    fun prefersSpanishAndSkipsUnavailableOrForcedTracks() {
        val english = SubtitleHit(Provider.TOSHO, "1", "Anime", "en", "ass", score = 10.0)
        val spanish = SubtitleHit(Provider.TSUKIHIME, "2", "Anime", "es", "ass")
        val latin = spanish.copy(id = "3", language = "es-419")
        assertEquals(latin, selectFollowHit(listOf(english, spanish, latin), rule))
        assertEquals(english, selectFollowHit(listOf(english, latin.copy(forced = true),
            spanish.copy(unavailable = "Sin pista")), rule))
        assertNull(selectFollowHit(listOf(english), rule.copy(translate = false)))
    }

    @Test
    fun prefersReleaseThenRatingThenDownloadsWithinProvider() {
        val track = SubtitleHit(Provider.OPEN, "1", "Other", "es-419", "srt", downloads = 900)
        val matching = track.copy(id = "2", release = "Group Web", downloads = 30)
        val rated = matching.copy(id = "3", score = 8.0, downloads = 0)
        assertEquals(rated, selectFollowHit(listOf(track, matching, rated), rule.copy(release = "Group")))
        assertEquals(track, selectFollowHit(listOf(track, matching), rule))
    }
}
