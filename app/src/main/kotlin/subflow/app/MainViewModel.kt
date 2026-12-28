package subflow.app

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import subflow.subtitle.SubtitleDocument
import subflow.translation.android.EngineKind
import subflow.translation.android.MlKitEngine
import subflow.translation.android.TranslateGemmaVariant

internal data class Preview(val id: String, val document: SubtitleDocument)

internal class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SubFlowApplication
    private val repository = app.repository
    private val prefs = app.getSharedPreferences("subflow_options", Context.MODE_PRIVATE)
    private val codec = Json { ignoreUnknownKeys = true }
    val jobs = repository.jobs
    val active = app.activeJob.asStateFlow()
    val localModelsSupported = app.localModels.supported
    fun gemmaLimitation(variant: TranslateGemmaVariant) = app.engines.translateGemma.limitation(variant)
    fun availableEngines() = EngineKind.entries.filter { it.gemma?.let(::gemmaLimitation) == null }
    fun gemmaInstalled(variant: TranslateGemmaVariant) = app.engines.translateGemma.installed(variant)
    fun gemmaDownloadedBytes(variant: TranslateGemmaVariant) = app.engines.translateGemma.downloadedBytes(variant)

    fun deleteGemma(variant: TranslateGemmaVariant) = task {
        check(active.value == null) { "Pausa la cola antes de eliminar el modelo" }
        app.engines.translateGemma.delete(variant)
        _message.value = "${variant.label} eliminado del dispositivo"
    }
    private val _installedModels = MutableStateFlow<Set<LocalModel>>(emptySet())
    val installedModels = _installedModels.asStateFlow()
    private val _modelDownload = MutableStateFlow<ModelDownload?>(null)
    val modelDownload = _modelDownload.asStateFlow()
    private var downloadJob: Job? = null

    private val _config = MutableStateFlow(runCatching {
        codec.decodeFromString<JobConfig>(prefs.getString("configuration", "").orEmpty())
    }.getOrDefault(JobConfig()))
    val config = _config.asStateFlow()
    private val _theme = MutableStateFlow(ThemeMode.entries.find { it.name == prefs.getString("theme", null) }
        ?: ThemeMode.DARK)
    val theme = _theme.asStateFlow()
    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected = _selected.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _geminiKeyCount = MutableStateFlow(0)
    val geminiKeyCount = _geminiKeyCount.asStateFlow()
    private val _groqKeyStored = MutableStateFlow(false)
    val groqKeyStored = _groqKeyStored.asStateFlow()
    private val _preview = MutableStateFlow<Preview?>(null)
    val preview = _preview.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    val finder = SubtitleFinder(app, viewModelScope) { subtitle, language ->
        val job = repository.importBytes(subtitle.name, subtitle.bytes)
        _selected.value = _selected.value + job.id
        if (language != "und" && languageSupported(language, config.value.kind)) {
            configure { it.copy(language = language) }
        } else if (language != "und" && languageSupported(language, EngineKind.ML_KIT)) {
            configure { it.copy(engine = EngineKind.ML_KIT.name, language = language) }
        }
        _message.value = "Subtítulo añadido. Revisa el idioma antes de traducir."
        job.id
    }

    init {
        viewModelScope.launch {
            try {
                repository.load()
                _installedModels.value = app.localModels.installed()
                _selected.value = jobs.value.filter { it.config == null }.map { it.id }.toSet() + _selected.value
                withContext(Dispatchers.IO) {
                    _geminiKeyCount.value = app.engines.geminiKey.readKeys().size
                    _groqKeyStored.value = app.engines.groqKey.read() != null
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                _message.value = failure.message ?: "No se pudo abrir el historial"
            }
        }
    }

    fun configure(edit: (JobConfig) -> JobConfig) {
        val updated = edit(_config.value)
        _config.value = updated
        prefs.edit().putString("configuration", codec.encodeToString(updated)).apply()
    }

    fun setTheme(mode: ThemeMode) {
        _theme.value = mode
        prefs.edit().putString("theme", mode.name).apply()
    }

    fun toggle(id: String) {
        val ids = _selected.value
        _selected.value = if (id in ids) ids - id else ids + id
    }

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        // Imports from the share sheet can arrive while another UI operation is running.
        viewModelScope.launch {
            val errors = mutableListOf<String>()
            var imported = 0
            for (uri in uris.distinct()) {
                try {
                    val job = repository.importFile(uri)
                    _selected.value = _selected.value + job.id
                    imported++
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    errors += failure.message ?: "Archivo no disponible"
                }
            }
            _message.value = if (errors.isEmpty()) "$imported archivo(s) en la cola"
                else (listOf("$imported archivo(s) en la cola") + errors.take(3)).joinToString("\n")
        }
    }

    fun addGeminiKeys(input: String) = task {
        _geminiKeyCount.value = withContext(Dispatchers.IO) {
            app.engines.geminiKey.updateKeys { it + input.lines() }
        }
        _message.value = "Claves de Gemini guardadas"
    }

    fun removeGeminiKey(index: Int) = task {
        _geminiKeyCount.value = withContext(Dispatchers.IO) {
            app.engines.geminiKey.updateKeys { keys -> keys.filterIndexed { position, _ -> position != index } }
        }
        _message.value = "Clave eliminada"
    }

    fun saveGroqKey(key: String?) = task {
        withContext(Dispatchers.IO) {
            app.engines.groqKey.store(key)
            _groqKeyStored.value = app.engines.groqKey.read() != null
        }
        _message.value = if (key.isNullOrBlank()) "Clave eliminada" else "Clave guardada"
    }

    fun startSelected() = task {
        require(active.value == null) { "Ya hay una traducción en curso" }
        val ids = jobs.value.filter { it.id in _selected.value && it.config == null }.asReversed().map { it.id }
        if (ids.isEmpty()) return@task
        val draft = _config.value
        val config = if (draft.kind.englishOnly) draft.copy(language = "en") else draft
        config.options()
        config.createEngine(app.engines).use { engine ->
            require(engine.supportsSource(config.language)) { "El motor no admite este idioma" }
        }
        if (config.kind.cloud) {
            require(withContext(Dispatchers.IO) {
                if (config.kind == EngineKind.GEMINI) app.engines.geminiKey.readKeys().isNotEmpty()
                else app.engines.groqKey.read() != null
            }) {
                "Guarda una clave del motor antes de traducir"
            }
        }
        for (id in ids) repository.update(id) { it.copy(config = config, error = null) }
        _selected.value = _selected.value - ids.toSet()
        TranslationService.start(app, ids)
    }

    fun resume(ids: List<String>) = task {
        require(active.value == null) { "Ya hay una traducción en curso" }
        TranslationService.start(app, ids)
    }

    fun reconfigure(id: String) = task {
        require(active.value == null) { "Ya hay una traducción en curso" }
        repository.update(id) {
            require(it.status == JobStatus.FAILED && it.replacements.isEmpty())
            it.copy(config = null, status = JobStatus.PENDING, error = null)
        }
        _selected.value = _selected.value + id
    }

    fun pause() {
        if (active.value != null) TranslationService.pause(app)
    }

    fun cancelTranslation(id: String) {
        if (active.value?.id == id) TranslationService.cancelFile(app, id)
    }

    fun removeFromQueue(id: String) = task {
        repository.removeQueued(id)
        _selected.value = _selected.value - id
        _message.value = "Archivo quitado de la cola"
    }

    fun showPreview(id: String) = task {
        val job = repository.get(id) ?: return@task
        _preview.value = Preview(id, repository.document(job))
    }

    fun closePreview() {
        _preview.value = null
    }

    fun downloadModel(model: LocalModel) {
        if (_busy.value || _modelDownload.value != null) return
        _modelDownload.value = ModelDownload(model)
        downloadJob = viewModelScope.launch {
            try {
                app.localModels.download(model) { fraction ->
                    _modelDownload.value = ModelDownload(model, fraction)
                }
                _message.value = "${model.title} disponible sin conexión"
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                _message.value = failure.message ?: "No se pudo descargar el modelo"
            } finally {
                withContext(NonCancellable) {
                    _installedModels.value = app.localModels.installed()
                    _modelDownload.value = null
                }
            }
        }
    }

    fun cancelModelDownload() {
        downloadJob?.cancel()
    }

    fun deleteModel(model: LocalModel) = task {
        app.localModels.delete(model)
        _installedModels.value = app.localModels.installed()
        _message.value = "${model.title} eliminado del dispositivo"
    }

    suspend fun suggestLine(job: SubtitleJob, cueId: Int, textId: Int, draft: String?, model: LocalModel): String {
        val preview = requireNotNull(_preview.value?.takeIf { it.id == job.id })
        val cues = preview.document.cues
        val index = cues.indexOfFirst { it.id == cueId }
        check(index >= 0)
        val cue = cues[index]
        val position = cue.text.indexOfFirst { it.id == textId }
        check(position >= 0)
        val original = cue.text[position].text
        val speaker = SPEAKER_PREFIX.find(original)?.value.orEmpty()
        val source = original.drop(speaker.length)
        val glossaryOptions = listOfNotNull(_config.value.options(), job.config?.options())
        for (options in glossaryOptions) {
            val term = options.glossary.firstOrNull { it.source.equals(source, ignoreCase = true) } ?: continue
            val proposed = speaker + if (options.preserveProperNames && term.properName) source else term.spanish
            preview.document.validateReplacements(mapOf(textId to proposed))
            return proposed
        }
        val before = listOfNotNull(cues.getOrNull(index - 1)?.text, cue.text.take(position))
            .flatten().joinToString(" ") { it.text }.takeLast(180)
        val after = listOfNotNull(cue.text.drop(position + 1), cues.getOrNull(index + 1)?.text)
            .flatten().joinToString(" ") { it.text }.take(180)
        val language = job.config?.language ?: "en"
        val prompt = localReviewPrompt(model, language, source, draft, before, after)
        val raw = try {
            app.localModels.suggest(model, prompt)
        } catch (failure: LinkageError) {
            throw IllegalStateException("El motor local no pudo iniciarse en este dispositivo", failure)
        }
        val line = raw.substringAfterLast("</think>").lineSequence().map(String::trim).filter(String::isNotBlank)
            .toList().singleOrNull()
        require(line != null && '<' !in line && '>' !in line && line.none(Char::isISOControl)) {
            "El modelo no devolvió una propuesta de una sola línea"
        }
        val proposed = speaker + if (speaker.isEmpty()) line else line.replaceFirst(SPEAKER_PREFIX, "")
        preview.document.validateReplacements(mapOf(textId to proposed))
        return proposed
    }

    fun deleteTranslation(id: String) = deleteTranslations(listOf(id))

    fun deleteTranslations(ids: List<String>) = task {
        for (id in ids) {
            repository.deleteTranslation(id)
            if (_preview.value?.id == id) _preview.value = null
        }
        _message.value = if (ids.size == 1) "Traducción borrada del historial"
            else "${ids.size} traducciones borradas del historial"
    }

    suspend fun saveEdits(id: String, changes: Map<Int, String>): String? {
        return try {
            val preview = requireNotNull(_preview.value?.takeIf { it.id == id })
            require(changes.values.none(String::isBlank)) { "Escribe texto para cada fragmento" }
            preview.document.validateReplacements(changes)
            repository.update(id) {
                require(it.status == JobStatus.DONE) { "El archivo todavía se está traduciendo" }
                it.copy(replacements = it.replacements + changes)
            }
            null
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            failure.message ?: "No se pudieron guardar los cambios"
        }
    }

    fun export(id: String, uri: Uri) = task {
        val job = repository.get(id) ?: return@task
        repository.export(job, uri)
        _message.value = "Guardado ${job.outputName}"
    }

    fun exportAll(uri: Uri) = task {
        val completed = jobs.value.filter { it.status == JobStatus.DONE }
        if (completed.isEmpty()) return@task
        val folder = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        var count = 0
        val failures = mutableListOf<String>()
        for (job in completed) {
            try {
                val bytes = repository.document(job).write(job.replacements)
                val destination = withContext(Dispatchers.IO) {
                    DocumentsContract.createDocument(app.contentResolver, folder, exportMime(job.outputName), job.outputName)
                } ?: error("No se pudo crear ${job.outputName}")
                repository.export(job, destination, bytes)
                count++
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                failures += job.outputName
            }
        }
        _message.value = if (failures.isEmpty()) "$count archivo(s) guardados"
            else "$count guardado(s). Fallaron ${failures.take(3).joinToString()}"
    }

    fun clearMessage(text: String) {
        if (_message.value == text) _message.value = null
    }

    fun languageSupported(language: String, kind: EngineKind): Boolean = when (kind) {
        EngineKind.ML_KIT -> MlKitEngine().supportsSource(language)
        EngineKind.GEMINI, EngineKind.GROQ -> language != "es"
        else -> language == "en"
    }

    private fun task(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                block()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                _message.value = failure.message ?: "No se pudo completar la operación"
            } finally {
                _busy.value = false
            }
        }
    }
}
