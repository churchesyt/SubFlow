package subflow.app

import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal enum class AnimeSeason(val label: String) {
    WINTER("Invierno"), SPRING("Primavera"), SUMMER("Verano"), FALL("Otoño");

    companion object {
        fun at(date: LocalDate) = entries[(date.monthValue - 1) / 3]
    }
}

@Serializable
internal data class AnimeTitle(val romaji: String? = null, val english: String? = null, val native: String? = null)

@Serializable
internal data class AnimeCover(val medium: String? = null)

@Serializable
internal data class CalendarAnime(
    val id: Int,
    val title: AnimeTitle,
    val coverImage: AnimeCover? = null,
    val synonyms: List<String> = emptyList(),
    val episodes: Int? = null,
    val season: AnimeSeason? = null,
    val seasonYear: Int? = null,
    val nextAiringEpisode: AiringEpisode? = null
) {
    val name get() = title.romaji ?: title.english ?: title.native ?: "Anime #$id"
    fun matches(term: String) = (synonyms + listOfNotNull(title.romaji, title.english, title.native))
        .any { it.contains(term.trim(), ignoreCase = true) }
}

@Serializable
internal data class AiringEpisode(val episode: Int, val airingAt: Long, val media: CalendarAnime? = null) {
    val instant get() = Instant.ofEpochSecond(airingAt)
}

internal data class CalendarEpisode(val number: Int, val time: Instant?)

internal fun calendarEpisodes(anime: CalendarAnime, schedule: List<AiringEpisode>): List<CalendarEpisode> {
    val dates = (schedule + listOfNotNull(anime.nextAiringEpisode)).associate { it.episode to it.instant }
    val last = maxOf(anime.episodes ?: 0, dates.keys.maxOrNull() ?: 0)
    return (1..last).map { CalendarEpisode(it, dates[it]) }
}

internal class AniListCalendar(
    private val request: suspend (String) -> JsonElement = SubtitleHttp(minimumIntervalMs = 2_100).let { http ->
        { body -> http.json(URI.create("https://graphql.anilist.co"), { it == "graphql.anilist.co" }, post = body).second }
    }
) {
    suspend fun week(start: LocalDate, zone: ZoneId): List<AiringEpisode> = pages<AiringEpisode>(
        WEEK, "airingSchedules", buildJsonObject {
            put("start", start.atStartOfDay(zone).toEpochSecond() - 1)
            put("end", start.plusWeeks(1).atStartOfDay(zone).toEpochSecond())
        }
    ).distinctBy { it.media?.id to it.episode }

    suspend fun season(year: Int, season: AnimeSeason): List<CalendarAnime> =
        pages<CalendarAnime>(SEASON, "media", buildJsonObject {
            put("year", year)
            put("season", season.name)
        }).distinctBy { it.id }

    suspend fun episodes(id: Int, since: Long? = null): List<AiringEpisode> =
        pages<AiringEpisode>(EPISODES, "airingSchedules", buildJsonObject {
            put("id", id)
            if (since != null) put("since", since - 1)
        })

    private suspend inline fun <reified T> pages(query: String, field: String, variables: JsonObject): List<T> {
        val results = mutableListOf<T>()
        var page = 1
        while (true) {
            val body = buildJsonObject {
                put("query", query)
                put("variables", JsonObject(variables + ("page" to JsonPrimitive(page))))
            }
            val envelope = request(body.toString()).jsonObject
            val result = (envelope["data"] as? JsonObject)?.get("Page") as? JsonObject
                ?: throw IOException("AniList no devolvió el calendario")
            val items = result[field] as? JsonArray ?: throw IOException("Respuesta incompleta de AniList")
            results += items.filterNot { it == JsonNull }.map { codec.decodeFromJsonElement<T>(it) }
            if (result["pageInfo"]?.jsonObject?.get("hasNextPage")?.jsonPrimitive?.booleanOrNull != true) return results
            if (page == 100) throw IOException("La consulta de AniList superó el límite de páginas")
            page++
        }
    }

    companion object {
        private val codec = Json { ignoreUnknownKeys = true }
        private const val MEDIA = "id title { romaji english native } coverImage { medium } synonyms episodes " +
            "season seasonYear nextAiringEpisode { episode airingAt }"
        private val WEEK = """
            query(${'$'}page: Int!, ${'$'}start: Int!, ${'$'}end: Int!) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { hasNextPage }
                airingSchedules(airingAt_greater: ${'$'}start, airingAt_lesser: ${'$'}end, sort: TIME) {
                  episode airingAt media { $MEDIA }
                }
              }
            }
        """.trimIndent()
        private val SEASON = """
            query(${'$'}page: Int!, ${'$'}year: Int!, ${'$'}season: MediaSeason!) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { hasNextPage }
                media(type: ANIME, season: ${'$'}season, seasonYear: ${'$'}year, sort: POPULARITY_DESC) { $MEDIA }
              }
            }
        """.trimIndent()
        private val EPISODES = """
            query(${'$'}page: Int!, ${'$'}id: Int!, ${'$'}since: Int) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { hasNextPage }
                airingSchedules(mediaId: ${'$'}id, airingAt_greater: ${'$'}since, sort: EPISODE) { episode airingAt }
              }
            }
        """.trimIndent()
    }
}
