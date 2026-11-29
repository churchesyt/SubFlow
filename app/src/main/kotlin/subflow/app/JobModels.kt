package subflow.app

import kotlinx.serialization.Serializable
import subflow.translation.GlossaryEntry
import subflow.translation.TranslationOptions
import subflow.translation.TranslationTone
import subflow.translation.android.EngineKind

@Serializable
internal enum class JobStatus { PENDING, TRANSLATING, PAUSED, DONE, FAILED }

@Serializable
internal data class JobConfig(
    val engine: String = EngineKind.ML_KIT.name,
    val language: String = "en",
    val tone: String = TranslationTone.NEUTRAL.name,
    val genre: String = "",
    val summary: String = "",
    val glossary: String = "",
    val keepNames: Boolean = false,
    val model: String = "gemini-3.1-flash-lite",
    val wifiOnly: Boolean = false,
    val mlKitContext: Boolean = true
) {
    val kind: EngineKind get() = EngineKind.valueOf(engine)

    fun options(): TranslationOptions {
        val entries = glossary.lineSequence().filter(String::isNotBlank).mapIndexed { index, line ->
            val fields = line.split('=', limit = 2).map(String::trim)
            require(fields.size == 2 && fields.all(String::isNotBlank)) {
                "Revisa la entrada ${index + 1} del glosario. Usa original = español."
            }
            val proper = fields[0].startsWith('*')
            val source = fields[0].removePrefix("*").trim()
            GlossaryEntry(source, fields[1], proper)
        }.toList()
        return TranslationOptions(language, TranslationTone.valueOf(tone), summary.trim(),
            genre.trim(), entries, keepNames)
    }
}

@Serializable
internal data class SubtitleJob(
    val id: String,
    val name: String,
    val outputName: String,
    val format: String,
    val created: Long,
    val total: Int,
    val status: JobStatus = JobStatus.PENDING,
    val config: JobConfig? = null,
    val replacements: Map<Int, String> = emptyMap(),
    val error: String? = null
)

internal data class ActiveJob(
    val id: String,
    val name: String,
    val index: Int,
    val totalFiles: Int,
    val preparingModel: Boolean = false,
    val modelProgress: Float? = null
)

internal enum class ThemeMode(val title: String) {
    DARK("Oscuro"), LIGHT("Claro"), SYSTEM("Sistema"), DYNAMIC("Dinámico")
}
