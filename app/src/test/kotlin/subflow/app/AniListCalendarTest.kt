package subflow.app

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

class AniListCalendarTest {
    @Test
    fun paginatesWithLocalWeekBoundaries() = runBlocking {
        val monday = LocalDate.parse("2026-03-02")
        val zone = ZoneId.of("America/New_York")
        val start = monday.atStartOfDay(zone).toEpochSecond()
        val end = monday.plusWeeks(1).atStartOfDay(zone).toEpochSecond()
        var page = 0
        val calendar = AniListCalendar { body ->
            val variables = Json.parseToJsonElement(body).jsonObject.getValue("variables").jsonObject
            assertEquals(start - 1, variables.getValue("start").jsonPrimitive.long)
            assertEquals(end, variables.getValue("end").jsonPrimitive.long)
            assertEquals(++page, variables.getValue("page").jsonPrimitive.int)
            Json.parseToJsonElement("""
                {"data":{"Page":{"pageInfo":{"hasNextPage":${page == 1}},
                "airingSchedules":[{"episode":$page,"airingAt":$start,"media":{"id":7,"title":{"romaji":"Test"}}}]}}}
            """.trimIndent())
        }
        assertEquals(listOf(1, 2), calendar.week(monday, zone).map { it.episode })
        assertEquals(167 * 3600L, end - start)
    }

    @Test
    fun keepsEpisodesWithoutAnAnnouncedDate() {
        val next = AiringEpisode(3, 1234567890)
        val anime = CalendarAnime(1, AnimeTitle(romaji = "Test"), episodes = 4, nextAiringEpisode = next)
        assertEquals(listOf(null, null, next.instant, null), calendarEpisodes(anime, emptyList()).map { it.time })
    }
}
