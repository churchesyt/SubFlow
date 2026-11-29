package subflow.translation

enum class TranslationTone { NEUTRAL, LATIN_AMERICAN, INFORMAL }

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
    val previousTranslations: List<String> = emptyList()
)

interface TranslationEngine : AutoCloseable {
    val supportsPlaceholders: Boolean get() = false
    val batchSize: Int get() = 8
    fun supportsSource(language: String): Boolean
    suspend fun prepare(options: TranslationOptions, onProgress: (Float?) -> Unit = {}) {}
    suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String>
    override fun close() {}
}

class TranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)
