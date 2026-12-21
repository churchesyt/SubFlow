package subflow.app

import java.net.URI
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

private const val CAT_BASE = "https://www.subtitlecat.com"
private fun catHost(host: String) = host == "www.subtitlecat.com" || host == "subtitlecat.com"
private val catAnchor = Regex("""<a\b([^>]*)>(.*?)</a\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val catHref = Regex("""\s+href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val catDownload = Regex("""\s+id\s*=\s*["']download_([a-z]{2,3}(?:-[a-z0-9]{2,8})*)["']""", RegexOption.IGNORE_CASE)
private val catNamedEpisode = Regex("""(?i)\b(?:episode|episodio|ep|e)[ ._-]*(\d{1,4})(?:v\d+)?\b""")
private val catTrailingEpisode = Regex("""[ ._-]+(\d{1,4})(?:v\d+)?$""", RegexOption.IGNORE_CASE)
private val catSeason = Regex("""(?i)\b(?:season|temporada|s)[ ._-]*(\d{1,2})\b""")

internal class SubtitleCatProvider(private val http: SubtitleHttp) : SubtitleProvider {
    override val provider = Provider.SUBTITLE_CAT

    override suspend fun search(query: EpisodeQuery) = search(query) {}

    override suspend fun search(query: EpisodeQuery, onHits: (List<SubtitleHit>) -> Unit): List<SubtitleHit> {
        suspend fun find(term: String): List<Pair<URI, String>> {
            val (page, html) = http.html(queryUrl("$CAT_BASE/index.php", "search" to term), ::catHost)
            return subtitleCatReleases(page, html, query)
        }
        val terms = listOf(query.title, "${query.title} ${query.code}", "${query.title} ${query.episode}",
            "${query.title} ${query.episode.toString().padStart(2, '0')}").distinct()
        val releases = terms.flatMap { find(it) }.distinctBy { it.first }
        return releases.take(20).chunked(4).flatMap { batch ->
            coroutineScope {
                batch.map { (release, title) ->
                    async {
                        val (page, html) = http.html(release, ::catHost)
                        subtitleCatTracks(page, html, title).also(onHits)
                    }
                }.awaitAll().flatten()
            }
        }
    }

    override suspend fun download(hit: SubtitleHit, query: EpisodeQuery) =
        http.subtitle(requireNotNull(hit.url), ::catHost, query, hit)
}

internal fun subtitleCatReleases(page: URI, html: String, query: EpisodeQuery): List<Pair<URI, String>> =
    catAnchor.findAll(html).mapNotNull { anchor ->
        val url = catLink(page, anchor) ?: return@mapNotNull null
        val title = anchor.groupValues[2].replace("&amp;", "&").replace("&#039;", "'").trim()
        if (url.path.endsWith(".html", ignoreCase = true) && matchesCatEpisode(title, query)) url to title else null
    }.distinctBy { it.first }.toList()

internal fun subtitleCatTracks(page: URI, html: String, title: String): List<SubtitleHit> =
    catAnchor.findAll(html).mapNotNull { anchor ->
        val language = catDownload.find(anchor.groupValues[1])?.groupValues?.get(1) ?: return@mapNotNull null
        val url = catLink(page, anchor)?.takeIf { it.path.endsWith(".srt", ignoreCase = true) } ?: return@mapNotNull null
        SubtitleHit(Provider.SUBTITLE_CAT, url.path, title, languageCode(language), "srt", url)
    }.distinctBy { it.id }.toList()

private fun matchesCatEpisode(title: String, query: EpisodeQuery): Boolean {
    if (matchesEpisode(title, query)) return true
    if (!titleMatches(title, query.title)) return false
    val season = catSeason.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 1
    val episode = catNamedEpisode.find(title) ?: catTrailingEpisode.find(title.trim())
    return episode?.groupValues?.get(1)?.toIntOrNull() == query.episode && season == query.season
}

private fun catLink(page: URI, anchor: MatchResult): URI? {
    val href = catHref.find(anchor.groupValues[1])?.groupValues?.get(1) ?: return null
    val escaped = href.replace("&amp;", "&").replace(" ", "%20")
        .replace("[", "%5B").replace("]", "%5D")
    return runCatching { checkedUrl(page.resolve(escaped), ::catHost) }.getOrNull()
        ?.takeIf { it.path.startsWith("/subs/") }
}
