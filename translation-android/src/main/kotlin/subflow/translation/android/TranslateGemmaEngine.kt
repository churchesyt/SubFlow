package subflow.translation.android

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import subflow.translation.TranslationEngine
import subflow.translation.EngineEvent
import subflow.translation.TranslationOptions
import subflow.translation.TranslationUnavailable
import subflow.translation.TranslationUnit
import subflow.translation.translateWithNeighborContext

@OptIn(ExperimentalApi::class)
internal class TranslateGemmaEngine(
    private val models: TranslateGemmaModels,
    private val variant: TranslateGemmaVariant
) : TranslationEngine {
    override val batchSize = 1
    override val contextRadius = 2
    override val contextUsesSourceLines = true
    private var runtime: Engine? = null
    private var observer: (EngineEvent) -> Unit = {}

    override fun observe(observer: (EngineEvent) -> Unit) {
        this.observer = observer
    }

    override fun supportsSource(language: String): Boolean =
        language.substringBefore('-').equals("en", ignoreCase = true)

    override suspend fun prepare(options: TranslationOptions, onProgress: (Float?) -> Unit) {
        if (runtime != null) return
        val file = models.prepare(variant, onProgress)
        onProgress(null)
        withContext(Dispatchers.IO) {
            models.checkAvailableMemory(variant)
            try {
                val engine = synchronized(ExperimentalFlags) {
                    val previous = ExperimentalFlags.enableBenchmark
                    ExperimentalFlags.enableBenchmark = true
                    try {
                        Engine(EngineConfig(file.absolutePath, Backend.CPU(threadCount = 4),
                            maxNumTokens = 1024, cacheDir = ":nocache")).also { it.initialize() }
                    } finally {
                        ExperimentalFlags.enableBenchmark = previous
                    }
                }
                runtime = engine
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                throw TranslationUnavailable("No se pudo iniciar ${variant.label} en CPU", cause = failure)
            } catch (failure: LinkageError) {
                throw TranslationUnavailable("LiteRT-LM no está disponible en este dispositivo", cause = failure)
            }
        }
        onProgress(1f)
    }

    override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String> =
        withContext(Dispatchers.Default) {
            val engine = checkNotNull(runtime)
            var generatedTokens = 0
            val translations = try {
                units.associate { unit ->
                    currentCoroutineContext().ensureActive()
                    val configuration = ConversationConfig(samplerConfig = SamplerConfig(1, 1.0, 0.0),
                        automaticToolCalling = false, maxOutputToken = 192)
                    val text = translateWithNeighborContext(unit, neighbors = contextRadius) { input ->
                        engine.createConversation(configuration).use { conversation ->
                            val protectedWindow = input != unit.text
                            conversation.generateTranslation(translateGemmaPrompt(input, options, protectedWindow)).also {
                                generatedTokens += conversation.getBenchmarkInfo().lastDecodeTokenCount
                            }
                        }.substringBefore("<end_of_turn>").trim()
                    }
                    if (text.isBlank() || text.length > maxOf(unit.text.length * 4, 160)) {
                        throw TranslationUnavailable("${variant.label} devolvió una traducción vacía o demasiado larga")
                    }
                    unit.id to text
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: TranslationUnavailable) {
                throw failure
            } catch (failure: Exception) {
                throw TranslationUnavailable("Error de inferencia de ${variant.label}", cause = failure)
            }
            translations to generatedTokens
        }
        .let { (translations, generatedTokens) ->
            observer(EngineEvent.LocalTokens(generatedTokens))
            translations
        }

    override fun close() {
        runtime?.close()
        runtime = null
    }
}

private suspend fun Conversation.generateTranslation(prompt: String): String {
    val output = StringBuilder()
    val result = CompletableDeferred<String>()
    sendMessageAsync(Contents.of(prompt), object : MessageCallback {
        override fun onMessage(message: Message) {
            for (part in message.contents.contents.filterIsInstance<Content.Text>()) output.append(part.text)
        }
        override fun onDone() {
            result.complete(output.toString())
        }
        override fun onError(throwable: Throwable) {
            result.completeExceptionally(throwable)
        }
    })
    return try {
        result.await()
    } catch (cancelled: CancellationException) {
        if (!result.isCompleted) withContext(NonCancellable) {
            runCatching { cancelProcess() }
            result.join()
        }
        throw cancelled
    }
}

private fun translateGemmaPrompt(text: String, options: TranslationOptions, protectedWindow: Boolean): String = buildString {
    val sourceCode = options.sourceLanguage.substringBefore('-').lowercase(Locale.ROOT)
    val language = Locale.forLanguageTag(sourceCode).getDisplayLanguage(Locale.ENGLISH)
    append("You are a professional $language ($sourceCode) to Spanish (es) translator. ")
    append("Convey the meaning and nuances using natural Spanish. ")
    if (protectedWindow) append("Copy the bracketed number markers exactly and keep them in their original positions. ")
    append("Produce only the Spanish translation without explanations or commentary:\n\n\n")
    append(text.replace('<', '‹').replace('>', '›'))
}
