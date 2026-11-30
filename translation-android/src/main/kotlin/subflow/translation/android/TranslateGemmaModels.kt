package subflow.translation.android

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import subflow.translation.TranslationUnavailable

enum class TranslateGemmaVariant(
    val label: String, val bytes: Long, val totalMemory: Long, val freeMemory: Long,
    internal val artifact: String, internal val sha256: String
) {
    INT4("TranslateGemma 4B INT4", 2_011_201_536, 8_000_000_000, 6L * 1024 * 1024 * 1024,
        "int4", "94d2edceddeefe94aeb81fa3446f0b392c91e62f187392e049d4f74b2bb2315b"),
    INT8("TranslateGemma 4B INT8", 3_920_576_512, 12_000_000_000, 8L * 1024 * 1024 * 1024,
        "dynamic_int8", "6ccc74202695d3079797d1c1b5cc4a9e4a069a53f5a1b6c3e25c8775f295858b");

    internal val nameOnDisk get() = "translategemma-4b-it-$artifact-generic.litertlm"
}

class TranslateGemmaModels(context: Context) {
    private val storage = context.noBackupFilesDir
    private val directory = File(storage, "models/translategemma")
    private val memory = context.getSystemService(ActivityManager::class.java)
    private val operations = Mutex()

    fun limitation(variant: TranslateGemmaVariant): String? {
        if (Build.VERSION.SDK_INT < 29 || !Process.is64Bit() ||
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull() != "arm64-v8a") return "Requiere Android 10 y ARM64"
        val info = ActivityManager.MemoryInfo().also(memory::getMemoryInfo)
        // Android reports RAM available to the kernel, below the advertised capacity.
        if (info.totalMem < variant.totalMemory - 512L * 1024 * 1024) {
            return "Requiere ${variant.totalMemory / 1_000_000_000} GB de RAM"
        }
        val remaining = variant.bytes - partial(variant).length().coerceAtMost(variant.bytes)
        if (!installed(variant) && storage.usableSpace < remaining + STORAGE_RESERVE) {
            return "Espacio insuficiente para ${variant.label}"
        }
        return null
    }

    fun installed(variant: TranslateGemmaVariant): Boolean =
        target(variant).let { it.isFile && it.length() == variant.bytes }

    fun downloadedBytes(variant: TranslateGemmaVariant): Long = partial(variant).length()

    suspend fun delete(variant: TranslateGemmaVariant) = operations.withLock {
        runInterruptible(Dispatchers.IO) {
            for (file in listOf(target(variant), partial(variant))) {
                if (file.exists() && !file.delete()) throw IOException("No se pudo eliminar ${file.name}")
            }
        }
    }

    internal fun checkAvailableMemory(variant: TranslateGemmaVariant) {
        val info = ActivityManager.MemoryInfo().also(memory::getMemoryInfo)
        if (info.lowMemory || info.availMem < variant.freeMemory) {
            throw TranslationUnavailable("Libera RAM para ${variant.label} (requiere ${variant.freeMemory / (1024 * 1024 * 1024)} GiB libres)")
        }
    }

    internal suspend fun prepare(variant: TranslateGemmaVariant, progress: (Float?) -> Unit): File =
        operations.withLock {
            runInterruptible(Dispatchers.IO) {
                limitation(variant)?.let { throw TranslationUnavailable(it) }
                if (installed(variant)) return@runInterruptible target(variant)
                try {
                    download(variant, progress)
                } catch (failure: IOException) {
                    throw TranslationUnavailable("Descarga de ${variant.label} interrumpida. Puedes reanudarla.", cause = failure)
                }
                target(variant)
            }
        }

    private fun download(variant: TranslateGemmaVariant, progress: (Float?) -> Unit) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No se pudo crear la carpeta de modelos")
        val partial = partial(variant)
        if (partial.length() > variant.bytes) remove(partial)
        if (partial.length() < variant.bytes) {
            val offset = partial.length()
            val url = URL("$BASE/resolve/$REVISION/artifacts/${variant.artifact}-generic/${variant.nameOnDisk}")
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
                val start = when (val code = connection.responseCode) {
                    200 -> 0L
                    206 -> {
                        val range = connection.getHeaderField("Content-Range")
                        if (range != "bytes $offset-${variant.bytes - 1}/${variant.bytes}") {
                            throw IOException("Rango de descarga inesperado")
                        }
                        offset
                    }
                    else -> throw IOException("Descarga HTTP $code")
                }
                var count = start
                var lastReport = start
                progress(count.toFloat() / variant.bytes)
                connection.inputStream.use { input ->
                    java.io.FileOutputStream(partial, start > 0).buffered().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            val read = input.read(buffer)
                            if (read < 0) break
                            count += read
                            if (count > variant.bytes) throw IOException("Tamaño de descarga inesperado")
                            output.write(buffer, 0, read)
                            if (count - lastReport >= 4 * 1024 * 1024) {
                                lastReport = count
                                progress(count.toFloat() / variant.bytes)
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        if (partial.length() != variant.bytes) throw IOException("Descarga incompleta")
        progress(null)
        val digest = MessageDigest.getInstance("SHA-256")
        partial.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val expected = variant.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!digest.digest().contentEquals(expected)) {
            remove(partial)
            throw IOException("SHA-256 del modelo incorrecto")
        }
        if (!partial.renameTo(target(variant))) throw IOException("No se pudo guardar el modelo")
        progress(1f)
    }

    private fun remove(file: File) {
        if (!file.delete()) throw IOException("No se pudo eliminar ${file.name}")
    }

    private fun target(variant: TranslateGemmaVariant) = File(directory, variant.nameOnDisk)
    private fun partial(variant: TranslateGemmaVariant) = File(directory, "${variant.nameOnDisk}.part")

    private companion object {
        const val STORAGE_RESERVE = 256L * 1024 * 1024
        const val BASE = "https://huggingface.co/barakplasma/translategemma-4b-it-android-task-quantized"
        const val REVISION = "a45b06a66177e5cbc6d95babe2f89c1df75c0219"
    }
}
