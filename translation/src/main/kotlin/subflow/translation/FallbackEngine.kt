package subflow.translation

/** The pipeline prepares each batch again if the replacement engine handles markers differently. */
class FallbackEngine(
    private val primary: TranslationEngine,
    private val backupName: String,
    private val backup: TranslationEngine
) : TranslationEngine {
    private var current = primary
    private var primaryClosed = false
    private var observer: (EngineEvent) -> Unit = {}
    private var progress: (Float?) -> Unit = {}
    override val supportsPlaceholders get() = current.supportsPlaceholders
    override val batchSize get() = current.batchSize
    override val contextRadius get() = current.contextRadius
    override val contextUsesSourceLines get() = current.contextUsesSourceLines
    override val maxBatchLines get() = current.maxBatchLines

    override fun supportsSource(language: String) = primary.supportsSource(language)

    override suspend fun prepare(options: TranslationOptions, onProgress: (Float?) -> Unit) {
        progress = onProgress
        try {
            current.prepare(options, onProgress)
        } catch (failure: TranslationUnavailable) {
            if (!tryFallback(failure, options)) throw failure
        }
    }

    override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions) =
        current.translate(units, options)

    override suspend fun tryFallback(failure: TranslationUnavailable, options: TranslationOptions): Boolean {
        if (current !== primary || !backup.supportsSource(options.sourceLanguage)) return false
        observer(EngineEvent.Switched(backupName, failure.message.orEmpty()))
        primaryClosed = true
        primary.close()
        progress(null)
        backup.prepare(options, progress)
        current = backup
        return true
    }

    override fun observe(observer: (EngineEvent) -> Unit) {
        this.observer = observer
        primary.observe(observer)
        backup.observe(observer)
    }

    override fun close() {
        try {
            if (!primaryClosed) primary.close()
        } finally {
            backup.close()
        }
    }
}
