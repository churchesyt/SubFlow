package subflow.translation

enum class TranslationTone { NEUTRAL, LATIN_AMERICAN, INFORMAL, FORMAL }

data class GlossaryEntry(val source: String, val spanish: String, val properName: Boolean = false) {
    init {
        require(source.isNotBlank() && spanish.isNotBlank())
        require(source.none(Char::isISOControl) && spanish.none(Char::isISOControl))
    }
}

data class TranslationOptions(
    val sourceLanguage: String = "en",
    val tone: TranslationTone = TranslationTone.NEUTRAL,
    val summary: String = "",
    val genre: String = "",
    val glossary: List<GlossaryEntry> = emptyList(),
    val preserveProperNames: Boolean = false
)

data class TranslationUnit(
    val id: Int,
    val text: String,
    val previous: List<String> = emptyList(),
    val next: List<String> = emptyList(),
    val placeholders: List<String> = emptyList(),
    val previousTranslations: List<String> = emptyList(),
    val retryForQuality: Boolean = false
)

interface TranslationEngine : AutoCloseable {
    val supportsPlaceholders: Boolean get() = false
    val batchSize: Int get() = 8
    val contextRadius: Int get() = 2
    val contextUsesSourceLines: Boolean get() = false
    val maxBatchLines: Int get() = Int.MAX_VALUE
    fun supportsSource(language: String): Boolean
    suspend fun prepare(options: TranslationOptions, onProgress: (Float?) -> Unit = {}) {}
    suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String>
    suspend fun tryFallback(failure: TranslationUnavailable, options: TranslationOptions): Boolean = false
    fun observe(observer: (EngineEvent) -> Unit) {}
    override fun close() {}
}

open class TranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)

class TranslationUnavailable(message: String, val httpStatus: Int? = null, cause: Throwable? = null) :
    TranslationException(message, cause)

sealed interface EngineEvent {
    data object Request : EngineEvent
    data object Retry : EngineEvent
    data class Failure(val reason: String) : EngineEvent
    data class Usage(val input: Long, val output: Long, val thinking: Long) : EngineEvent
    data class LocalTokens(val output: Int) : EngineEvent
    data class Switched(val engine: String, val reason: String) : EngineEvent
    data class Diagnostic(val stage: String) : EngineEvent
}
