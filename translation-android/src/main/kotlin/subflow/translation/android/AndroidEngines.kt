package subflow.translation.android

import android.content.Context
import java.io.File
import subflow.translation.GeminiEngine
import subflow.translation.GeminiRateLimiter
import subflow.translation.FallbackEngine
import subflow.translation.OpusMtEngine
import subflow.translation.TranslationEngine

enum class EngineKind(val gemma: TranslateGemmaVariant? = null) {
    OPUS_CPU, GEMINI, ML_KIT, OPUS_FAST,
    GEMMA_INT4(TranslateGemmaVariant.INT4), GEMMA_INT8(TranslateGemmaVariant.INT8);

    val englishOnly get() = this == OPUS_CPU || this == OPUS_FAST || gemma != null
}

class AndroidEngines(context: Context) {
    private val app = context.applicationContext
    val geminiKey = GeminiKeyStore(app)
    val translateGemma = TranslateGemmaModels(app)
    private val geminiLimiter = GeminiRateLimiter()

    fun create(
        kind: EngineKind,
        geminiModel: String = "",
        wifiOnly: Boolean = false,
        mlKitContext: Boolean = true,
        geminiRpm: Int = 8,
        geminiAlternate: String? = null,
        fallback: EngineKind? = null
    ): TranslationEngine {
        val primary = when (kind) {
            EngineKind.GEMINI -> GeminiEngine(geminiModel, geminiKey::read, geminiRpm, geminiAlternate, geminiLimiter)
            else -> local(kind, wifiOnly, mlKitContext)
        }
        return if (fallback != null && fallback != kind && fallback != EngineKind.GEMINI) {
            val label = when (fallback) {
                EngineKind.ML_KIT -> "ML Kit"
                EngineKind.OPUS_FAST -> "Opus-MT rápido"
                else -> fallback.gemma?.label ?: "Opus-MT CPU"
            }
            FallbackEngine(primary, label, local(fallback, wifiOnly, mlKitContext))
        } else primary
    }

    private fun local(kind: EngineKind, wifiOnly: Boolean, mlKitContext: Boolean): TranslationEngine =
        when (kind) {
            EngineKind.OPUS_CPU, EngineKind.OPUS_FAST ->
                OpusMtEngine(File(app.noBackupFilesDir, "models/opus-en-es-int8-v1"), kind == EngineKind.OPUS_FAST)
            EngineKind.GEMMA_INT4, EngineKind.GEMMA_INT8 ->
                TranslateGemmaEngine(translateGemma, checkNotNull(kind.gemma))
            EngineKind.ML_KIT -> MlKitEngine(wifiOnly, mlKitContext)
            EngineKind.GEMINI -> error("Expected a local engine")
        }
}
