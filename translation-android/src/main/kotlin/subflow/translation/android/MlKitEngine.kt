package subflow.translation.android

import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import subflow.translation.TranslationEngine
import subflow.translation.TranslationOptions
import subflow.translation.TranslationUnit
import subflow.translation.TranslationUnavailable
import subflow.translation.translateWithNeighborContext
import java.util.Locale

class MlKitEngine(
    private val wifiOnly: Boolean = false,
    private val neighborContext: Boolean = true
) : TranslationEngine {
    override val batchSize = 8

    override fun supportsSource(language: String): Boolean =
        sourceCode(language)?.let { it != TranslateLanguage.SPANISH } == true

    override suspend fun prepare(options: TranslationOptions, onProgress: (Float?) -> Unit) {
        onProgress(null)
        val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        val translator = Translation.getClient(clientOptions(options.sourceLanguage))
        try {
            withTimeoutOrNull(120_000) {
                translator.downloadModelIfNeeded(conditions).await()
                true
            } ?: throw TranslationUnavailable("ML Kit no pudo preparar su modelo a tiempo")
        } catch (failure: MlKitException) {
            throw modelFailure(failure)
        } finally {
            translator.close()
        }
        onProgress(1f)
    }

    override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String> {
        if (units.isEmpty()) return emptyMap()
        val translator = Translation.getClient(clientOptions(options.sourceLanguage))
        try {
            val result = mutableMapOf<Int, String>()
            for (unit in units) {
                currentCoroutineContext().ensureActive()
                result[unit.id] = if (neighborContext) {
                    translateWithNeighborContext(unit) { translator.translate(it).await() }
                } else {
                    translator.translate(unit.text).await()
                }
            }
            return result
        } catch (failure: MlKitException) {
            throw modelFailure(failure)
        } finally {
            translator.close()
        }
    }

    private fun modelFailure(failure: MlKitException): Exception = when (failure.errorCode) {
        MlKitException.NETWORK_ISSUE, MlKitException.DEADLINE_EXCEEDED,
        MlKitException.UNAVAILABLE, MlKitException.NOT_FOUND ->
            TranslationUnavailable("Modelo de ML Kit no disponible (${failure.errorCode})", cause = failure)
        else -> failure
    }

    private fun clientOptions(language: String): TranslatorOptions {
        val source = sourceCode(language)?.takeIf { it != TranslateLanguage.SPANISH }
            ?: throw IllegalArgumentException("Unsupported ML Kit source language")
        return TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(TranslateLanguage.SPANISH)
            .build()
    }

    private fun sourceCode(language: String): String? {
        val tag = language.trim().replace('_', '-').lowercase(Locale.ROOT)
        return TranslateLanguage.fromLanguageTag(tag) ?: TranslateLanguage.fromLanguageTag(tag.substringBefore('-'))
    }

    companion object {
        suspend fun spanishModelAvailable(): Boolean = RemoteModelManager.getInstance()
            .isModelDownloaded(TranslateRemoteModel.Builder(TranslateLanguage.SPANISH).build()).await()

        val sourceLanguages: List<String>
            get() = TranslateLanguage.getAllLanguages().filter { it != TranslateLanguage.SPANISH }
    }
}
