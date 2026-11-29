package subflow.translation

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import subflow.subtitle.SubtitleDocument
import subflow.subtitle.SubtitleFormat
import kotlin.math.roundToInt

data class TranslationProgress(val completed: Int, val total: Int)

class SubtitleTranslator {
    suspend fun translate(
        document: SubtitleDocument,
        engine: TranslationEngine,
        options: TranslationOptions,
        completed: Map<Int, String> = emptyMap(),
        onCheckpoint: suspend (Map<Int, String>, TranslationProgress) -> Unit = { _, _ -> }
    ): Map<Int, String> {
        require(engine.supportsSource(options.sourceLanguage)) { "Unsupported source language" }
        require(engine.batchSize > 0)
        val groups = group(document)
        val texts = groups.flatten()
        val result = completed.toMutableMap()
        document.validateReplacements(result)
        val terms = Terminology(options)
        val captionTerms = Terminology(options, inferNames = false)
        val context = groups.map { group -> group.joinToString(" ") { it.text } }
        val pending = groups.indices.filter { index -> groups[index].any { it.id !in result } }
        for (batch in pending.chunked(engine.batchSize)) {
            currentCoroutineContext().ensureActive()
            val requests = batch.map { index ->
                val group = groups[index]
                val glossary = if (group.singleOrNull()?.suffix == ")") captionTerms else terms
                val prepared = prepare(group, glossary, engine.supportsPlaceholders)
                val previous = context.subList(maxOf(0, index - 2), index)
                val next = context.subList(index + 1, minOf(context.size, index + 3))
                val priorTranslations = groups.subList(maxOf(0, index - 2), index).mapNotNull { prior ->
                    if (prior.all { it.id in result }) prior.joinToString(" ") { result.getValue(it.id) }
                    else null
                }
                val unit = TranslationUnit(index, prepared.text, previous, next, prepared.tokens, priorTranslations)
                Work(group, prepared, unit, glossary)
            }
            val directRequests = requests.filterNot { it.prepared.translateTermsSeparately }.map { it.unit }
            val translated = if (directRequests.isEmpty()) emptyMap() else checkedTranslate(engine, directRequests, options)
            val delta = mutableMapOf<Int, String>()
            for (work in requests) {
                val answer = translated[work.unit.id]
                val values = answer?.let { restore(work.prepared, clean(it)) } ?: translateWithTerms(
                    work.group, work.unit, work.terms, engine, options
                )
                for ((segment, value) in work.group.zip(values)) {
                    if (segment.id !in result) delta[segment.id] = segment.prefix + value + segment.suffix
                }
            }
            document.validateReplacements(delta)
            result.putAll(delta)
            onCheckpoint(delta.toMap(), TranslationProgress(result.size, texts.size))
        }
        return result.toMap()
    }

    private suspend fun translateWithTerms(
        group: List<TranslationPart>, context: TranslationUnit, terms: Terminology,
        engine: TranslationEngine, options: TranslationOptions
    ): List<String> {
        val chunks = group.map { terms.split(it.text) }
        if (chunks.all { parts -> parts.none { it.replacement != null } }) {
            val request = context.copy(text = group.joinToString(" ") { it.text }, placeholders = emptyList())
            val response = checkedTranslate(engine, listOf(request), options).getValue(request.id)
            return redistribute(clean(response), group)
        }
        val pending = chunks.flatten().filter { it.replacement == null && it.source.isNotBlank() }
        val requests = pending.mapIndexed { index, part ->
            context.copy(id = index, text = part.source.trim(), placeholders = emptyList())
        }
        val responses = mutableMapOf<Int, String>()
        for (batch in requests.chunked(engine.batchSize)) responses += checkedTranslate(engine, batch, options)
        var index = 0
        return chunks.map { parts ->
            parts.joinToString("") { part ->
                part.replacement ?: if (part.source.isBlank()) part.source else {
                    part.source.takeWhile(Char::isWhitespace) + clean(responses.getValue(index++)) +
                        part.source.takeLastWhile(Char::isWhitespace)
                }
            }.trim()
        }
    }

    private data class Work(
        val group: List<TranslationPart>, val prepared: Prepared, val unit: TranslationUnit, val terms: Terminology
    )
}

private suspend fun checkedTranslate(
    engine: TranslationEngine, requests: List<TranslationUnit>, options: TranslationOptions
): Map<Int, String> {
    val replies = engine.translate(requests, options)
    if (replies.keys != requests.map { it.id }.toSet() || replies.values.any { clean(it).isEmpty() }) {
        throw TranslationException("The engine returned missing or invalid subtitle text")
    }
    return replies
}

private val sentenceEnd = Regex("""[.!?…。！？]['”’")\]]*$""")
private val speakerStart = Regex("""^(?:[-–—]\s+|\[[^]]+])""")
private val speakerDash = Regex("""^[-–—]\s+(?=\S)""")
private val clock = Regex("""(?<!\d)(?:(\d+):)?(\d+):(\d{2})(?:[.,:](\d+))?""")

private data class TranslationPart(val id: Int, val text: String, val prefix: String = "", val suffix: String = "")

private fun parentheticalCaption(text: String): String? {
    if (!text.startsWith('(') || !text.endsWith(')')) return null
    var depth = 0
    for ((index, char) in text.withIndex()) {
        if (char == '(') depth++
        if (char == ')') {
            depth--
            if (depth < 0 || (depth == 0 && index != text.lastIndex)) return null
        }
    }
    return text.substring(1, text.lastIndex).trim().takeIf { depth == 0 && it.isNotEmpty() }
}

