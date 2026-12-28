package subflow.app

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.tukaani.xz.XZInputStream
import subflow.subtitle.SubtitleFormat
import subflow.subtitle.SubtitleParser

internal class SubtitleHttp(private val minimumIntervalMs: Long = 700) {
    private val mutex = Mutex()
    private var nextMs: Long? = null

    suspend fun image(uri: URI, hosts: (String) -> Boolean): ByteArray =
        request(uri, hosts, quick = true) { _, input, _, _ -> readBytes(input, 512 * 1024) }

    suspend fun html(uri: URI, hosts: (String) -> Boolean): Pair<URI, String> =
        request(uri, hosts, quick = true) { final, input, _, _ ->
            final to readBytes(input, 2 * 1024 * 1024).decodeToString()
        }

    suspend fun json(uri: URI, hosts: (String) -> Boolean, headers: Map<String, String> = emptyMap(),
        post: String? = null, quick: Boolean = false): Pair<URI, JsonElement> =
        request(uri, hosts, headers, post, quick) { final, input, _, _ ->
            final to Json.parseToJsonElement(readBytes(input, 6 * 1024 * 1024).decodeToString())
        }

    suspend fun subtitle(uri: URI, hosts: (String) -> Boolean, query: EpisodeQuery, hit: SubtitleHit): DownloadedSubtitle =
        request(uri, hosts) { final, input, contentType, length ->
            if (contentType?.startsWith("text/html", ignoreCase = true) == true) throw IOException("El enlace apunta a una página")
            if (length > MAX_WIRE_BYTES) throw IOException("La descarga supera 12 MiB")
            val bounded = LimitedInput(input, MAX_WIRE_BYTES, length).buffered()
            val subtitle = decodeSubtitle(bounded, final.path, query, hit)
            // Drain to confirm Content-Length even when an archive ends before the response.
            val scratch = ByteArray(8192)
            while (bounded.read(scratch) >= 0) Unit
            subtitle
        }

    private suspend fun <T> request(uri: URI, hosts: (String) -> Boolean, headers: Map<String, String> = emptyMap(),
        post: String? = null, quick: Boolean = false, read: (URI, InputStream, String?, Long) -> T): T {
        val attempts = if (post != null || quick) 1 else 3
        repeat(attempts) { attempt ->
            while (true) {
                val wait = mutex.withLock {
                    val now = System.nanoTime() / 1_000_000
                    val remaining = nextMs?.minus(now) ?: 0L
                    if (remaining <= 0) nextMs = now + minimumIntervalMs
                    remaining
                }
                if (wait > 15_000) throw IOException("El proveedor pidió esperar antes de volver a intentar")
                if (wait <= 0) break
                delay(wait)
            }
            try {
                return runInterruptible(Dispatchers.IO) { exchange(uri, hosts, headers, post, quick, read) }
            } catch (failure: IOException) {
                val transient = when (failure) {
                    is HttpFailure -> failure.status == 429 || failure.status in 500..599
                    is java.net.SocketTimeoutException, is java.net.SocketException -> true
                    else -> false
                }
                if (!transient) throw failure
                val waitMs = (failure as? HttpFailure)?.waitMs ?: ((1_000L shl attempt) + kotlin.random.Random.nextLong(250))
                if (!quick || failure is HttpFailure) mutex.withLock {
                    val until = System.nanoTime() / 1_000_000 + waitMs
                    nextMs = maxOf(nextMs ?: until, until)
                }
                if (attempt == attempts - 1) throw failure
            }
        }
        error("Sin respuesta del proveedor")
    }

    private fun <T> exchange(start: URI, hosts: (String) -> Boolean, headers: Map<String, String>, post: String?, quick: Boolean,
        read: (URI, InputStream, String?, Long) -> T): T {
        var uri = start
        repeat(5) {
            checkedUrl(uri, hosts)
            val connection = uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = if (quick) 4_000 else 7_000
                connection.readTimeout = if (quick) 5_000 else 12_000
                connection.setRequestProperty("User-Agent", "SubFlow v0.1.0")
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (uri.host.equals(start.host, true)) headers.forEach { (key, value) ->
                    connection.setRequestProperty(key, value)
                }
                if (post != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(post.encodeToByteArray()) }
                }
                val code = connection.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: throw IOException("Redirección sin destino")
                    val redirected = uri.resolve(location)
                    if (post != null && (!redirected.host.equals(uri.host, true) || code !in listOf(307, 308))) {
                        throw IOException("Redirección inesperada en la solicitud de descarga")
                    }
                    uri = redirected
                } else {
                    if (code != 200) throw HttpFailure(code, retryAfter(connection.getHeaderField("Retry-After")))
                    return connection.inputStream.use { read(uri, it, connection.contentType, connection.contentLengthLong) }
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Demasiadas redirecciones")
    }
}

