package subflow.app

import java.util.Locale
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

internal suspend fun <T> optionalLookup(fetch: suspend () -> T): T? = withTimeoutOrNull(8_000) {
    try {
        fetch()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal suspend fun resolveDetails(releases: List<JsonObject>,
    lookup: suspend (JsonObject) -> List<SubtitleHit>): List<SubtitleHit> =
    releases.chunked(4).flatMap { batch ->
        coroutineScope { batch.map { release -> async { lookup(release) } }.awaitAll().flatten() }
    }

internal suspend fun paged(key: String, fetch: suspend (Int) -> JsonObject): List<JsonObject> {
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

internal fun releaseOnly(provider: Provider, id: Long, title: String?, checked: Boolean) =
    SubtitleHit(provider, "release-$id", title ?: "Release $id", "und", "",
        unavailable = if (checked) "Sin subtítulos descargables" else TRACKS_UNCHECKED, releaseId = id)

internal val supportedFormats = subflow.subtitle.SubtitleFormat.entries.map { it.extension }.toSet()

internal suspend fun preferSpanish(primary: List<SubtitleHit>, other: suspend () -> List<SubtitleHit>): List<SubtitleHit> {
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

internal fun formatOf(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    .takeIf { it in supportedFormats || it == "zip" }.orEmpty()
internal fun JsonObject.records(key: String) = (get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
internal fun JsonObject.obj(key: String) = get(key) as? JsonObject
internal fun JsonObject.primitive(key: String) = get(key) as? JsonPrimitive
internal fun JsonObject.string(key: String) = primitive(key)?.content?.takeUnless { it == "null" }
internal fun JsonObject.number(key: String) = primitive(key)?.longOrNull
internal fun JsonObject.double(key: String) = primitive(key)?.doubleOrNull
internal fun JsonObject.flag(key: String) = primitive(key)?.let { it.booleanOrNull == true || it.content == "1" } == true
