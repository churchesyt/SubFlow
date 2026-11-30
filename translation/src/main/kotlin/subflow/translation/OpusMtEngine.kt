package subflow.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import subflow.translation.MarianTokenizer.Companion.EOS
import subflow.translation.MarianTokenizer.Companion.PAD
import subflow.translation.MarianTokenizer.Companion.UNK
import kotlin.math.exp
import kotlin.math.ln

class OpusMtEngine(
    private val directory: File,
    private val greedy: Boolean = false
) : TranslationEngine {
    override val batchSize = if (greedy) 12 else 4
    private val lock = Any()
    private var model: MarianModel? = null
    private var closed = false
    private var observer: (EngineEvent) -> Unit = {}
    private var batchTokens = 0

    override fun observe(observer: (EngineEvent) -> Unit) {
        this.observer = observer
    }

    override fun supportsSource(language: String): Boolean =
        language.substringBefore('-').equals("en", ignoreCase = true)

    override suspend fun prepare(options: TranslationOptions, onProgress: (Float?) -> Unit) {
        require(supportsSource(options.sourceLanguage)) { "Opus-MT supports English input" }
        synchronized(lock) {
            check(!closed)
            if (model != null) return
        }
        try {
            OpusModelStore(directory).prepare(onProgress)
        } catch (failure: IOException) {
            throw TranslationUnavailable("No se pudo preparar el modelo Opus-MT", cause = failure)
        }
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                check(!closed)
                if (model == null) model = MarianModel(directory, greedy) { batchTokens += it }
            }
        }
    }

    override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String> =
        withContext(Dispatchers.Default) {
            require(supportsSource(options.sourceLanguage)) { "Opus-MT supports English input" }
            val coroutine = currentCoroutineContext()
            synchronized(lock) {
                check(!closed)
                val loaded = model ?: throw TranslationException("Download and prepare Opus-MT first")
                val ordered = if (greedy) units.sortedBy { it.text.length } else units
                batchTokens = 0
                ordered.associate { unit -> unit.id to loaded.translate(unit.text, coroutine::ensureActive) } to batchTokens
            }
        }
        .let { (translations, generatedTokens) ->
            observer(EngineEvent.LocalTokens(generatedTokens))
            translations
        }

    override fun close() {
        synchronized(lock) {
            closed = true
            model?.close()
            model = null
        }
    }
}

