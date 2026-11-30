package subflow.translation

private val namePattern = Regex("""(?<![\p{L}\p{N}_])\p{Lu}[\p{Ll}\p{M}'’\-]+(?:[ \t]+\p{Lu}[\p{Ll}\p{M}'’\-]+)*(?![\p{L}\p{N}_])""")
private val pronouns = setOf("The", "You", "Your", "We", "Our", "He", "She", "They", "There",
    "It", "Its", "This", "That", "Here", "What", "When", "Where", "Why", "How", "And", "But",
    "Mr", "Mrs", "Ms", "Dr", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday",
    "Sunday", "January", "February", "March", "April", "May", "June", "July", "August",
    "September", "October", "November", "December", "English", "Spanish")

internal class Terminology(private val options: TranslationOptions, private val inferNames: Boolean = true) {
    internal data class Part(val source: String, val replacement: String? = null)

    private val configured = options.glossary.sortedByDescending { it.source.length }.map { entry ->
        val variants = if (options.sourceLanguage.substringBefore('-').equals("en", ignoreCase = true)) {
            listOf(entry.source, normalizeEnglish(entry.source)).distinct()
        } else listOf(entry.source)
        val escaped = variants.joinToString("|", transform = Regex::escape)
        Regex("""(?<![\p{L}\p{N}_])(?:$escaped)(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE) to entry
    }

    fun split(text: String): List<Part> {
        val matches = mutableListOf<Pair<IntRange, Part>>()
        for ((pattern, entry) in configured) {
            for (match in pattern.findAll(text)) {
                if (matches.any { overlaps(it.first, match.range) }) continue
                val value = if (options.preserveProperNames && entry.properName) entry.source else entry.spanish
                matches += match.range to Part(match.value, value)
            }
        }
        if (options.preserveProperNames && inferNames) {
            for (match in namePattern.findAll(text)) {
                if (matches.any { overlaps(it.first, match.range) }) continue
                val words = match.value.split(Regex("""\s+"""))
                val first = words.first()
                if (first in pronouns || (!match.value.contains(' ') &&
                    (match.range.first == 0 || text.take(match.range.first).trimEnd().lastOrNull() in ".!?".toList()))) continue
                matches += match.range to Part(match.value, match.value)
            }
        }
        val result = mutableListOf<Part>()
        var offset = 0
        for ((range, part) in matches.sortedBy { it.first.first }) {
            if (offset < range.first) result += Part(text.substring(offset, range.first))
            result += part
            offset = range.last + 1
        }
        if (offset < text.length) result += Part(text.substring(offset))
        return result
    }

    private fun overlaps(a: IntRange, b: IntRange): Boolean = a.first <= b.last && b.first <= a.last
}