private fun clockSeconds(timing: String): List<Double> = clock.findAll(timing).mapNotNull { match ->
    val parts = match.groupValues
    val hours = parts[1].ifEmpty { "0" }.toDoubleOrNull() ?: return@mapNotNull null
    val minutes = parts[2].toDoubleOrNull() ?: return@mapNotNull null
    val seconds = "${parts[3]}.${parts[4].ifEmpty { "0" }}".toDoubleOrNull() ?: return@mapNotNull null
    hours * 3600 + minutes * 60 + seconds
}.toList()

private fun group(document: SubtitleDocument): List<List<TranslationPart>> {
    val result = mutableListOf<List<TranslationPart>>()
    val current = mutableListOf<TranslationPart>()
    var size = 0
    var count = 0
    var previousEnd: Double? = null
    fun flush() {
        if (current.isNotEmpty()) result += current.toList()
        current.clear()
        count = 0
        size = 0
    }
    for (cue in document.cues) {
        val text = cue.text
        if (text.isEmpty()) continue
        val cueSize = text.sumOf { it.text.length + 1 }
        val times = clockSeconds(cue.timing)
        val start = times.firstOrNull()
        val pastEnd = previousEnd
        val followsPause = start != null && pastEnd != null && start - pastEnd > 1.6
        if (current.isNotEmpty() && (count >= 3 || size + cueSize > 420 ||
            followsPause || sentenceEnd.containsMatchIn(current.last().text) ||
            speakerStart.containsMatchIn(text.first().text))) {
            flush()
        }
        for (segment in text) {
            val caption = if (document.format == SubtitleFormat.SRT) parentheticalCaption(segment.text) else null
            if (caption != null) {
                flush()
                result += listOf(TranslationPart(segment.id, caption, "(", ")"))
                continue
            }
            val prefix = speakerDash.find(segment.text)?.value.orEmpty()
            if (prefix.isNotEmpty()) flush()
            current += TranslationPart(segment.id, segment.text.drop(prefix.length), prefix)
            size += segment.text.length + 1
        }
        count++
        previousEnd = times.lastOrNull()
    }
    if (current.isNotEmpty()) result += current.toList()
    return result
}

private data class Prepared(
    val text: String,
    val tokens: List<String> = emptyList(),
    val boundaries: Set<String> = emptySet(),
    val terms: Map<String, String> = emptyMap(),
    val original: List<TranslationPart>,
    val translateTermsSeparately: Boolean = false
)

private fun prepare(group: List<TranslationPart>, terms: Terminology, placeholders: Boolean): Prepared {
    if (!placeholders) return Prepared(group.joinToString(" ") { it.text }, original = group,
        translateTermsSeparately = group.any { segment -> terms.split(segment.text).any { it.replacement != null } })
    val tokens = mutableListOf<String>()
    val boundaries = mutableSetOf<String>()
    val substitutions = mutableMapOf<String, String>()
    var prefix = "SUBFLOW"
    while (group.any { prefix in it.text }) prefix += "X"
    fun token(): String = "[[$prefix${tokens.size}]]".also(tokens::add)
    val text = buildString {
        for ((index, segment) in group.withIndex()) {
            if (index > 0) {
                val marker = token()
                boundaries += marker
                append(' ').append(marker).append(' ')
            }
            for (part in terms.split(segment.text)) {
                val replacement = part.replacement
                if (replacement == null) {
                    append(part.source)
                } else {
                    val marker = token()
                    substitutions[marker] = replacement
                    append(marker)
                }
            }
        }
    }
    return Prepared(text, tokens, boundaries, substitutions, group)
}

private fun restore(prepared: Prepared, reply: String): List<String>? {
    if (prepared.tokens.isEmpty()) {
        if (reply.contains("[[SUBFLOW")) return null
        return redistribute(reply, prepared.original)
    }
    val markerPattern = Regex("""\[\[SUBFLOWX*\d+]]""")
    val markers = markerPattern.findAll(reply).map { it.value }.toList()
    if (markers != prepared.tokens) return null
    val pieces = reply.split(Regex(prepared.boundaries.joinToString("|", transform = Regex::escape)
        .ifEmpty { "(?!)" }))
    return pieces.map { piece ->
        clean(markerPattern.replace(piece) { prepared.terms.getValue(it.value) })
    }.takeIf { it.size == prepared.original.size && it.none(String::isBlank) }
}

private fun redistribute(text: String, group: List<TranslationPart>): List<String> {
    if (group.size == 1) return listOf(text)
    val words = text.split(' ')
    val total = group.sumOf { it.text.length }
    var weight = 0
    var cursor = 0
    return group.mapIndexed { index, segment ->
        weight += segment.text.length
        val reserve = (group.size - index - 1).coerceAtMost((words.size - cursor - 1).coerceAtLeast(0))
        val end = (weight.toDouble() * words.size / total).roundToInt()
            .coerceIn((cursor + 1).coerceAtMost(words.size), words.size - reserve)
        words.subList(cursor, end).joinToString(" ").also { cursor = end }
            .ifEmpty { "\u200B" }
    }
}

private val whitespace = Regex("""[\s\p{Z}]+""")
private fun clean(text: String): String = whitespace.replace(text.filterNot { it == '\u0000' }, " ").trim()
