package subflow.app

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import kotlinx.serialization.json.JsonObject

private const val TSUKI_API = "https://api.tsukihime.org/v1"
private const val TSUKI_STORAGE = "storage.tsukihime.org"

internal class TsukiHimeProvider(private val http: SubtitleHttp) : SubtitleProvider {
    override val provider = Provider.TSUKIHIME

    override suspend fun search(query: EpisodeQuery) = search(query) {}

    override suspend fun search(query: EpisodeQuery, onHits: (List<SubtitleHit>) -> Unit): List<SubtitleHit> {
        val found = paged("results") { offset ->
            fetch(queryUrl("$TSUKI_API/search/torrents", "q" to query.title,
                "limit" to "100", "offset" to offset.toString()))
        }
        val episodeMatches = found.filter {
            val names = it.obj("anime").tsukiNames().takeIf { aliases -> aliases.any { titleMatches(it, query.title) } }
            matchesIndexedEpisode(it.string("name").orEmpty(), query, names.orEmpty(), null)
        }
        val animes = episodeMatches.mapNotNull { it.obj("anime") }.distinctBy { it.number("id") }
        val aliases = animes.flatMap { it.tsukiNames() }.toSet()
        val catalog = animes.flatMap { anime ->
            val id = anime.number("id") ?: return@flatMap emptyList()
            optionalLookup {
                paged("results") { offset -> fetch(queryUrl("$TSUKI_API/animes/$id/episodes/${query.episode}",
                    "limit" to "100", "offset" to offset.toString())) }
            }.orEmpty()
        }
        val releases = (episodeMatches + catalog).distinctBy { it.number("id") }.filter {
            matchesIndexedEpisode(it.string("name").orEmpty(), query, aliases, null)
        }
        return resolveDetails(releases) { release ->
            val id = release.number("id") ?: return@resolveDetails emptyList()
            val title = release.string("name")
            if (release.string("state") != "completed") {
                return@resolveDetails listOf(releaseOnly(provider, id, title, true)).also(onHits)
            }
            val detail = optionalLookup { fetch(URI.create("$TSUKI_API/torrents/$id"), quick = true) }
            val tracks = detail?.let { parseTsukiTracks(it, query, aliases) }.orEmpty()
            tracks.ifEmpty { listOf(releaseOnly(provider, id, title, detail != null)) }.also(onHits)
        }
    }

    private suspend fun fetch(uri: URI, quick: Boolean = false) =
        http.json(uri, { it == "api.tsukihime.org" }, quick = quick).second as JsonObject

    override suspend fun download(hit: SubtitleHit, query: EpisodeQuery) =
        http.subtitle(requireNotNull(hit.url), { it == TSUKI_STORAGE }, query, hit)
}

internal fun parseTsukiTracks(detail: JsonObject, query: EpisodeQuery, aliases: Set<String> = emptySet()): List<SubtitleHit> {
    val title = detail.string("name").orEmpty()
    if (!matchesIndexedEpisode(title, query, aliases + detail.obj("anime").tsukiNames(), null)) return emptyList()
    val files = detail.records("files")
    return files.flatMap { file ->
        val path = file.string("filename") ?: return@flatMap emptyList()
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        val episode = videoQuery(name)
        if (episode != null && !matchesEpisodeNumbers(name, episode, query, query.season)) return@flatMap emptyList()
        if (episode == null && files.size != 1) return@flatMap emptyList()
        val legacy = (file.number("id") ?: 0L) > 1_000_000_000L
        file.records("attachments").mapNotNull { track ->
            if (track.number("type") != 1L) return@mapNotNull null
            val id = track.number("id")?.takeIf { it > 0 } ?: return@mapNotNull null
            val info = track.obj("info") ?: return@mapNotNull null
            val number = info.number("tracknum")?.takeIf { it >= 0 } ?: return@mapNotNull null
            val rawLang = info.string("lang")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{2,16}")) }
                ?: return@mapNotNull null
            val format = when (val codec = info.string("codec")?.lowercase(Locale.ROOT)) {
                "s_text/webvtt" -> "vtt"
                "s_text/utf8" -> "srt"
                else -> codec?.takeIf { it in supportedFormats } ?: return@mapNotNull null
            }
            val stem = name.substringBeforeLast('.')
            val filename = URLEncoder.encode("${stem}_track$number.$rawLang.$format.xz", "UTF-8").replace("+", "%20")
            val directory = id.toString(16).uppercase(Locale.ROOT).padStart(8, '0')
            val prefix = if (legacy) "/tosho" else ""
            SubtitleHit(Provider.TSUKIHIME, "$prefix/$directory", title, languageCode(rawLang), format,
                URI.create("https://$TSUKI_STORAGE$prefix/attach/$directory/$filename"),
                size = track.number("size"), forced = info.flag("forced"),
                signs = trackSigns(info.string("name").orEmpty()), default = info.flag("default"),
                hearingImpaired = info.string("name")?.contains("SDH", true) == true, releaseId = detail.number("id"))
        }
    }
}

private fun JsonObject?.tsukiNames() = listOfNotNull(this?.string("title"), this?.string("english_title"))
    .filter(String::isNotBlank).toSet()
