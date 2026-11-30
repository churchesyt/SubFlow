package subflow.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import subflow.subtitle.SubtitleDocument
import subflow.subtitle.SubtitleParser

internal class JobRepository(context: Context) {
    private val resolver = context.contentResolver
    private val folder = File(context.noBackupFilesDir, "subtitles")
    private val gate = Mutex()
    private val codec = Json { ignoreUnknownKeys = true }
    private val state = MutableStateFlow<List<SubtitleJob>>(emptyList())
    val jobs = state.asStateFlow()
    private var loaded = false

    suspend fun load() = withContext(Dispatchers.IO) {
        gate.withLock {
            if (loaded) return@withLock
            check(folder.isDirectory || folder.mkdirs()) { "No se pudo abrir el historial" }
            state.value = folder.listFiles().orEmpty().filter(File::isDirectory).mapNotNull { child ->
                if (child.name.startsWith(DELETED_PREFIX)) {
                    purgeDeleted(child)
                    return@mapNotNull null
                }
                runCatching {
                    val json = AtomicFile(File(child, "job.json")).readFully().decodeToString()
                    val job = codec.decodeFromString<SubtitleJob>(json)
                    require(job.id == child.name)
                    if (job.status == JobStatus.TRANSLATING) job.copy(status = JobStatus.PAUSED) else job
                }.getOrNull()
            }.sortedByDescending { it.created }
            loaded = true
        }
    }

    suspend fun deleteTranslation(id: String) = removeJob(id) {
        require(it.status == JobStatus.DONE) { "Solo se pueden borrar traducciones terminadas" }
        true
    }

    suspend fun removeQueued(id: String) = removeJob(id) {
        require(it.status != JobStatus.TRANSLATING && it.status != JobStatus.DONE) {
            "El archivo cambió de estado. Usa los controles de su traducción."
        }
        true
    }

    suspend fun removeCancelled(id: String) = removeJob(id) { it.status == JobStatus.TRANSLATING }

    private suspend fun removeJob(id: String, canRemove: (SubtitleJob) -> Boolean) = withContext(Dispatchers.IO) {
        load()
        gate.withLock {
            val job = state.value.firstOrNull { it.id == id } ?: return@withLock
            if (!canRemove(job)) return@withLock
            val directory = File(folder, job.id)
            val deleted = File(folder, "$DELETED_PREFIX${job.id}")
            check(directory.renameTo(deleted)) { "No se pudo borrar ${job.name} del historial" }
            state.value = state.value.filterNot { it.id == id }
            purgeDeleted(deleted)
        }
    }

    suspend fun beginTranslation(id: String): SubtitleJob? = withContext(Dispatchers.IO) {
        load()
        gate.withLock {
            val current = state.value.firstOrNull { it.id == id } ?: return@withLock null
            if (current.config == null || current.status == JobStatus.DONE) return@withLock null
            current.copy(status = JobStatus.TRANSLATING, error = null).also(::replace)
        }
    }

    private fun purgeDeleted(directory: File) {
        for (name in listOf("source", "job.json", "job.json.new", "job.json.bak")) {
            File(directory, name).delete()
        }
        directory.delete()
    }

    suspend fun importFile(uri: Uri): SubtitleJob = withContext(Dispatchers.IO) {
        load()
        require(uri.scheme == "content") { "Selecciona un archivo con el explorador de Android" }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }?.trim()?.takeIf { it.isNotEmpty() } ?: "subtitulo"
        val safeName = name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("")
        val input = requireNotNull(resolver.openInputStream(uri)) { "No se pudo abrir $safeName" }
        val bytes = input.use {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                ensureActive()
                val count = it.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_SUBTITLE_BYTES) { "$safeName supera el límite de 32 MiB" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        importBytes(safeName, bytes)
    }

    suspend fun importBytes(safeName: String, bytes: ByteArray): SubtitleJob = withContext(Dispatchers.IO) {
        load()
        require(bytes.size <= MAX_SUBTITLE_BYTES) { "$safeName supera el límite de 32 MiB" }
        require(safeName.isNotBlank() && safeName.none { it == '/' || it == '\\' || it.isISOControl() })
        val document = try {
            SubtitleParser.parse(bytes, safeName)
        } catch (failure: Exception) {
            throw IllegalArgumentException("No se pudo leer el formato de $safeName", failure)
        }
        val total = document.cues.sumOf { it.text.size }
        require(total > 0) { "$safeName no contiene subtítulos traducibles" }
        val job = SubtitleJob(UUID.randomUUID().toString(), safeName, document.outputName(safeName),
            document.format.name, System.currentTimeMillis(), total)
        gate.withLock {
            val directory = File(folder, job.id)
            check(directory.mkdir()) { "No se pudo guardar $safeName" }
            val source = File(directory, "source")
            try {
                source.writeBytes(bytes)
                persist(job)
                state.value = listOf(job) + state.value
            } catch (failure: Exception) {
                source.delete()
                directory.delete()
                throw failure
            }
        }
        job
    }

    suspend fun get(id: String): SubtitleJob? {
        load()
        return state.value.find { it.id == id }
    }

    suspend fun update(id: String, edit: (SubtitleJob) -> SubtitleJob): SubtitleJob = withContext(Dispatchers.IO) {
        load()
        gate.withLock {
            val current = state.value.first { it.id == id }
            val updated = edit(current)
            require(current.id == updated.id)
            replace(updated)
            updated
        }
    }

    private fun replace(job: SubtitleJob) {
        persist(job)
        state.value = state.value.map { if (it.id == job.id) job else it }
    }

    suspend fun document(job: SubtitleJob): SubtitleDocument = withContext(Dispatchers.IO) {
        SubtitleParser.parse(File(folder, "${job.id}/source").readBytes(), job.name)
    }

    suspend fun export(job: SubtitleJob, to: Uri, bytes: ByteArray? = null) = withContext(Dispatchers.IO) {
        require(job.status == JobStatus.DONE) { "Termina el archivo antes de exportarlo" }
        val output = bytes ?: document(job).write(job.replacements)
        requireNotNull(resolver.openOutputStream(to, "wt")) { "No se pudo escribir ${job.outputName}" }
            .use { it.write(output) }
    }

    private fun persist(job: SubtitleJob) {
        val file = AtomicFile(File(folder, "${job.id}/job.json"))
        val stream = file.startWrite()
        try {
            stream.write(codec.encodeToString(job).encodeToByteArray())
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private companion object {
        const val DELETED_PREFIX = ".deleted-"
    }
}

internal fun exportMime(fileName: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase(Locale.ROOT))
        ?: "application/octet-stream"
