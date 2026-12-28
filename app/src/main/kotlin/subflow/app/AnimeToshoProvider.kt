package subflow.app

import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonObject

internal const val DEFAULT_TOSHO = "https://feed.animetosho.xyz"
private val activeToshoFeeds = setOf("feed.animetosho.xyz", "feed.animetosho.net", "animetosho.net", "animetosho.xyz")
private val toshoDomains = setOf("animetosho.org", "animetosho.xyz", "animetosho.net")

internal fun toshoBase(value: String): String {
    val uri = checkedUrl(URI.create(value.trim().removeSuffix("/"))) { it in activeToshoFeeds }
    require(uri.path.isNullOrEmpty() && uri.query == null) { "Introduce solo la base HTTPS de AnimeTosho" }
    val host = uri.host.lowercase(Locale.ROOT)
    return "https://${if (host.startsWith("feed.")) host else "feed.$host"}"
}

internal class AnimeToshoProvider(
    private var base: String, private val onRedirect: (String) -> Unit, private val http: SubtitleHttp
) : SubtitleProvider {
    override val provider = Provider.TOSHO

    override suspend fun search(query: EpisodeQuery) = search(query) {}

    override suspend fun search(query: EpisodeQuery, onHits: (List<SubtitleHit>) -> Unit): List<SubtitleHit> {
        val episode = query.episode.toString().padStart(2, '0')
        suspend fun releases(term: String) = paged("data") { offset ->
            fetch(queryUrl("$base/json/v1/search", "q" to term, "limit" to "100", "offset" to offset.toString()))
        }
        val indexed = releases("${query.title} $episode")
        val anchors = indexed.filter {
            matchesIndexedEpisode(it.string("title").orEmpty(), query, emptySet(), it.toshoSeason())
        }
        val seed = if (anchors.isEmpty()) releases(query.title) else indexed
        val verified = seed.filter {
            matchesIndexedEpisode(it.string("title").orEmpty(), query, emptySet(), it.toshoSeason())
        }
        val episodeIds = verified.mapNotNull { it.obj("series")?.number("anidb_eid") }.distinct()
        val catalog = episodeIds.flatMap { id ->
            val data = optionalLookup { fetch(URI.create("$base/json/v1/episodes/$id")) }?.obj("data")
            if (data?.number("episode_number") == query.episode.toLong()) data.records("releases") else emptyList()
        }
        val aliases = catalog.mapNotNull { it.obj("series")?.string("title") }.filter(String::isNotBlank).toSet()
        val matches = (seed + catalog).filter { release ->
            val name = release.string("title").orEmpty()
            val season = release.toshoSeason()
            matchesIndexedEpisode(name, query, aliases, season) ||
                release.flag("is_batch") && (aliases + query.title).any { titleMatches(name, it) } &&
                (season == null || season == query.season)
        }
        return resolveDetails(matches.distinctBy { it.number("id") }) { release ->
            val id = release.number("id") ?: return@resolveDetails emptyList()
            val detail = optionalLookup { fetch(queryUrl("$base/json", "show" to "torrent", "id" to id.toString()), quick = true) }
            val tracks = detail?.let { parseToshoTracks(it, query, release.toshoSeason(),
                release.number("seeders")?.toDouble(), aliases) }.orEmpty()
            tracks.ifEmpty { listOf(releaseOnly(provider, id, release.string("title"), detail != null)) }.also(onHits)
        }
    }

    private suspend fun fetch(uri: URI, quick: Boolean = false): JsonObject {
        val (final, data) = http.json(uri, activeToshoFeeds::contains, quick = quick)
        if (final.host == "feed.animetosho.net" && final.host != URI.create(base).host) {
            base = "https://${final.host}"
            onRedirect(base)
        }
        return data as? JsonObject ?: throw IOException("AnimeTosho devolvió un JSON inesperado")
    }

    override suspend fun download(hit: SubtitleHit, query: EpisodeQuery) =
        http.subtitle(requireNotNull(hit.url), ::toshoHost, query, hit)
}

private fun toshoHost(host: String) = toshoDomains.any { host == it || host.endsWith(".$it") }

internal fun parseToshoTracks(root: JsonObject, query: EpisodeQuery, season: Int?, score: Double?,
    aliases: Set<String> = emptySet()): List<SubtitleHit> {
    val files = root.records("files")
    val singleFile = files.singleOrNull()
    return files.flatMap fileLoop@ { file ->
        val release = file.string("filename") ?: file.string("name") ?: return@fileLoop emptyList()
        val declared = season ?: root.number("tvdb_season")?.toInt()
        val episode = videoQuery("$release.mkv")
        val rootMatches = file === singleFile && !root.flag("is_batch") &&
            matchesIndexedEpisode(root.string("title").orEmpty(), query, aliases, declared) &&
            (episode == null || matchesEpisodeNumbers(release, episode, query, declared ?: query.season))
        if (!rootMatches && !matchesIndexedEpisode(release, query, aliases, declared)) {
            return@fileLoop emptyList()
        }
        // New releases use torrent-level attachments. A pack may contain more than one episode.
        val attachments = file.records("attachments") +
            if (file === singleFile && !root.flag("is_batch")) root.records("attachments") else emptyList()
        attachments.mapNotNull { attachment ->
            if (attachment.string("type") != "subtitle") return@mapNotNull null
            val info = attachment.obj("info") ?: attachment
            val raw = attachment.string("url") ?: return@mapNotNull null
            val uri = runCatching { checkedUrl(URI.create(raw), ::toshoHost) }.getOrNull() ?: return@mapNotNull null
            val ext = info.string("format")?.lowercase(Locale.ROOT)
            if (ext !in supportedFormats || !uri.path.endsWith(".xz", true) && !uri.path.endsWith(".$ext", true)) {
                return@mapNotNull null
            }
            SubtitleHit(Provider.TOSHO, attachment.string("id") ?: uri.toString(), root.string("title") ?: release,
                languageCode(info.string("language_code")), checkNotNull(ext), uri, attachment.number("size"), seeders = score?.toLong(),
                forced = info.flag("forced"), signs = trackSigns(info.string("language").orEmpty() + " " + info.string("name").orEmpty()),
                default = info.flag("default"), releaseId = root.number("id"))
        }
    }.distinctBy { it.id }
}

private fun JsonObject.toshoSeason() = obj("series")?.number("tvdb_season")?.toInt()