private class HttpFailure(val status: Int, val waitMs: Long?) : IOException(when (status) {
    401, 403 -> "El proveedor rechazó la clave o el acceso"
    404, 410 -> "El archivo ya no está disponible"
    429 -> "Cuota o límite de solicitudes del proveedor"
    else -> "Proveedor HTTP $status"
})

private fun retryAfter(value: String?): Long? {
    if (value == null) return null
    val duration = value.trim().toLongOrNull()?.coerceIn(0, 86_400)?.times(1000)
        ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli() - System.currentTimeMillis() }.getOrNull()
    return duration?.coerceIn(0, 86_400_000)
}

internal fun checkedUrl(uri: URI, hosts: (String) -> Boolean): URI {
    require(uri.scheme.equals("https", true) && uri.userInfo == null && uri.fragment == null &&
        (uri.port == -1 || uri.port == 443) && uri.host?.lowercase(Locale.ROOT)?.let(hosts) == true) {
        "URL de subtítulos inválida"
    }
    return uri
}

internal fun queryUrl(base: String, vararg parameters: Pair<String, String>): URI =
    URI.create(base + "?" + parameters.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" })

private const val MAX_WIRE_BYTES = 12 * 1024 * 1024
internal const val MAX_SUBTITLE_BYTES = 32 * 1024 * 1024

internal fun decodeSubtitle(input: InputStream, path: String, query: EpisodeQuery, hit: SubtitleHit): DownloadedSubtitle {
    val stream = input.buffered()
    stream.mark(8)
    val magic = ByteArray(6)
    var count = 0
    while (count < magic.size) {
        val read = stream.read(magic, count, magic.size - count)
        if (read < 0) break
        count += read
    }
    stream.reset()
    val raw = when {
        count == 6 && magic.contentEquals(byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0)) ||
            path.endsWith(".xz", true) -> {
            try {
                readBytes(XZInputStream(stream, 32 * 1024), MAX_SUBTITLE_BYTES)
            } catch (failure: IOException) {
                throw IOException("Archivo XZ corrupto, incompleto o demasiado grande", failure)
            }
        }
        count >= 4 && magic[0] == 0x50.toByte() && magic[1] == 0x4b.toByte() || path.endsWith(".zip", true) ->
            readZip(stream, query)
        else -> readBytes(stream, MAX_SUBTITLE_BYTES)
    }
    val hint = SubtitleFormat.entries.firstOrNull { it.extension.equals(hit.format, true) }?.extension
    val document = try {
        SubtitleParser.parse(raw, hint?.let { "subtitle.$it" }.orEmpty())
    } catch (failure: IllegalArgumentException) {
        throw IOException("La descarga no contiene un subtítulo compatible", failure)
    }
    require(document.cues.any { it.text.isNotEmpty() }) { "La descarga no contiene un subtítulo compatible" }
    val utf8 = document.normalizedUtf8()
    require(utf8.size <= MAX_SUBTITLE_BYTES) { "El subtítulo en UTF-8 supera 32 MiB" }
    return DownloadedSubtitle(safeOutputName(query, hit.language, document.format.extension), utf8)
}

private fun readZip(input: InputStream, query: EpisodeQuery): ByteArray {
    val zip = ZipInputStream(input)
    var single: ByteArray? = null
    var candidates = 0
    var total = 0
    for (index in 0..128) {
        val entry = zip.nextEntry ?: break
        if (index == 128) throw IOException("El ZIP contiene demasiadas entradas")
        val data = readBytes(zip, MAX_SUBTITLE_BYTES - total)
        total += data.size
        val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
        if (entry.isDirectory || SubtitleFormat.entries.none { name.endsWith(".${it.extension}", true) }) continue
        val episode = videoQuery(name)
        if (episode?.season == query.season && episode.episode == query.episode) return data
        if (episode == null) {
            candidates++
            single = data
        }
    }
    return single?.takeIf { candidates == 1 } ?: throw IOException("El ZIP no contiene una pista inequívoca para el episodio")
}

private fun readBytes(input: InputStream, limit: Int): ByteArray {
    val buffer = ByteArray(8192)
    return ByteArrayOutputStream().use { output ->
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > limit) throw IOException("Archivo demasiado grande")
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
}

private class LimitedInput(input: InputStream, private val limit: Int, private val expected: Long) : FilterInputStream(input) {
    private var count = 0
    override fun read(): Int = super.read().also { record(if (it < 0) -1 else 1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also(::record)

    private fun record(read: Int) {
        if (read > 0) count += read
        if (count > limit) throw IOException("Archivo demasiado grande")
        if (read < 0 && expected >= 0 && count.toLong() != expected) throw IOException("Descarga incompleta")
    }
}
