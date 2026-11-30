package subflow.translation

import java.util.Locale

private val words = Regex("""[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)*""")
private val singularPossessive = Regex(
    """(?i)\b(\p{L}[\p{L}\p{M}-]*)['’]s (case|dream|name|life|house|room|book|voice|plan|idea|work|story|family|friend|team|sword|power)\b"""
)
private val contraction = Regex("""(?i)\b[\p{L}]+['’][\p{L}]+\b""")
private val fullForms = mapOf(
    "i'm" to "I am", "you're" to "you are", "we're" to "we are", "they're" to "they are",
    "i've" to "I have", "you've" to "you have", "we've" to "we have", "they've" to "they have",
    "i'll" to "I will", "you'll" to "you will", "he'll" to "he will", "she'll" to "she will",
    "we'll" to "we will", "they'll" to "they will", "it's" to "it is", "that's" to "that is",
    "he's" to "he is", "she's" to "she is", "there's" to "there is", "what's" to "what is",
    "can't" to "cannot", "won't" to "will not", "shan't" to "shall not", "ain't" to "is not"
)
private val minorWords = setOf("a", "an", "and", "as", "at", "by", "for", "in", "is", "of", "on", "or", "the", "to", "with")
private val likelyParticiples = setOf("been", "done", "gone", "had", "known", "left", "read", "seen", "said", "taken", "thought", "written", "got")
private val baseVerbsEndingInEd = setOf("need", "feed", "bleed", "breed", "seed", "speed", "proceed", "exceed", "heed", "succeed")
private val adverbsBeforeVerb = setOf("already", "always", "definitely", "ever", "just", "never", "probably", "really")
private val englishResidue = setOf("and", "been", "could", "have", "hunter", "demon", "dungeon",
    "need", "only", "pitted", "should", "that", "their", "them", "these", "this", "though", "those",
    "through", "under", "were", "what", "when", "where", "which", "while", "with", "would", "your")

internal fun normalizeEnglish(text: String): String {
    val tokens = words.findAll(text).map { it.value }.toList()
    val allCaps = tokens.size >= 2 && tokens.all { word -> word.filter(Char::isLetter).all(Char::isUpperCase) }
    val titleCase = tokens.size >= 4 && tokens.all { it.first().isUpperCase() || it in minorWords }
    val normalized = if (allCaps || titleCase) {
        text.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
            .replace(Regex("""\bi\b"""), "I")
    } else text
    val possessives = singularPossessive.replace(normalized) {
        "the ${it.groupValues[2].lowercase(Locale.ROOT)} of ${it.groupValues[1]}"
    }
    return contraction.replace(possessives) { match ->
        val key = match.value.replace('’', '\'').lowercase(Locale.ROOT)
        val rest = possessives.substring(match.range.last + 1).trimStart()
        val first = rest.takeWhile(Char::isLetter).lowercase(Locale.ROOT)
        val following = if (first in adverbsBeforeVerb) {
            rest.drop(first.length).trimStart().takeWhile(Char::isLetter).lowercase(Locale.ROOT)
        } else first
        val pastParticiple = following in likelyParticiples ||
            (following.endsWith("ed") && following !in baseVerbsEndingInEd)
        val expansion = when {
            key in setOf("he's", "she's", "it's") && pastParticiple -> key.substringBefore('\'') + " has"
            key in fullForms -> fullForms.getValue(key)
            key.endsWith("n't") -> key.dropLast(3) + " not"
            key in setOf("i'd", "you'd", "he'd", "she'd", "we'd", "they'd") ->
                key.substringBefore('\'') + if (pastParticiple) " had" else " would"
            else -> match.value
        }
        if (match.value.first().isUpperCase()) expansion.replaceFirstChar { it.titlecase(Locale.ROOT) } else expansion
    }
}

internal fun translationDefectScore(output: String, options: TranslationOptions): Int {
    val protected = options.glossary.flatMap { words.findAll(it.spanish).map { word -> word.value.lowercase() }.toList() }.toSet()
    return words.findAll(output).count { match ->
        val token = match.value.replace('’', '\'').lowercase(Locale.ROOT)
        token !in protected && (token in englishResidue || token in fullForms ||
            token.endsWith("'s") || token.endsWith("'d") || token.endsWith("n't") ||
            (token == "usted" && options.tone != TranslationTone.FORMAL))
    }
}

private val looseEllipsis = Regex("""\s*(?:\.{3,}|…+)""")
private val spaceBeforePunctuation = Regex("""\s+([,.;:!?])""")
private val sentence = Regex("""[^.!?…]+(?:[!?]+|\.|…+|$)""")
private val formalPrepositional = Regex("""(?i)\b(a|para|de|por|sin) usted\b""")
private val formalSubject = Regex("""(?i)\busted (?=debes\b|puedes\b|quieres\b|tienes\b|eres\b|estás\b|demonio\b)""")

internal fun normalizeSpanish(text: String, tone: TranslationTone, openFromPrevious: Char? = null): String {
    var output = looseEllipsis.replace(text) { "…" }
    output = spaceBeforePunctuation.replace(output, "$1")
    if (tone != TranslationTone.FORMAL) {
        output = formalPrepositional.replace(output) { "${it.groupValues[1]} ti" }
        output = formalSubject.replace(output, "")
    }
    var previousOpener = openFromPrevious
    return sentence.replace(output) { match ->
        val value = match.value
        val ending = value.takeLastWhile { it == '!' || it == '?' }
        val opener = when (ending.lastOrNull()) {
            '?' -> '¿'
            '!' -> '¡'
            else -> return@replace value
        }
        val alreadyOpen = opener == previousOpener || opener in value
        previousOpener = null
        if (alreadyOpen) value else {
            val offset = value.indexOfFirst { it.isLetterOrDigit() }
            if (offset == -1) value else value.substring(0, offset) + opener + value.substring(offset)
        }
    }
}

internal fun polishSubtitleParts(values: List<String>, source: List<String>, options: TranslationOptions): List<String> {
    val fixed = options.glossary.flatMap { entry ->
        words.findAll(entry.spanish + if (entry.properName) " ${entry.source}" else "")
            .map { it.value.lowercase(Locale.ROOT) }.toList()
    }.toMutableSet()
    for (part in source) {
        val original = words.findAll(part).toList()
        original.forEachIndexed { index, match ->
            val word = match.value
            if (word.first().isUpperCase() && (original.size == 1 || index > 0 ||
                    original.getOrNull(1)?.value?.first()?.isUpperCase() == true)) {
                fixed += word.lowercase(Locale.ROOT)
            }
        }
    }
    var previousOpener: Char? = null
    var atStart = true
    return values.map { value ->
        val normalized = normalizeSpanish(value, options.tone, previousOpener)
        var cursor = 0
        val polished = words.replace(normalized) { match ->
            val between = normalized.substring(cursor, match.range.first)
            if (between.any { it in ".!?" }) atStart = true
            cursor = match.range.last + 1
            val word = match.value
            val key = word.lowercase(Locale.ROOT)
            val result = when {
                key in fixed || word.drop(1).any(Char::isUpperCase) -> word
                atStart -> word.replaceFirstChar { it.titlecase(Locale.ROOT) }
                else -> word.replaceFirstChar { it.lowercase(Locale.ROOT) }
            }
            atStart = false
            result
        }
        if (normalized.substring(cursor).any { it in ".!?" }) atStart = true
        for (char in normalized) {
            when (char) {
                '¡', '¿' -> previousOpener = char
                '!', '?' -> previousOpener = null
            }
        }
        polished
    }
}
