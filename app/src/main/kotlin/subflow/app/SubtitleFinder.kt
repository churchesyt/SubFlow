package subflow.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import subflow.translation.android.GeminiKeyStore

internal data class FinderState(
    val open: Boolean = false,
    val title: String = "",
    val season: String = "1",
    val episode: String = "",
    val settings: Boolean = false,
    val enabled: Set<Provider> = setOf(Provider.TOSHO, Provider.TSUKIHIME),
    val keyed: Set<Provider> = emptySet(),
    val base: String = DEFAULT_TOSHO,
    val includeSpecial: Boolean = false,
    val busy: Boolean = false,
    val searching: Boolean = false,
    val searched: Boolean = false,
    val query: EpisodeQuery? = null,
    val results: SearchResults = SearchResults(emptyList(), emptyMap()),
    val message: String? = null,
    val saved: Pair<Uri, DownloadedSubtitle>? = null,
    val pendingSave: DownloadedSubtitle? = null,
    val launchSave: Boolean = false
)

internal class SubtitleFinder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val queue: suspend (DownloadedSubtitle, String) -> Unit
) {
    private val prefs = context.getSharedPreferences("subtitle_finder", Context.MODE_PRIVATE)
    private val keys = listOf(Provider.OPEN, Provider.SUBDL).associateWith {
        GeminiKeyStore(context, "subtitle_finder_${it.name.lowercase()}_secrets")
    }
    private val http = Provider.entries.associateWith { SubtitleHttp() }
    private val search = SubtitleSearch()
    private val mutable = MutableStateFlow(FinderState(enabled = Provider.entries.filterTo(mutableSetOf()) {
        prefs.getBoolean(it.name, it == Provider.TOSHO || it == Provider.TSUKIHIME)
    }, base = runCatching { toshoBase(prefs.getString("tosho_base", null) ?: DEFAULT_TOSHO) }.getOrDefault(DEFAULT_TOSHO)))
    val state = mutable.asStateFlow()
    private var job: Job? = null

    fun edit(change: (FinderState) -> FinderState) = mutable.update(change)

    fun open() {
        edit { it.copy(open = true) }
        scope.launch {
            val available = withContext(Dispatchers.IO) {
                keys.filterValues { runCatching { it.read() != null }.getOrDefault(false) }.keys.toSet()
            }
            edit { it.copy(keyed = available) }
        }
    }

    fun close() {
        job?.cancel()
        edit { it.copy(open = false, settings = false, pendingSave = null, launchSave = false) }
    }

    fun video(uri: Uri?, fallback: String?) {
        open()
        scope.launch {
            val name = withContext(Dispatchers.IO) {
                uri?.takeIf { it.scheme == "content" }?.let {
                    runCatching { context.contentResolver.query(it, arrayOf(OpenableColumns.DISPLAY_NAME),
                        null, null, null)?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } }.getOrNull()
                }
            } ?: fallback
            val guess = name?.let { runCatching { videoQuery(it) }.getOrNull() }
            edit { it.copy(title = guess?.title ?: name?.substringBeforeLast('.')?.take(180) ?: it.title,
                season = guess?.season?.toString() ?: "1", episode = guess?.episode?.toString().orEmpty(),
                searched = false, query = null, results = SearchResults(emptyList(), emptyMap()), saved = null,
                message = if (guess == null) "Completa el título y el episodio del video" else null) }
        }
    }

    fun toggle(provider: Provider, enabled: Boolean) {
        prefs.edit().putBoolean(provider.name, enabled).apply()
        edit { it.copy(enabled = if (enabled) it.enabled + provider else it.enabled - provider) }
    }

    fun saveBase(value: String) {
        runCatching { toshoBase(value) }.onSuccess(::rememberBase)
            .onFailure { edit { state -> state.copy(message = "Base AnimeTosho inválida. Usa https://feed.animetosho.xyz o .net.") } }
    }

    private fun rememberBase(value: String) {
        prefs.edit().putString("tosho_base", value).apply()
        edit { it.copy(base = value) }
    }

    fun saveKey(provider: Provider, value: String?) = work {
        withContext(Dispatchers.IO) { keys.getValue(provider).store(value) }
        search.clear()
        edit { it.copy(keyed = if (value.isNullOrBlank()) it.keyed - provider else it.keyed + provider,
            results = SearchResults(it.results.hits.filterNot { hit -> hit.provider == provider }, emptyMap()),
            message = if (value.isNullOrBlank()) "Clave eliminada" else "Clave guardada") }
    }

    fun find() = work {
        val current = state.value
        val query = EpisodeQuery(current.title.trim(), current.season.toIntOrNull() ?: -1, current.episode.toIntOrNull() ?: -1)
        require(current.enabled.isNotEmpty()) { "Activa al menos un proveedor" }
        val providers = withContext(Dispatchers.IO) { current.enabled.associateWith { provider(it, current.base) } }
        val missing = providers.filterValues { it == null }.keys.associateWith { "Configura la clave en Proveedores" }
        edit { it.copy(searching = true, searched = true, query = query,
            results = SearchResults(emptyList(), missing), saved = null) }
        search.search(providers.values.filterNotNull(), query) { result ->
            edit { it.copy(results = result.copy(errors = result.errors + missing)) }
        }
    }

    fun stopSearch() {
        if (state.value.searching) job?.cancel()
    }

    fun download(hit: SubtitleHit, translate: Boolean, chooseFile: Boolean = false) = work {
        val current = state.value
        val query = checkNotNull(current.query)
        val service = withContext(Dispatchers.IO) { provider(hit.provider, current.base) }
            ?: throw IOException("Configura la clave del proveedor")
        val file = withTimeout(55_000) { service.download(hit, query) }
        when {
            translate && !hit.spanish -> {
                queue(file, hit.language)
                edit { it.copy(open = false, message = null) }
            }
            chooseFile || Build.VERSION.SDK_INT < 29 -> edit { it.copy(pendingSave = file, launchSave = true) }
            else -> {
                val uri = writeDownloads(file)
                edit { it.copy(saved = uri to file, message = "Guardado en Descargas") }
            }
        }
    }

    fun finishSave(uri: Uri?) {
        val file = state.value.pendingSave ?: return
        edit { it.copy(pendingSave = null, launchSave = false) }
        if (uri == null) return
        work {
            write(uri, file)
            edit { it.copy(saved = uri to file, message = "Subtítulo guardado") }
        }
    }

    fun translateSaved() = work {
        val file = state.value.saved?.second ?: return@work
        val language = file.name.substringBeforeLast('.').substringAfterLast('.')
        if (language.substringBefore('-') != "es") {
            queue(file, language)
            edit { it.copy(open = false) }
        }
    }

    private fun provider(provider: Provider, base: String): SubtitleProvider? {
        val client = http.getValue(provider)
        return when (provider) {
            Provider.TOSHO -> AnimeToshoProvider(base, ::rememberBase, client)
            Provider.TSUKIHIME -> TsukiHimeProvider(client)
            Provider.SUBTITLE_CAT -> SubtitleCatProvider(client)
            Provider.OPEN -> runCatching { keys.getValue(provider).read() }.getOrNull()?.let { OpenSubtitlesProvider(it, client) }
            Provider.SUBDL -> runCatching { keys.getValue(provider).read() }.getOrNull()?.let { SubDlProvider(it, client) }
        }
    }

    private suspend fun writeDownloads(file: DownloadedSubtitle): Uri = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, exportMime(file.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("No se pudo crear el archivo en Descargas")
        try {
            write(uri, file)
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1) { "No se pudo publicar el archivo" }
            uri
        } catch (failure: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
    }

    private suspend fun write(uri: Uri, file: DownloadedSubtitle) = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openOutputStream(uri, "w") ?: throw IOException("No se pudo guardar el archivo")
        stream.use { it.write(file.bytes) }
    }

    private fun work(action: suspend () -> Unit) {
        if (job?.isActive == true || state.value.pendingSave != null) return
        job = scope.launch {
            edit { it.copy(busy = true, message = null) }
            try {
                action()
            } catch (_: TimeoutCancellationException) {
                edit { it.copy(message = "Tiempo de espera agotado") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                edit { it.copy(message = providerError(failure)) }
            } finally {
                edit { it.copy(busy = false, searching = false) }
            }
        }
    }
}
