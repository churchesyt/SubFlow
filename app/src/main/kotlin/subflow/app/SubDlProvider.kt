package subflow.app

import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonObject

internal class SubDlProvider(private val key: String, private val http: SubtitleHttp) : SubtitleProvider {
    override val provider = Provider.SUBDL

    override suspend fun search(query: EpisodeQuery): List<SubtitleHit> {
        suspend fun searchPage(languages: String?): List<SubtitleHit> {
            val arguments = listOf("api_key" to key, "film_name" to query.title, "type" to "tv",
                "season_number" to query.season.toString(), "episode_number" to query.episode.toString(),
                "subs_per_page" to "30", "unpack" to "1", "client" to "custom_integration") +
                (languages?.let { listOf("languages" to it) } ?: emptyList())
            val (_, data) = http.json(queryUrl("https://api.subdl.com/api/v1/subtitles", *arguments.toTypedArray()),
                { it == "api.subdl.com" })
            val payload = data as JsonObject
            if (!payload.flag("status") && payload.string("error")?.contains("not found", true) != true) {
                throw IOException("SubDL rechazó la búsqueda. Revisa la clave y la cuota.")
            }
            return parseSubDlTracks(payload, query)
        }
        return if (query.allLanguages) searchPage(null) else preferSpanish(searchPage("ES,EN")) { searchPage(null) }
    }

    override suspend fun download(hit: SubtitleHit, query: EpisodeQuery) =
        http.subtitle(requireNotNull(hit.url), { it == "dl.subdl.com" }, query, hit)
}

internal fun parseSubDlTracks(payload: JsonObject, query: EpisodeQuery): List<SubtitleHit> {
    val title = payload.records("results").firstOrNull()?.string("name").orEmpty()
    if (!titleMatches(title, query.title)) return emptyList()
    return payload.records("subtitles").flatMap { track ->
        val raw = track.records("unpack_files").filter {
            it.number("episode")?.toInt() == query.episode && it.number("season")?.toInt() == query.season
        }
        val archiveFits = track.number("season")?.toInt() == query.season &&
            (track.number("episode")?.toInt() == query.episode ||
                query.episode in (track.number("episode_from") ?: 1)..(track.number("episode_end") ?: 0))
        (if (raw.isNotEmpty()) raw else if (archiveFits) listOf(track) else emptyList()).mapNotNull { file ->
            val path = file.string("url")?.takeIf { it.startsWith("/subtitle/") } ?: return@mapNotNull null
            val uri = runCatching { checkedUrl(URI.create("https://dl.subdl.com$path")) { it == "dl.subdl.com" } }
                .getOrNull() ?: return@mapNotNull null
            val name = file.string("name").orEmpty()
            val release = file.string("release_name") ?: track.string("release_name") ?: name
            SubtitleHit(Provider.SUBDL, file.string("file_n_id") ?: path, release,
                languageCode(file.string("language") ?: track.string("lang") ?: track.string("language")),
                file.string("format")?.lowercase(Locale.ROOT) ?: formatOf(name), uri, file.number("size"),
                score = track.double("rating"), forced = track.flag("forced"),
                signs = trackSigns("$release $name"), hearingImpaired = file.flag("hi") || track.flag("hi"))
        }
    }
}