private class MarianModel(
    directory: File,
    private val greedy: Boolean,
    private val onOutputTokens: (Int) -> Unit
) : AutoCloseable {
    private val tokenizer = MarianTokenizer(File(directory, OpusModelStore.TOKENIZER))
    private val env = OrtEnvironment.getEnvironment()
    private val encoder: OrtSession
    private val decoder: OrtSession
    private val pastInputs: List<String>
    private val stepOutputs: Set<String>
    private val pastOutputs: Map<String, String>

    init {
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()))
            options.setInterOpNumThreads(1)
            encoder = env.createSession(File(directory, OpusModelStore.ENCODER).absolutePath, options)
            try {
                decoder = env.createSession(File(directory, OpusModelStore.DECODER).absolutePath, options)
            } catch (failure: Exception) {
                encoder.close()
                throw failure
            }
        }
        pastInputs = decoder.inputNames.filter { it.startsWith("past_key_values.") }
        pastOutputs = pastInputs.associateWith { "present." + it.removePrefix("past_key_values.") }
        stepOutputs = setOf("logits") + pastOutputs.values.filter { ".decoder." in it }
    }

    fun translate(text: String, checkActive: () -> Unit): String {
        val ids = tokenizer.encode(text).dropLast(1)
        return ids.chunked(MAX_INPUT_TOKENS).joinToString(" ") { chunk ->
            checkActive()
            val input = (chunk + EOS.toLong()).toLongArray()
            translateChunk(input, checkActive).ifEmpty {
                throw TranslationException("Opus-MT produced no Spanish text")
            }
        }
    }

    private fun translateChunk(input: LongArray, checkActive: () -> Unit): String {
        tensor(input).use { source ->
            tensor(LongArray(input.size) { 1L }).use { mask ->
                encoder.run(mapOf("input_ids" to source, "attention_mask" to mask)).use { encoded ->
                    return generate(encoded.requireValue("last_hidden_state"), mask, input.size, checkActive)
                }
            }
        }
    }

    private fun generate(state: OnnxValue, mask: OnnxTensor, sourceLength: Int, checkActive: () -> Unit): String {
        if (greedy) return generateGreedy(state, mask, sourceLength, checkActive)
        var active = listOf(Beam(emptyList(), 0.0, null))
        val completed = mutableListOf<Beam>()
        val liveResults = mutableSetOf<OrtSession.Result>()
        var first: OrtSession.Result? = null
        try {
            val limit = (sourceLength * 3 + 12).coerceIn(16, 230)
            repeat(limit) {
                val expanded = mutableListOf<Beam>()
                for (beam in active) {
                    checkActive()
                    val last = beam.tokens.lastOrNull() ?: PAD.toLong()
                    val next = decode(last, state, mask, first, beam.result)
                    liveResults += next
                    if (first == null) first = next
                    val logits = (next.requireValue("logits") as OnnxTensor).floatBuffer
                    for (choice in topTokens(logits, beam.tokens, BEAM_WIDTH + 1)) {
                        val score = beam.score + choice.score
                        if (choice.id == EOS.toLong()) {
                            expanded += Beam(beam.tokens, score, null)
                        } else {
                            expanded += Beam(beam.tokens + choice.id, score, next)
                        }
                    }
                }
                val ranked = expanded.sortedByDescending { it.score }
                completed += ranked.take(BEAM_WIDTH).filter { it.result == null }
                active = ranked.filter { it.result != null }.take(BEAM_WIDTH)
                val retained = active.mapNotNull { it.result }.toSet() + first
                val discarded = liveResults.filterNot { it in retained }
                discarded.forEach { it.close() }
                liveResults.removeAll(discarded.toSet())
                val best = completed.maxByOrNull { it.normalizedScore }
                val bestActive = active.maxOfOrNull { it.normalizedScore }
                if (best != null && (bestActive == null ||
                    (completed.size >= BEAM_WIDTH && best.normalizedScore >= bestActive))) {
                    return decodeGenerated(best.tokens)
                }
            }
        } finally {
            liveResults.forEach { it.close() }
        }
        val best = (completed + active).maxByOrNull { it.normalizedScore }
        return best?.let { decodeGenerated(it.tokens) }.orEmpty()
    }

    private fun generateGreedy(state: OnnxValue, mask: OnnxTensor, sourceLength: Int, checkActive: () -> Unit): String {
        val tokens = mutableListOf<Long>()
        var first: OrtSession.Result? = null
        var previous: OrtSession.Result? = null
        try {
            repeat((sourceLength * 3 + 12).coerceIn(16, 230)) {
                checkActive()
                val next = decode(tokens.lastOrNull() ?: PAD.toLong(), state, mask, first, previous)
                if (previous !== first) previous?.close()
                previous = next
                if (first == null) first = next
                val logits = (next.requireValue("logits") as OnnxTensor).floatBuffer
                val token = topTokens(logits, tokens, 1).firstOrNull()?.id ?: EOS.toLong()
                if (token == EOS.toLong()) return decodeGenerated(tokens)
                tokens += token
            }
            return decodeGenerated(tokens)
        } finally {
            if (previous !== first) previous?.close()
            first?.close()
        }
    }

    private fun decodeGenerated(tokens: List<Long>): String {
        onOutputTokens(tokens.size)
        return tokenizer.decode(tokens)
    }

    private data class Beam(val tokens: List<Long>, val score: Double, val result: OrtSession.Result?) {
        val normalizedScore: Double get() = score / (tokens.size + 1)
    }

    private fun decode(
        last: Long,
        state: OnnxValue,
        mask: OnnxTensor,
        first: OrtSession.Result?,
        previous: OrtSession.Result?
    ): OrtSession.Result {
        val usingCache = first != null
        tensor(longArrayOf(last)).use { input ->
            OnnxTensor.createTensor(env, booleanArrayOf(usingCache)).use { cache ->
                OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, 8, 0, 64)).use { empty ->
                    val available = decoder.inputNames
                    val inputs = mutableMapOf<String, OnnxTensor>("input_ids" to input, "use_cache_branch" to cache)
                    if ("encoder_hidden_states" in available) inputs["encoder_hidden_states"] = state as OnnxTensor
                    if ("encoder_attention_mask" in available) inputs["encoder_attention_mask"] = mask
                    for (name in pastInputs) {
                        val cacheSource = if (".encoder." in name) first else previous
                        inputs[name] = cacheSource?.requireValue(pastOutputs.getValue(name)) as? OnnxTensor ?: empty
                    }
                    return if (usingCache) decoder.run(inputs, stepOutputs) else decoder.run(inputs)
                }
            }
        }
    }

    private fun tensor(values: LongArray) =
        OnnxTensor.createTensor(env, LongBuffer.wrap(values), longArrayOf(1, values.size.toLong()))

    private fun OrtSession.Result.requireValue(name: String): OnnxValue =
        get(name).orElseThrow { TranslationException("Opus-MT output missing: $name") }

    override fun close() {
        try {
            decoder.close()
        } finally {
            encoder.close()
        }
    }
}

private const val MAX_INPUT_TOKENS = 160
private const val BEAM_WIDTH = 3

internal data class TokenChoice(val id: Long, val score: Double)

internal fun topTokens(logits: FloatBuffer, history: List<Long>, count: Int): List<TokenChoice> {
    val forbidden = mutableSetOf(PAD, UNK)
    if (history.isEmpty()) forbidden += EOS
    if (history.size >= 2) {
        val prefix = history.takeLast(2)
        for (index in 0 until history.size - 2) {
            if (history[index] == prefix[0] && history[index + 1] == prefix[1]) {
                forbidden += history[index + 2].toInt()
            }
        }
    }
    val recent = history.takeLast(12).map(Long::toInt).toSet()
    val values = FloatArray(logits.remaining()).also { logits.duplicate().get(it) }
    val max = values.maxOrNull() ?: return emptyList()
    val normalizer = if (count == 1) 0.0 else max + ln(values.sumOf { exp((it - max).toDouble()) })
    val best = mutableListOf<TokenChoice>()
    for ((id, value) in values.withIndex()) {
        if (id in forbidden || !value.isFinite()) continue
        val score = value - normalizer - if (id in recent) 0.35 else 0.0
        if (best.size < count || score > best.last().score) {
            val position = best.indexOfFirst { score > it.score }.takeIf { it >= 0 } ?: best.size
            best.add(position, TokenChoice(id.toLong(), score))
            if (best.size > count) best.removeAt(best.lastIndex)
        }
    }
    return best
}
