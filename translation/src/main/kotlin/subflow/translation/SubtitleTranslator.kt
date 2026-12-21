package subflow.translation

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import subflow.subtitle.SubtitleDocument
import subflow.subtitle.SubtitleFormat
import subflow.subtitle.SubtitleFragment
import kotlin.math.roundToInt

data class TranslationProgress(val completed: Int, val total: Int)

class SubtitleTranslator {
    suspend fun translate(
        document: SubtitleDocument,
        engine: TranslationEngine,
        options: TranslationOptions,
        completed: Map<Int, String> = emptyMap(),
        onDiagnostic: ((String) -> Unit)? = null,
        onCheckpoint: suspend (Map<Int, String>, TranslationProgress) -> Unit = { _, _ -> }
    ): Map<Int, String> {
        require(engine.supportsSource(options.sourceLanguage)) { "Unsupported source language" }
        require(engine.batchSize > 0)
        onDiagnostic?.invoke("grouping fragments")
        val english = options.sourceLanguage.substringBefore('-').equals("en", ignoreCase = true)
        val groups = group(document).map { group ->
            if (english) group.map { it.copy(text = normalizeEnglish(it.text)) } else group
        }
        val texts = groups.flatten()
        val result = completed.toMutableMap()
        document.validateReplacements(result)
        val terms = Terminology(options)
        val captionTerms = Terminology(options, inferNames = false)
        val context = groups.map { group -> group.joinToString(" ") { it.text } }
        val sourceLines = texts.groupBy { it.sourceLine }
        val linePositions = sourceLines.keys.withIndex().associate { it.value to it.index }
        val lineContext = sourceLines.values.map { line -> line.joinToString(" ") { it.text } }
        val pending = groups.indices.filter { index -> groups[index].any { it.id !in result } }
        var cursor = 0
        while (cursor < pending.size) {
            currentCoroutineContext().ensureActive()
            var end = cursor
            val lines = mutableSetOf<Int>()
            while (end < pending.size && end - cursor < engine.batchSize) {
                val groupLines = groups[pending[end]].mapTo(mutableSetOf()) { it.sourceLine }
                if (end > cursor && groupLines.count { it !in lines } > engine.maxBatchLines - lines.size) break
                lines += groupLines
                end++
            }
            val batch = pending.subList(cursor, end)
            onDiagnostic?.invoke("batch start completed=${result.size} total=${texts.size} firstGroup=${batch.first()} groups=${batch.size}")
            val radius = engine.contextRadius
            val requests = batch.map { index ->
                val group = groups[index]
                val glossary = if (group.singleOrNull()?.suffix == ")") captionTerms else terms
                val prepared = prepare(group, glossary, engine.supportsPlaceholders)
                val byLine = engine.contextUsesSourceLines
                val window = if (byLine) lineContext else context
                val first = if (byLine) linePositions.getValue(group.first().sourceLine) else index
                val last = if (byLine) linePositions.getValue(group.last().sourceLine) else index
                val previous = window.subList(maxOf(0, first - radius), first)
                val next = window.subList(last + 1, minOf(window.size, last + radius + 1))
                val priorTranslations = groups.subList(maxOf(0, index - radius), index).mapNotNull { prior ->
                    if (prior.all { it.id in result }) prior.joinToString(" ") { result.getValue(it.id) }
                    else null
                }
                val unit = TranslationUnit(index, prepared.text, previous, next, prepared.tokens, priorTranslations)
                Work(group, prepared, unit, glossary)
            }
            val directRequests = requests.filterNot { it.prepared.translateTermsSeparately }.map { it.unit }
            val delta = mutableMapOf<Int, String>()
            try {
                val translated = if (directRequests.isEmpty()) emptyMap()
                else checkedTranslate(engine, directRequests, options, onDiagnostic)
                onDiagnostic?.invoke("restoring groups=${requests.size} direct=${directRequests.size}")
                for (work in requests) {
                    val answer = translated[work.unit.id]
                    val values = answer?.let { restore(work.prepared, clean(it)) } ?: translateWithTerms(
                        work.group, work.unit, work.terms, engine, options, onDiagnostic
                    )
                    val polished = polishSubtitleParts(values, work.group.map { it.text }, options)
                    for ((segment, value) in work.group.zip(polished)) {
                        if (segment.id !in result) delta[segment.id] = segment.prefix + value + segment.suffix
                    }
                }
            } catch (failure: TranslationUnavailable) {
                if (engine.tryFallback(failure, options)) continue
                throw failure
            }
            document.validateReplacements(delta)
            result.putAll(delta)
            onDiagnostic?.invoke("checkpoint start fragments=${result.size}/${texts.size}")
            onCheckpoint(delta.toMap(), TranslationProgress(result.size, texts.size))
            onDiagnostic?.invoke("checkpoint done fragments=${result.size}/${texts.size}")
            cursor = end
        }
        return result.toMap()
    }

