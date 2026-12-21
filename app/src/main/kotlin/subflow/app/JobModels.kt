package subflow.app

import kotlinx.serialization.Serializable
import subflow.translation.GlossaryEntry
import subflow.translation.EngineEvent
import subflow.translation.TranslationOptions
import subflow.translation.TranslationTone
import subflow.translation.android.EngineKind
import subflow.translation.android.AndroidEngines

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
    val mlKitContext: Boolean = true,
    val geminiRpm: String = "8",
    val geminiAlternate: String = "gemini-3.5-flash-lite",
    val fallbackEngine: String? = null,
    val groqModel: String = "openai/gpt-oss-20b"
) {
    val kind: EngineKind get() = EngineKind.valueOf(engine)

    val localFallback: EngineKind?
        get() = fallbackEngine?.takeIf(String::isNotEmpty)?.let(EngineKind::valueOf)
            ?: EngineKind.ML_KIT.takeIf { fallbackEngine == null && (kind.cloud || kind.gemma != null) }

    fun createEngine(engines: AndroidEngines) = engines.create(kind,
        if (kind == EngineKind.GROQ) groqModel else model.trim(), wifiOnly, mlKitContext,
        if (kind == EngineKind.GEMINI) {
            geminiRpm.trim().toIntOrNull() ?: throw IllegalArgumentException("Introduce un límite válido de solicitudes por minuto")
        } else 8,
        geminiAlternate.trim().takeIf { kind == EngineKind.GEMINI && it.isNotEmpty() }, localFallback)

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
    val error: String? = null,
    val stats: TranslationStats = TranslationStats()
)

@Serializable
internal data class TranslationStats(
    val requests: Int = 0,
    val retries: Int = 0,
    val errors: Map<String, Int> = emptyMap(),
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val thinkingTokens: Long = 0L,
    val localTokens: Long = 0L,
    val elapsedMs: Long = 0L,
    val peakRssKiB: Long? = null,
    val lastSwitch: String? = null
) {
    fun record(event: EngineEvent): TranslationStats = when (event) {
        EngineEvent.Request -> copy(requests = requests + 1)
        EngineEvent.Retry -> copy(retries = retries + 1)
        is EngineEvent.Failure -> copy(errors = errors + (event.reason to (errors.getOrDefault(event.reason, 0) + 1)))
        is EngineEvent.Usage -> copy(inputTokens = inputTokens + event.input,
            outputTokens = outputTokens + event.output, thinkingTokens = thinkingTokens + event.thinking)
        is EngineEvent.LocalTokens -> copy(localTokens = localTokens + event.output)
        is EngineEvent.Switched -> copy(lastSwitch = "${event.engine}: ${event.reason}")
        is EngineEvent.Diagnostic -> this
    }
}

internal data class ActiveJob(
    val id: String,
    val name: String,
    val index: Int,
    val totalFiles: Int,
    val preparingModel: Boolean = false,
    val modelProgress: Float? = null,
    val engineSwitch: String? = null
)

internal enum class ThemeMode(val title: String) {
    DARK("Oscuro"), LIGHT("Claro"), SYSTEM("Sistema"), DYNAMIC("Dinámico")
}
