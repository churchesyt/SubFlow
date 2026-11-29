package subflow.translation.android

import android.content.Context
import java.io.File
import subflow.translation.GeminiEngine
import subflow.translation.OpusMtEngine
import subflow.translation.TranslationEngine

enum class EngineKind { OPUS_CPU, GEMINI, ML_KIT }

class AndroidEngines(context: Context) {
    private val app = context.applicationContext
    val geminiKey = GeminiKeyStore(app)

    fun create(
        kind: EngineKind,
        geminiModel: String = "",
        wifiOnly: Boolean = false,
        mlKitContext: Boolean = true
    ): TranslationEngine =
        when (kind) {
            EngineKind.OPUS_CPU -> OpusMtEngine(File(app.noBackupFilesDir, "models/opus-en-es-int8-v1"))
            EngineKind.GEMINI -> GeminiEngine(geminiModel, geminiKey::read)
            EngineKind.ML_KIT -> MlKitEngine(wifiOnly, mlKitContext)
        }
}
