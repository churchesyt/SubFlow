package subflow.translation

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class OpusModelStore(private val directory: File) {
    suspend fun prepare(onProgress: (Float?) -> Unit) = downloads.withLock {
        runInterruptible(Dispatchers.IO) {
            Files.createDirectories(directory.toPath())
            var complete = 0L
            val total = assets.sumOf { it.bytes }
            onProgress(0f)
            for (asset in assets) {
                val file = File(directory, asset.path.substringAfterLast('/'))
                if (!valid(file, asset)) download(asset, file) { count ->
                    onProgress((complete + count).toFloat() / total)
                }
                complete += asset.bytes
                onProgress(complete.toFloat() / total)
            }
        }
    }

    private fun download(asset: Asset, destination: File, progress: (Long) -> Unit) {
        val temporary = File.createTempFile("opus-", ".part", directory)
        val connection = URL("$BASE/${asset.path}").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 45_000
            if (connection.responseCode != 200) throw TranslationException("Opus-MT download failed (HTTP ${connection.responseCode})")
            var bytes = 0L
            var lastReport = 0L
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        bytes += read
                        if (bytes > asset.bytes) throw TranslationException("Unexpected Opus-MT file size")
                        output.write(buffer, 0, read)
                        if (bytes - lastReport >= 512 * 1024) {
                            progress(bytes)
                            lastReport = bytes
                        }
                    }
                }
            }
            if (!valid(temporary, asset)) throw TranslationException("Opus-MT file integrity check failed")
            try {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            connection.disconnect()
            temporary.delete()
        }
    }

    private fun valid(file: File, asset: Asset): Boolean {
        if (!file.isFile || file.length() != asset.bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val length = input.read(buffer)
                if (length < 0) break
                digest.update(buffer, 0, length)
            }
        }
        return digest.digest().contentEquals(asset.hash.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
    }

    private data class Asset(val path: String, val bytes: Long, val hash: String)

    companion object {
        private const val BASE = "https://huggingface.co/Xenova/opus-mt-en-es/resolve/4b002a4c7edd54a7ced58877258b87f7efd3f892"
        const val ENCODER = "encoder_model_int8.onnx"
        const val DECODER = "decoder_model_merged_int8.onnx"
        const val TOKENIZER = "tokenizer.json"
        private val downloads = Mutex()
        private val assets = listOf(
            Asset(TOKENIZER, 6_262_682, "285EB29E7155EE48851A77960797813F86A125F70D2C1A124F613F1FBD2B19C3"),
            Asset("onnx/$ENCODER", 52_726_553, "6527D0B9983FCA39166E97475B6328C8D49C34749B0AC7AB4E5457711F140EE1"),
            Asset("onnx/$DECODER", 60_013_018, "F5025BC7B2F391DA048B13DEB8EC5217E3DBA3039181362D139562335FB4AAEF")
        )
    }
}
