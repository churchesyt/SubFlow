package subflow.app

import java.net.URI
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

internal enum class Provider(val label: String) {
    TOSHO("AnimeTosho"), TSUKIHIME("TsukiHime"), OPEN("OpenSubtitles"), SUBDL("SubDL"),
    SUBTITLE_CAT("Subtitle Cat")
}

internal data class EpisodeQuery(val title: String, val season: Int, val episode: Int, val allLanguages: Boolean = false) {
    init {
        require(title.isNotBlank() && title.length <= 180 && season in 0..99 && episode in 1..9999) {
            "Introduce un título y un episodio válidos"
        }
    }

    val code get() = "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
}

internal data class SubtitleHit(
    val provider: Provider, val id: String, val release: String, val language: String,
    val format: String, val url: URI? = null, val size: Long? = null, val score: Double? = null,
    val forced: Boolean = false, val signs: Boolean = false, val default: Boolean = false,
    val hearingImpaired: Boolean = false, val unavailable: String? = null, val releaseId: Long? = null,
    val downloads: Long? = null, val seeders: Long? = null
) {
    val spanish get() = language.substringBefore('-') == "es"
    val resultKey get() = "${provider.name}:${releaseId?.toString() ?: release}:$id"
}

internal interface SubtitleProvider {
    val provider: Provider
    suspend fun search(query: EpisodeQuery): List<SubtitleHit>
    suspend fun search(query: EpisodeQuery, onHits: (List<SubtitleHit>) -> Unit): List<SubtitleHit> = search(query)
    suspend fun download(hit: SubtitleHit, query: EpisodeQuery): DownloadedSubtitle
}

internal data class SearchResults(val hits: List<SubtitleHit>, val errors: Map<Provider, String>)
internal data class DownloadedSubtitle(val name: String, val bytes: ByteArray)
internal const val TRACKS_UNCHECKED = "No se pudieron comprobar las pistas"

internal class SubtitleSearch(private val timeoutMs: Long = 55_000) {
    private val cache = linkedMapOf<Pair<Provider, EpisodeQuery>, Pair<Long, List<SubtitleHit>>>()

    fun clear() = cache.clear()

