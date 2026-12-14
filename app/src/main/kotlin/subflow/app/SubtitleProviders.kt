package subflow.app

import java.io.IOException
import java.net.URI
import java.util.Locale
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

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
                languageCode(info.string("language_code")), checkNotNull(ext), uri, attachment.number("size"), score,
                forced = info.flag("forced"), signs = trackSigns(info.string("language").orEmpty() + " " + info.string("name").orEmpty()),
                default = info.flag("default"), releaseId = root.number("id"))
        }
    }.distinctBy { it.id }
}

private fun JsonObject.toshoSeason() = obj("series")?.number("tvdb_season")?.toInt()
private fun JsonObject?.tsukiNames() = listOfNotNull(this?.string("title"), this?.string("english_title"))
    .filter(String::isNotBlank).toSet()

private suspend fun <T> optionalLookup(fetch: suspend () -> T): T? = withTimeoutOrNull(8_000) {
    try {
        fetch()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

private suspend fun resolveDetails(releases: List<JsonObject>,
    lookup: suspend (JsonObject) -> List<SubtitleHit>): List<SubtitleHit> =
    releases.chunked(4).flatMap { batch ->
        coroutineScope { batch.map { release -> async { lookup(release) } }.awaitAll().flatten() }
    }

private suspend fun paged(key: String, fetch: suspend (Int) -> JsonObject): List<JsonObject> {
    val rows = linkedMapOf<Long, JsonObject>()
    var offset = 0
    while (true) {
        val reply = fetch(offset)
        val page = reply.records(key)
        val previous = rows.size
        for (row in page) row.number("id")?.let { rows.putIfAbsent(it, row) }
        offset += page.size
        if (page.size < 100 || rows.size == previous || (reply.number("total") ?: Long.MAX_VALUE) <= offset) {
            return rows.values.toList()
        }
    }
}

private fun releaseOnly(provider: Provider, id: Long, title: String?, checked: Boolean) =
    SubtitleHit(provider, "release-$id", title ?: "Release $id", "und", "",
        unavailable = if (checked) "Sin subtítulos descargables" else TRACKS_UNCHECKED, releaseId = id)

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
        return preferSpanish(searchPage("es,en")) { searchPage(null) }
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
                formatOf(name), score = info.double("ratings")?.takeIf { it > 0 } ?: info.double("download_count"),
                size = file.number("file_size"), forced = info.flag("foreign_parts_only"),
                signs = trackSigns("$release $name"), hearingImpaired = info.flag("hearing_impaired"))
        }
    }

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
        return preferSpanish(searchPage("ES,EN")) { searchPage(null) }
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

private val supportedFormats = subflow.subtitle.SubtitleFormat.entries.map { it.extension }.toSet()

private suspend fun preferSpanish(primary: List<SubtitleHit>, other: suspend () -> List<SubtitleHit>): List<SubtitleHit> {
    if (primary.any { it.spanish && !it.forced && !it.signs }) return primary
    return try {
        primary + other()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (primary.isEmpty()) throw failure
        primary
    }
}

private fun formatOf(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    .takeIf { it in supportedFormats || it == "zip" }.orEmpty()
private fun JsonObject.records(key: String) = (get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
private fun JsonObject.obj(key: String) = get(key) as? JsonObject
private fun JsonObject.primitive(key: String) = get(key) as? JsonPrimitive
private fun JsonObject.string(key: String) = primitive(key)?.content?.takeUnless { it == "null" }
private fun JsonObject.number(key: String) = primitive(key)?.longOrNull
private fun JsonObject.double(key: String) = primitive(key)?.doubleOrNull
private fun JsonObject.flag(key: String) = primitive(key)?.let { it.booleanOrNull == true || it.content == "1" } == true