    private suspend fun translateWithTerms(
        group: List<TranslationPart>, context: TranslationUnit, terms: Terminology,
        engine: TranslationEngine, options: TranslationOptions, onDiagnostic: ((String) -> Unit)?
    ): List<String> {
        onDiagnostic?.invoke("local fragments group=${context.id} fragments=${group.size}")
        val chunks = group.map { terms.split(it.text) }
        if (chunks.all { parts -> parts.none { it.replacement != null } }) {
            val request = context.copy(text = group.joinToString(" ") { it.text }, placeholders = emptyList())
            val response = checkedTranslate(engine, listOf(request), options, onDiagnostic).getValue(request.id)
            return redistribute(clean(response), group)
        }
        val pending = chunks.flatten().filter { it.replacement == null && it.source.isNotBlank() }
        val requests = pending.mapIndexed { index, part ->
            context.copy(id = index, text = part.source.trim(), placeholders = emptyList())
        }
        val responses = mutableMapOf<Int, String>()
        for (batch in requests.chunked(engine.batchSize)) responses += checkedTranslate(engine, batch, options, onDiagnostic)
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
    engine: TranslationEngine, requests: List<TranslationUnit>, options: TranslationOptions,
    onDiagnostic: ((String) -> Unit)? = null
): Map<Int, String> {
    onDiagnostic?.invoke("translate start groups=${requests.size} characters=${requests.sumOf { it.text.length }}")
    val replies = engine.translate(requests, options).toMutableMap()
    onDiagnostic?.invoke("translate response groups=${replies.size}")
    if (replies.keys != requests.map { it.id }.toSet() || replies.values.any { clean(it).isEmpty() }) {
        throw TranslationException("The engine returned missing or invalid subtitle text")
    }
    if (!options.sourceLanguage.substringBefore('-').equals("en", ignoreCase = true)) return replies
    val suspect = requests.filter { translationDefectScore(replies.getValue(it.id), options) > 0 }
    if (suspect.isEmpty()) return replies
    onDiagnostic?.invoke("quality retry groups=${suspect.size}")
    val corrected = try {
        engine.translate(suspect.map {
            it.copy(previous = if (engine.supportsPlaceholders) it.previous else emptyList(),
                next = if (engine.supportsPlaceholders) it.next else emptyList(), retryForQuality = true)
        }, options)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return replies
    }
    for (unit in suspect) {
        val candidate = corrected[unit.id] ?: continue
        if (clean(candidate).isNotEmpty() && markerPattern.findAll(candidate).map { it.value }.toList() == unit.placeholders &&
            translationDefectScore(candidate, options) < translationDefectScore(replies.getValue(unit.id), options)) {
            replies[unit.id] = candidate
        }
    }
    return replies
}

private val sentenceEnd = Regex("""[.!?…。！？]['”’")\]]*$""")
private val speakerStart = Regex("""^(?:[-–—]\s+|\[[^]]+])""")
private val speakerDash = Regex("""^[-–—]\s+(?=\S)""")
private val clock = Regex("""(?<!\d)(?:(\d+):)?(\d+):(\d{2})(?:[.,:](\d+))?""")

private data class TranslationPart(
    val id: Int,
    val text: String,
    val sourceLine: Int,
    val prefix: String = "",
    val suffix: String = "",
    val sourceWords: Int = text.split(whitespace).count(String::isNotBlank).coerceAtLeast(1)
)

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
    var previousLayout: String? = null
    var lineNumber = 0
    fun flush() {
        if (current.isNotEmpty()) result += current.toList()
        current.clear()
        count = 0
        size = 0
    }
    for (cue in document.cues) {
        val text = cue.text
        if (text.isEmpty()) continue
        lineNumber++
        val linesByText = mutableMapOf<Int, Int>()
        for (fragment in cue.fragments) when (fragment) {
            is SubtitleFragment.Editable -> linesByText[fragment.value.id] = lineNumber
            is SubtitleFragment.Protected -> lineNumber += when {
                fragment.raw in setOf("\r", "\n", "\r\n", "\\N", "\\n") -> 1
                document.format == SubtitleFormat.MICRODVD && fragment.raw == "|" -> 1
                else -> 0
            }
        }
        val cueSize = text.sumOf { it.text.length + 1 }
        val times = clockSeconds(cue.timing)
        val start = times.firstOrNull()
        val pastEnd = previousEnd
        val followsPause = start != null && pastEnd != null && start - pastEnd > 1.6
        val capitalAfterPause = start != null && pastEnd != null && start - pastEnd > 0.4 &&
            text.first().text.firstOrNull(Char::isLetter)?.isUpperCase() == true
        if (current.isNotEmpty() && (count >= 3 || size + cueSize > 420 ||
            followsPause || capitalAfterPause || cue.layoutKey != previousLayout || sentenceEnd.containsMatchIn(current.last().text) ||
            speakerStart.containsMatchIn(text.first().text))) {
            flush()
        }
        for (segment in text) {
            val caption = if (document.format == SubtitleFormat.SRT) parentheticalCaption(segment.text) else null
            if (caption != null) {
                flush()
                result += listOf(TranslationPart(segment.id, caption, linesByText.getValue(segment.id), "(", ")"))
                continue
            }
            val prefix = speakerDash.find(segment.text)?.value.orEmpty()
            if (prefix.isNotEmpty()) flush()
            current += TranslationPart(segment.id, segment.text.drop(prefix.length), linesByText.getValue(segment.id), prefix)
            size += segment.text.length + 1
        }
        count++
        previousEnd = times.lastOrNull()
        previousLayout = cue.layoutKey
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

private val markerPattern = Regex("""\[\[SUBFLOWX*\d+]]""")

private fun restore(prepared: Prepared, reply: String): List<String>? {
    if (prepared.tokens.isEmpty()) {
        if (reply.contains("[[SUBFLOW")) return null
        return redistribute(reply, prepared.original)
    }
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
    val weights = group.map { it.sourceWords }
    val total = weights.sum()
    var weight = 0
    var cursor = 0
    return group.mapIndexed { index, _ ->
        weight += weights[index]
        val reserve = (group.size - index - 1).coerceAtMost((words.size - cursor - 1).coerceAtLeast(0))
        val min = (cursor + 1).coerceAtMost(words.size)
        val max = words.size - reserve
        val target = (weight.toDouble() * words.size / total).roundToInt().coerceIn(min, max)
        val end = if (index == group.lastIndex || target !in 1 until words.size) target else {
            (maxOf(min, target - 1)..minOf(max, target + 1)).minBy { boundary ->
                kotlin.math.abs(boundary - target) + if (
                    words[boundary - 1].lowercase() in weakEnding
                ) 2 else 0
            }
        }
        words.subList(cursor, end).joinToString(" ").also { cursor = end }
            .ifEmpty { "\u200B" }
    }
}

private val weakEnding = setOf("a", "al", "con", "de", "del", "el", "en", "la", "las", "los",
    "para", "por", "que", "sin", "un", "una", "y")

private val whitespace = Regex("""[\s\p{Z}]+""")
private fun clean(text: String): String = whitespace.replace(text.filterNot { it == '\u0000' }, " ").trim()
