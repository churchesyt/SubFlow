package subflow.app

import java.io.IOException
import java.net.URI
import kotlinx.serialization.json.JsonObject

internal class OpenSubtitlesProvider(private val key: String, private val http: SubtitleHttp) : SubtitleProvider {
    override val provider = Provider.OPEN
    private val headers = mapOf("Api-Key" to key, "Accept" to "application/json")

    override suspend fun search(query: EpisodeQuery): List<SubtitleHit> {
        suspend fun searchPage(languages: String?): List<SubtitleHit> {
            val arguments = listOf("query" to query.title, "type" to "episode",
                "season_number" to query.season.toString(), "episode_number" to query.episode.toString(),
                "order_by" to "download_count") + (languages?.let { listOf("languages" to it) } ?: emptyList())
            val (_, payload) = http.json(queryUrl("$OPEN_BASE/subtitles", *arguments.toTypedArray()),
                { it == "api.opensubtitles.com" }, headers)
            return parseOpenTracks(payload as JsonObject, query)
        }
        return if (query.allLanguages) searchPage(null) else preferSpanish(searchPage("es,en")) { searchPage(null) }
    }

    override suspend fun download(hit: SubtitleHit, query: EpisodeQuery): DownloadedSubtitle {
        val id = hit.id.toLong()
        val (_, payload) = http.json(URI.create("$OPEN_BASE/download"), { it == "api.opensubtitles.com" },
            headers, """{"file_id":$id}""")
        val link = (payload as JsonObject).string("link") ?: throw IOException("OpenSubtitles no devolvió un enlace")
        return http.subtitle(URI.create(link), { it == "opensubtitles.com" ||
            it.endsWith(".opensubtitles.com") || it == "opensubtitles.org" || it.endsWith(".opensubtitles.org") }, query, hit)
    }
}

private const val OPEN_BASE = "https://api.opensubtitles.com/api/v1"

internal fun parseOpenTracks(payload: JsonObject, query: EpisodeQuery): List<SubtitleHit> =
    payload.records("data").flatMap { row ->
        val info = row.obj("attributes") ?: return@flatMap emptyList()
        val feature = info.obj("feature_details") ?: return@flatMap emptyList()
        if (feature.number("season_number")?.toInt() != query.season ||
            feature.number("episode_number")?.toInt() != query.episode ||
            !titleMatches(feature.string("parent_title") ?: feature.string("title").orEmpty(), query.title)) {
            return@flatMap emptyList()
        }
        val release = info.string("release").orEmpty()
        info.records("files").mapNotNull { file ->
            val id = file.number("file_id")?.toString() ?: return@mapNotNull null
            val name = file.string("file_name").orEmpty()
            SubtitleHit(Provider.OPEN, id, release.ifBlank { name }, languageCode(info.string("language")),
                formatOf(name), score = info.double("ratings")?.takeIf { it > 0 }, downloads = info.number("download_count"),
                size = file.number("file_size"), forced = info.flag("foreign_parts_only"),
                signs = trackSigns("$release $name"), hearingImpaired = info.flag("hearing_impaired"))
        }
    }
