package subflow.subtitle

enum class SubtitleFormat(val extension: String) {
    SRT("srt"), ASS("ass"), SSA("ssa"), VTT("vtt"), MICRODVD("sub"),
    SBV("sbv"), TTML("ttml"), DFXP("dfxp"), LRC("lrc")
}

enum class SubtitleEncoding {
    UTF8, UTF16_LE, UTF16_BE, WINDOWS_1252, LATIN1, DECLARED
}

@ConsistentCopyVisibility
data class SubtitleText internal constructor(
    val id: Int,
    val text: String,
    internal val start: Int,
    internal val end: Int,
    internal val syntax: TextSyntax
)

internal enum class TextSyntax { PLAIN, XML, XML_CDATA, VTT }

@ConsistentCopyVisibility
data class SubtitleCue internal constructor(
    val id: Int,
    /** Timing as written in the source format, including multiple LRC timestamps. */
    val timing: String,
    /** Text and protected fragments in source order. */
    val fragments: List<SubtitleFragment>,
    val layoutKey: String? = null
) {
    val text: List<SubtitleText> get() = fragments.mapNotNull { (it as? SubtitleFragment.Editable)?.value }
}

sealed interface SubtitleFragment {
    data class Editable(val value: SubtitleText) : SubtitleFragment
    data class Protected(val raw: String) : SubtitleFragment
}

class SubtitleDocument internal constructor(
    val format: SubtitleFormat,
    val encoding: SubtitleEncoding,
    val charsetName: String,
    cues: List<SubtitleCue>,
    private val source: String,
    private val original: ByteArray,
    private val utf8Bom: Boolean
) {
    val cues: List<SubtitleCue> = cues.toList()
    private val texts = cues.flatMap { it.text }
    private val textsById = texts.associateBy { it.id }

    /**
     * Missing IDs retain their original text. Changed output uses UTF-8.
     * Replacement strings are literal text and preserve the original segment boundaries.
     */
    fun write(replacements: Map<Int, String> = emptyMap()): ByteArray {
        validateReplacements(replacements)
        val changes = texts.filter { replacements[it.id]?.let { value -> value != it.text } == true }
        if (changes.isEmpty()) return original.copyOf()
        var updated = buildString {
            var cursor = 0
            for (text in changes) {
                append(source, cursor, text.start)
                val replacement = replacements.getValue(text.id)
                when (text.syntax) {
                    TextSyntax.PLAIN -> append(replacement)
                    TextSyntax.XML_CDATA -> append(replacement.replace("]]>", "]]]]><![CDATA[>"))
                    TextSyntax.XML, TextSyntax.VTT ->
                        append(replacement.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                }
                cursor = text.end
            }
            append(source, cursor, source.length)
        }
        return encodeUtf8(updated)
    }

    fun normalizedUtf8(): ByteArray = encodeUtf8(source)

    private fun encodeUtf8(content: String): ByteArray {
        var updated = content
        if (format == SubtitleFormat.TTML || format == SubtitleFormat.DFXP) {
            updated = XML_ENCODING.replace(updated) {
                it.groupValues[1] + "UTF-8" + it.groupValues[2]
            }
        }
        return (if (utf8Bom) "\uFEFF$updated" else updated).toByteArray(Charsets.UTF_8)
    }

    fun validateReplacements(replacements: Map<Int, String>) {
        for ((id, value) in replacements) {
            val segment = requireNotNull(textsById[id]) { "Unknown subtitle text ID" }
            require(value.none { it == '\r' || it == '\n' || it == '\u0000' }) {
                "Replacement text must stay on its original line"
            }
            require(segment.syntax != TextSyntax.PLAIN || !containsProtectedSyntax(format, value)) {
                "Replacement text contains format-specific markup"
            }
        }
    }

    fun outputName(inputName: String): String {
        val suffix = inputName.substringAfterLast('.', "")
        val supported = SubtitleFormat.entries.any { it.extension.equals(suffix, ignoreCase = true) }
        val stem = if (supported) inputName.substringBeforeLast('.') else inputName
        val extension = if (suffix.equals(format.extension, ignoreCase = true)) suffix else format.extension
        return "$stem.es.$extension"
    }
}

internal val XML_ENCODING = Regex(
    """^(\s*<\?xml\s+[^?]*?\bencoding\s*=\s*(['"]))([\w.-]+)\2"""
)