    suspend fun search(providers: List<SubtitleProvider>, query: EpisodeQuery,
        onProgress: (SearchResults) -> Unit = {}): SearchResults = supervisorScope {
        val hits = linkedMapOf<String, SubtitleHit>()
        val errors = linkedMapOf<Provider, String>()
        val lock = Any()
        fun snapshot() = SearchResults(hits.values.sortedWith(compareBy<SubtitleHit> { it.unavailable != null }
            .thenBy { if (it.spanish) 0 else if (it.language == "en") 1 else 2 }
            .thenByDescending { it.default }.thenByDescending { it.score ?: 0.0 }
            .thenByDescending { it.downloads ?: it.seeders ?: 0L }), errors.toMap())
        fun publish(provider: Provider, added: List<SubtitleHit> = emptyList(), error: String? = null) = synchronized(lock) {
            for (hit in added) hits[hit.resultKey] = hit
            if (error != null) errors[provider] = error
            onProgress(snapshot())
        }
        providers.map { service ->
            async {
                val key = service.provider to query
                val cached = cache[key]?.takeIf { System.nanoTime() - it.first < 300_000_000_000L }
                try {
                    val complete = cached?.second ?: withTimeoutOrNull(timeoutMs) {
                        service.search(query) { publish(service.provider, it) }
                    }
                    if (complete == null) {
                        publish(service.provider, error = "Tiempo de espera agotado. Se conservaron las pistas encontradas.")
                    } else {
                        if (cached == null && complete.none { it.unavailable == TRACKS_UNCHECKED }) {
                            if (cache.size >= 48) cache.remove(cache.keys.first())
                            cache[key] = System.nanoTime() to complete
                        }
                        publish(service.provider, complete)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    publish(service.provider, error = providerError(failure))
                }
            }
        }.awaitAll()
        snapshot()
    }
}

private val numberedEpisode = Regex("""(?i)\bS(\d{1,2})[ ._-]*E(\d{1,4})(?:v\d+)?\b""")
private val dashEpisode = Regex("""\s+-\s+(\d{1,4})(?:v\d+)?(?=\s|\[|\(|\.|$)""", RegexOption.IGNORE_CASE)
private val seasonNumber = Regex("""(?i)\b(?:season|temporada|s)[ ._-]*(\d{1,2})\b""")
private val tags = Regex("""\[[^\]]*]""")

internal fun videoQuery(name: String): EpisodeQuery? {
    val stem = name.substringBeforeLast('.').replace('_', ' ').replace('.', ' ').replace(tags, " ")
    val match = numberedEpisode.find(stem) ?: dashEpisode.find(stem) ?: return null
    val numbered = match.groupValues.size == 3
    val title = stem.substring(0, match.range.first).trim(' ', '-')
    if (title.isBlank()) return null
    val season = if (numbered) match.groupValues[1].toInt()
    else seasonNumber.find(title)?.groupValues?.get(1)?.toInt() ?: 1
    val cleanTitle = title.replace(seasonNumber, "").trim().take(180)
    val number = match.groupValues.last().toInt()
    return if (number > 0 && cleanTitle.isNotBlank()) EpisodeQuery(cleanTitle, season, number) else null
}

internal fun titleMatches(actual: String, query: String): Boolean {
    val tokens = words(query).split(' ').filter(String::isNotEmpty)
    return tokens.isNotEmpty() && " ${words(actual)} ".contains(" ${tokens.joinToString(" ")} ")
}

internal fun matchesEpisode(release: String, query: EpisodeQuery, declaredSeason: Int? = null): Boolean {
    val video = videoQuery("$release.mkv") ?: return false
    return titleMatches(video.title, query.title) && matchesEpisodeNumbers(release, video, query, declaredSeason)
}

internal fun matchesIndexedEpisode(release: String, query: EpisodeQuery, aliases: Set<String>, season: Int?): Boolean {
    val video = videoQuery("$release.mkv") ?: return false
    return matchesEpisodeNumbers(release, video, query, season) &&
        (aliases + query.title).any { titleMatches(release, it) }
}

internal fun matchesEpisodeNumbers(release: String, video: EpisodeQuery, query: EpisodeQuery, declaredSeason: Int?): Boolean {
    val explicitSeason = numberedEpisode.containsMatchIn(release) || seasonNumber.containsMatchIn(release)
    return video.episode == query.episode &&
        (if (explicitSeason) video.season else declaredSeason ?: 1) == query.season
}

internal fun safeOutputName(query: EpisodeQuery, language: String, extension: String): String {
    val title = query.title.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }
        .joinToString("").trim(' ', '.').take(110).ifBlank { "Subtítulo" }
    return "$title - ${query.code}.${languageCode(language)}.$extension"
}

private val isoLanguages by lazy {
    Locale.getISOLanguages().associateBy { Locale.forLanguageTag(it).isO3Language }
}

internal fun languageCode(value: String?): String {
    val code = value.orEmpty().trim().lowercase(Locale.ROOT).replace('_', '-')
    return when (code) {
        "spa", "esp", "spl", "es-la", "spanish", "español", "la" -> "es"
        "pob", "pb", "brazilian portuguese" -> "pt-br"
        "english" -> "en"
        "chi" -> "zh"
        "fre" -> "fr"
        "ger" -> "de"
        "jpn" -> "ja"
        else -> if (code.length == 3) isoLanguages[code] ?: "und"
        else code.takeIf { it.matches(Regex("[a-z]{2}(-[a-z0-9]{2,8})?")) } ?: "und"
    }
}

internal fun trackSigns(value: String) =
    Regex("""(?i)\b(signs(?:\s*(?:&|and|/)\s*songs)?|songs only|carteles|letreros)\b""").containsMatchIn(value)

private fun words(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

internal fun providerError(failure: Exception): String {
    val noSpace = generateSequence<Throwable>(failure) { it.cause }.take(8).any {
        val message = it.message.orEmpty()
        message.contains("ENOSPC", true) || message.contains("no space left", true)
    }
    if (noSpace) return "Espacio insuficiente para guardar el subtítulo"
    return when (failure) {
        is java.net.UnknownHostException -> "No hay conexión con el proveedor"
        is java.net.SocketTimeoutException -> "Tiempo de espera agotado"
        else -> failure.message?.takeUnless {
            it.isBlank() || it.length > 160 || it.contains("https://", true) || it.contains("api_key", true)
        } ?: "No se pudo completar la operación"
    }
}
