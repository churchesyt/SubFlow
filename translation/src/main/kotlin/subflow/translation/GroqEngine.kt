package subflow.translation

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*

class GroqEngine internal constructor(
    private val model: String,
    private val apiKey: () -> String?,
    private val limiter: GeminiRateLimiter,
    private val send: suspend (String, String) -> GeminiHttpResponse
) : TranslationEngine {
    constructor(model: String, apiKey: () -> String?, limiter: GeminiRateLimiter = GeminiRateLimiter()) :
        this(model, apiKey, limiter, { key, body ->
            runInterruptible(Dispatchers.IO) {
                sendCloudRequest("https://api.groq.com/openai/v1/chat/completions", "Authorization", "Bearer $key", body)
            }
        })
    override val supportsPlaceholders = true
    override val batchSize = 16
    override val contextRadius = 2
    private var observer: (EngineEvent) -> Unit = {}

    init {
        require(model in MODELS) { "Elige un modelo Groq compatible" }
    }

    override fun supportsSource(language: String) =
        language.matches(Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*")) &&
            !language.substringBefore('-').equals("es", ignoreCase = true)

    override fun observe(observer: (EngineEvent) -> Unit) {
        this.observer = observer
    }

    override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String> {
        if (units.isEmpty()) return emptyMap()
        val key = runInterruptible(Dispatchers.IO, apiKey) ?: throw TranslationException("Configura una clave de Groq")
        return translateBatch(units, options, key, allowSplit = true)
    }

    private suspend fun translateBatch(
        units: List<TranslationUnit>,
        options: TranslationOptions,
        key: String,
        allowSplit: Boolean
    ): Map<Int, String> {
        val body = groqRequest(model, units, options).toString()
        repeat(2) { attempt ->
            observer(EngineEvent.Diagnostic("groq waiting attempt=${attempt + 1}"))
            val response = try {
                limiter.request(8) {
                    if (attempt > 0) observer(EngineEvent.Retry)
                    observer(EngineEvent.Request)
                    send(key, body).also {
                        if (it.code == 429) limiter.deferNext(retryDelayMillis(it) ?: 10_000L)
                    }
                }
            } catch (failure: IOException) {
                observer(EngineEvent.Failure("Groq · red o tiempo de espera"))
                if (attempt == 1) throw TranslationUnavailable("Groq sin conexión o fuera de tiempo", cause = failure)
                return@repeat
            }
            observer(EngineEvent.Diagnostic("groq response status=${response.code}"))
            if (response.code == 200) {
                return try {
                    val envelope = Json.parseToJsonElement(response.body).jsonObject
                    envelope["usage"]?.jsonObject?.let {
                        observer(EngineEvent.Usage(it["prompt_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                            it["completion_tokens"]?.jsonPrimitive?.longOrNull ?: 0L, 0L))
                    }
                    val choice = envelope.getValue("choices").jsonArray.single().jsonObject
                    require(choice.getValue("finish_reason").jsonPrimitive.content == "stop")
                    decodeTranslationJson(choice.getValue("message").jsonObject.getValue("content").jsonPrimitive.content, units)
                } catch (failure: IllegalArgumentException) {
                    observer(EngineEvent.Failure("Groq · respuesta incompleta o inválida"))
                    throw TranslationUnavailable("Groq devolvió una traducción incompleta o inválida", cause = failure)
                } catch (failure: NoSuchElementException) {
                    throw TranslationUnavailable("Groq devolvió una respuesta incompleta", cause = failure)
                }
            }
            observer(EngineEvent.Failure("Groq HTTP ${response.code}"))
            if (response.code == 400) {
                val reason = groqBadRequestReason(response.body)
                observer(EngineEvent.Diagnostic("groq bad_request reason=$reason groups=${units.size}"))
                if (reason == "generation" || reason == "unknown") {
                    if (allowSplit && units.size > 1) {
                        val midpoint = units.size / 2
                        observer(EngineEvent.Retry)
                        return translateBatch(units.take(midpoint), options, key, allowSplit = false) +
                            translateBatch(units.drop(midpoint), options, key, allowSplit = false)
                    }
                    throw TranslationUnavailable("Groq rechazó un lote de traducción (HTTP 400)", 400)
                }
            }
            if (response.code != 429 && response.code !in 500..599) {
                throw TranslationException("Groq rechazó la solicitud (HTTP ${response.code})")
            }
            if (attempt == 1 || (retryDelayMillis(response) ?: 0L) > MAX_INLINE_WAIT_MS) {
                throw TranslationUnavailable("Groq HTTP ${response.code}", response.code)
            }
        }
        error("Retry loop exhausted")
    }

    companion object {
        val MODELS = listOf("openai/gpt-oss-20b", "openai/gpt-oss-120b")
    }
}

private fun groqBadRequestReason(body: String): String {
    val error = runCatching { Json.parseToJsonElement(body).jsonObject["error"]?.jsonObject }.getOrNull()
    val code = (error?.get("code") as? JsonPrimitive)?.contentOrNull
    val parameter = (error?.get("param") as? JsonPrimitive)?.contentOrNull
    return when {
        code in setOf("json_validate_failed", "context_length_exceeded") -> "generation"
        code in setOf("content_policy_violation", "content_filter") -> "content_policy"
        !parameter.isNullOrBlank() || code in setOf("model_not_found", "model_decommissioned") -> "parameter"
        else -> "unknown"
    }
}

internal fun groqRequest(model: String, units: List<TranslationUnit>, options: TranslationOptions): JsonObject {
    val gemini = geminiRequest(units, options)
    fun text(part: JsonElement) = part.jsonObject.getValue("parts").jsonArray.single().jsonObject.getValue("text")
    fun message(role: String, content: JsonElement) = buildJsonObject {
        put("role", role)
        put("content", content)
    }
    return buildJsonObject {
        put("model", model)
        put("temperature", 0.2)
        put("reasoning_effort", "low")
        put("max_completion_tokens", 4096)
        put("messages", JsonArray(listOf(message("system", text(gemini.getValue("systemInstruction"))),
            message("user", text(gemini.getValue("contents").jsonArray.single())))))
        put("response_format", buildJsonObject {
            put("type", "json_schema")
            put("json_schema", buildJsonObject {
                put("name", "subtitle_translations")
                put("strict", true)
                put("schema", translationSchema)
            })
        })
    }
}
