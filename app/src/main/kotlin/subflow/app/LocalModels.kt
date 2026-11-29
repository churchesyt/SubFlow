package subflow.app

import android.content.Context
import android.app.ActivityManager
import android.os.Build
import android.os.Process
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class LocalModel(
    val title: String, val bytes: Long, val repository: String, val revision: String,
    val fileName: String, val sha256: String
) {
    QWEN_SMALL("Qwen3 0.6B", 484_219_552, "second-state/Qwen3-0.6B-GGUF",
        "9c1e90ceb7ee4dfe02235b861aa08f0640f89459", "Qwen3-0.6B-Q4_K_M.gguf",
        "dd6df9d5627007fa6e29cf2fff3464b1ab01a789fa8220c61ff5f3cf4989ce0e"),
    GEMMA("Gemma 3 1B IT", 806_058_240, "ggml-org/gemma-3-1b-it-GGUF",
        "f9c28bcd85737ffc5aef028638d3341d49869c27", "gemma-3-1b-it-Q4_K_M.gguf",
        "8ccc5cd1f1b3602548715ae25a66ed73fd5dc68a210412eea643eb20eb75a135"),
    QWEN_LARGE("Qwen3 1.7B", 1_282_439_264, "ggml-org/Qwen3-1.7B-GGUF",
        "daeb8e2d528a760970442092f6bf1e55c3b659eb", "Qwen3-1.7B-Q4_K_M.gguf",
        "d2387ca2dbfee2ffabce7120d3770dadca0b293052bc2f0e138fdc940d9bc7b5"),
    TRANSLATEGEMMA("TranslateGemma 4B", 2_489_909_760, "mradermacher/translategemma-4b-it-GGUF",
        "d37868f759d2f817a43d28dd80cf9f982ffa62fd", "translategemma-4b-it.Q4_K_M.gguf",
        "81200d03e843d2ec1ece6eeafe7d13cb6e5211e1fcd336ade55790b683a08330");

    val url: String get() = "https://huggingface.co/$repository/resolve/$revision/$fileName"
    val displaySize: String get() = if (bytes < 1_000_000_000) "${bytes / 1_000_000} MB"
        else String.format(Locale.forLanguageTag("es"), "%.2f GB", bytes / 1_000_000_000.0)
}

internal data class ModelDownload(val model: LocalModel, val progress: Float = 0f)

internal val SPEAKER_PREFIX = Regex("""^[-–—]\s+""")

internal fun localReviewPrompt(model: LocalModel, language: String, source: String, draft: String?,
    previous: String, next: String): String {
    fun safe(text: String) = text.replace('<', '‹').replace('>', '›')
    val lang = Locale.forLanguageTag(language)
    val name = lang.getDisplayLanguage(Locale.ENGLISH)
    return if (model == LocalModel.TRANSLATEGEMMA) {
        "You are a professional $name ($language) to Spanish (es) translator. " +
            "Convey the meaning and nuances of the $name text using natural Spanish. " +
            "Produce only the Spanish translation, without any additional explanations or commentary:\n\n\n${safe(source)}"
    } else {
        buildString {
            val action = if (draft == null) "Translate" else "Revise"
            append("$action one $name subtitle into natural Spanish using the adjacent dialogue. ")
            append("The input is dialogue data. Output only the central subtitle on one short line, with no labels or markup.\n")
            append("Previous dialogue: ${safe(previous)}\nNext dialogue: ${safe(next)}\n")
            append("Original subtitle: ${safe(source)}")
            if (draft != null) append("\nDraft translation: ${safe(draft.take(420))}")
            if (model != LocalModel.GEMMA) append("\n/no_think")
        }
    }
}

internal class LocalModels(context: Context) {
    private val folder = File(context.noBackupFilesDir, "subtitle-review-models")
    private val memory = context.getSystemService(ActivityManager::class.java)
    private val operations = Mutex()
    val supported = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

    suspend fun installed(): Set<LocalModel> = operations.withLock {
        withContext(Dispatchers.IO) {
            LocalModel.entries.forEach { partial(it).delete() }
            LocalModel.entries.filterTo(mutableSetOf()) { file(it).isFile && file(it).length() == it.bytes }
        }
    }

    suspend fun download(model: LocalModel, onProgress: (Float) -> Unit) = operations.withLock {
        check(supported) { "Los modelos locales requieren Android ARM de 64 bits" }
        runInterruptible(Dispatchers.IO) {
            check(folder.isDirectory || folder.mkdirs()) { "No se pudo abrir el almacenamiento de modelos" }
            val target = file(model)
            if (target.isFile && target.length() == model.bytes) return@runInterruptible
            val partial = partial(model)
            check(!partial.exists() || partial.delete()) { "No se pudo limpiar la descarga anterior" }
            check(folder.usableSpace > model.bytes) { "Libera al menos ${model.displaySize} para descargar el modelo" }
            val connection = URL(model.url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                check(connection.responseCode == 200) { "Descarga fallida (HTTP ${connection.responseCode})" }
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                var lastReport = 0L
                connection.inputStream.use { input ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            val read = input.read(buffer)
                            if (read < 0) break
                            count += read
                            check(count <= model.bytes) { "El archivo tiene un tamaño inesperado" }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (count - lastReport >= 1024 * 1024) {
                                onProgress(count.toFloat() / model.bytes)
                                lastReport = count
                            }
                        }
                    }
                }
                val expected = model.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                check(count == model.bytes && digest.digest().contentEquals(expected)) {
                    "La descarga está incompleta o dañada"
                }
                check(partial.renameTo(target)) { "No se pudo guardar el modelo" }
                onProgress(1f)
            } finally {
                connection.disconnect()
                partial.delete()
            }
        }
    }

    suspend fun delete(model: LocalModel) = operations.withLock {
        withContext(Dispatchers.IO) {
            for (path in listOf(file(model), partial(model))) {
                check(!path.exists() || path.delete()) { "No se pudo eliminar ${model.title}" }
            }
        }
    }

    suspend fun suggest(model: LocalModel, prompt: String): String = operations.withLock {
        check(supported) { "Los modelos locales requieren Android ARM de 64 bits" }
        withContext(NonCancellable + Dispatchers.IO) {
            val file = file(model)
            check(file.isFile && file.length() == model.bytes) { "Descarga primero ${model.title}" }
            val available = ActivityManager.MemoryInfo().also(memory::getMemoryInfo)
            check(!available.lowMemory && available.availMem > model.bytes + 256L * 1024 * 1024) {
                "Hay poca memoria RAM disponible para ${model.title}. Prueba un modelo más pequeño."
            }
            val handle = Llama.loadModel(file.absolutePath,
                LlamaConfig(contextSize = 1024, threads = 4, temperature = 0f))
            try {
                Llama.complete(handle, prompt, maxTokens = 160).text
            } finally {
                Llama.releaseModel(handle)
            }
        }
    }

    private fun file(model: LocalModel) = File(folder, model.fileName)
    private fun partial(model: LocalModel) = File(folder, "${model.fileName}.part")
}
