package subflow.subtitle

private const val SRT_TIME = """\d{1,}:\d{2}:\d{2}[,.]\d{3}"""
private const val VTT_TIME = """(?:\d+:)?\d{2}:\d{2}\.\d{3}"""
private const val SBV_TIME = """\d+:\d{2}:\d{2}\.\d{3}"""
private val srtTiming = Regex("""^\s*$SRT_TIME[ \t]*-->[ \t]*$SRT_TIME(?:[ \t].*)?$""")
private val vttTiming = Regex("""^\s*$VTT_TIME[ \t]+-->[ \t]+$VTT_TIME(?:[ \t].*)?$""")
private val sbvTiming = Regex("""^\s*$SBV_TIME\s*,\s*$SBV_TIME\s*$""")
private val microDvdTiming = Regex("""^\s*\{(\d+)\}\{(\d+)\}""")
private val lrcTiming = Regex("""^(?:[ \t]*\[\d+:[0-5]\d(?:[.:]\d+)?])+""")
private val assHeader = Regex("""^\s*\[Script Info]""", RegexOption.IGNORE_CASE)
private val vttHeader = Regex("""^WEBVTT(?:$|[ \t])""")
private val vttNote = Regex("""^NOTE(?:$|[ \t])""")
private val legacySsa = Regex("""(?im)^\s*(?:ScriptType:\s*v4\.00\s*$|\[V4 Styles]\s*$)""")
private val ttmlRoot = Regex("""^(?:\s|<\?[\s\S]*?\?>|<!--[\s\S]*?-->)*(?=<(?:(?:[\w.-]+):)?tt[\s/>])""")
private val linePattern = Regex("""[^\r\n]*(?:\r\n|\r|\n|$)""")
private const val HTML = """</?[A-Za-z][^<>\r\n]*>"""
private const val ENTITY = """&(?:#[0-9]+|#x[0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*);"""
private const val OVERRIDE = """\{\\[^{}\r\n]*\}"""
private val drawingMode = Regex("""\\p([0-9]+)(?=\s|\\|\})""")
private val styleReset = Regex("""\\r[^\\}]*""")

object SubtitleParser {
    /** The extension only breaks ties, such as TTML versus DFXP or missing format headers. */
    fun parse(bytes: ByteArray, fileName: String = ""): SubtitleDocument {
        val decoded = decodeSubtitle(bytes)
        val source = decoded.text
        require('\u0000' !in source) { "Unexpected null character in subtitle" }
        val lines = linePattern.findAll(source).filter { it.value.isNotEmpty() }.map {
            Line(it.range.first, it.value.trimEnd('\r', '\n'), it.value)
        }
        val indexedLines by lazy { lines.toList() }
        val hint = SubtitleFormat.entries.firstOrNull {
            it.extension.equals(fileName.substringAfterLast('.', ""), ignoreCase = true)
        }
        val first = lines.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
        val format = if (assHeader.containsMatchIn(first) || first.trim().equals("[Events]", true)) {
            detectAss(source, hint)
        } else detect(source, indexedLines, hint)
        val cues = CueCollector()
        when (format) {
            SubtitleFormat.SRT -> parseBlocks(indexedLines, srtTiming, format, cues)
            SubtitleFormat.VTT -> parseBlocks(indexedLines, vttTiming, format, cues)
            SubtitleFormat.SBV -> parseBlocks(indexedLines, sbvTiming, format, cues)
            SubtitleFormat.ASS, SubtitleFormat.SSA -> parseAss(lines, cues)
            SubtitleFormat.MICRODVD, SubtitleFormat.LRC -> parseTimedLines(indexedLines, format, cues)
            SubtitleFormat.TTML, SubtitleFormat.DFXP -> parseTtml(source, cues)
        }
        return SubtitleDocument(format, decoded.encoding, decoded.charset.name(), cues.result, source,
            bytes.copyOf(), decoded.utf8Bom)
    }

    private fun detect(source: String, lines: List<Line>, hint: SubtitleFormat?): SubtitleFormat {
        val first = lines.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
        return when {
            vttHeader.containsMatchIn(first) -> SubtitleFormat.VTT
            ttmlRoot.containsMatchIn(source) -> if (hint == SubtitleFormat.DFXP) hint else SubtitleFormat.TTML
            hint == SubtitleFormat.VTT && lines.any { vttTiming.matches(it.text) } -> SubtitleFormat.VTT
            lines.any { srtTiming.matches(it.text) } -> SubtitleFormat.SRT
            lines.any { vttTiming.matches(it.text) } -> SubtitleFormat.VTT
            lines.any { sbvTiming.matches(it.text) } -> SubtitleFormat.SBV
            lines.any { microDvdTiming.containsMatchIn(it.text) } -> SubtitleFormat.MICRODVD
            lines.any { lrcTiming.containsMatchIn(it.text) } -> SubtitleFormat.LRC
            lines.any { it.text.trim().equals("[Events]", true) } -> detectAss(source, hint)
            else -> hint ?: throw IllegalArgumentException("Unrecognized subtitle format")
        }
    }

    private fun detectAss(source: String, hint: SubtitleFormat?): SubtitleFormat =
        if (legacySsa.containsMatchIn(source) || hint == SubtitleFormat.SSA) SubtitleFormat.SSA
        else SubtitleFormat.ASS

    private fun parseBlocks(lines: List<Line>, timing: Regex, format: SubtitleFormat, cues: CueCollector) {
        var start = 0
        while (start < lines.size && lines[start].text.isBlank()) start++
        if (format == SubtitleFormat.VTT && start < lines.size && vttHeader.containsMatchIn(lines[start].text)) {
            while (start < lines.size && lines[start].text.isNotBlank()) start++
        }
        val syntax = if (format == SubtitleFormat.VTT) TextSyntax.VTT else TextSyntax.PLAIN
        while (start < lines.size) {
            if (lines[start].text.isBlank()) {
                start++
                continue
            }
            var end = start + 1
            while (end < lines.size && lines[end].text.isNotBlank()) end++
            val first = lines[start].text
            val metadata = format == SubtitleFormat.VTT &&
                (first == "STYLE" || first == "REGION" || vttNote.containsMatchIn(first))
            val time = when {
                timing.matches(first) -> start
                format != SubtitleFormat.SBV && start + 1 < end && timing.matches(lines[start + 1].text) -> start + 1
                else -> null
            }
            if (!metadata && time != null && time + 1 < end) {
                val firstText = lines[time + 1]
                val payload = buildString {
                    for (index in time + 1 until end - 1) append(lines[index].raw)
                    append(lines[end - 1].text)
                }
                cues.add(lines[time].text, payload, firstText.start, format, syntax)
            }
            start = end
        }
    }

    private fun parseAss(lines: Sequence<Line>, cues: CueCollector) {
        var inEvents = false
        var columns = defaultAssColumns
        for (line in lines) {
            val trimmed = line.text.trim()
            if (trimmed.startsWith('[') && trimmed.endsWith(']')) {
                inEvents = trimmed.equals("[Events]", true)
                columns = defaultAssColumns
                continue
            }
            if (!inEvents) continue
            val colon = line.text.indexOf(':')
            if (colon < 0) continue
            val field = line.text.substring(0, colon).trim()
            val raw = line.text.substring(colon + 1)
            if (field.equals("Format", true)) {
                columns = raw.split(',').map { it.trim().lowercase() }
                continue
            }
            if (!field.equals("Dialogue", true)) continue
            val textColumn = columns.indexOf("text")
            if (textColumn < 0) continue
            val payload = assField(raw, columns.size, textColumn) ?: continue
            val fields = raw.substring(0, payload.offset).dropLast(1).split(',').take(textColumn) +
                listOf(payload.value) +
                raw.substring(payload.offset + payload.value.length).drop(1).split(',')
            val start = fields.getOrNull(columns.indexOf("start"))?.trim().orEmpty()
            val end = fields.getOrNull(columns.indexOf("end"))?.trim().orEmpty()
            cues.add("$start --> $end", payload.value, line.start + colon + 1 + payload.offset,
                SubtitleFormat.ASS, layoutKey = listOf("style", "name", "actor").joinToString("|") {
                    fields.getOrNull(columns.indexOf(it))?.trim().orEmpty()
                })
        }
    }

    private fun parseTimedLines(lines: List<Line>, format: SubtitleFormat, cues: CueCollector) {
        val pattern = if (format == SubtitleFormat.LRC) lrcTiming else microDvdTiming
        var firstMicroDvdEntry = true
        for (line in lines) {
            val timing = pattern.find(line.text) ?: continue
            val offset = timing.range.last + 1
            val payload = line.text.substring(offset)
            if (format == SubtitleFormat.MICRODVD && firstMicroDvdEntry) {
                firstMicroDvdEntry = false
                val frame = timing.groupValues[1]
                if (frame in listOf("0", "1") && frame == timing.groupValues[2] &&
                    payload.trim().matches(Regex("""\d+(?:[.,]\d+)?"""))) continue
            }
            cues.add(timing.value, payload, line.start + offset, format)
        }
    }
}

private data class Line(val start: Int, val text: String, val raw: String)

private val defaultAssColumns = listOf("layer", "start", "end", "style", "name",
    "marginl", "marginr", "marginv", "effect", "text")

private data class AssField(val offset: Int, val value: String)

private fun assField(row: String, columns: Int, index: Int): AssField? {
    if (index !in 0 until columns) return null
    var from = 0
    repeat(index) {
        from = row.indexOf(',', from).takeIf { it >= 0 }?.plus(1) ?: return null
    }
    var to = row.length
    repeat(columns - index - 1) {
        to = row.lastIndexOf(',', to - 1)
        if (to < from) return null
    }
    return AssField(from, row.substring(from, to))
}

internal class CueCollector {
    val result = mutableListOf<SubtitleCue>()
    private var nextText = 0

    fun add(
        timing: String,
        payload: String,
        offset: Int,
        format: SubtitleFormat,
        syntax: TextSyntax = TextSyntax.PLAIN,
        protectedContent: List<IntRange> = emptyList(),
        layoutKey: String? = null
    ) {
        val fragments = mutableListOf<SubtitleFragment>()
        var drawing = false
        var cursor = 0
        fun protect(value: String) {
            if (value.isNotEmpty()) fragments += SubtitleFragment.Protected(value)
        }
        fun addText(start: Int, end: Int, textSyntax: TextSyntax = syntax) {
            val raw = payload.substring(start, end)
            if (drawing || raw.isBlank() || protectedContent.any { offset + start in it }) {
                protect(raw)
                return
            }
            val head = raw.indexOfFirst { !it.isWhitespace() }
            val tail = raw.indexOfLast { !it.isWhitespace() } + 1
            protect(raw.substring(0, head))
            fragments += SubtitleFragment.Editable(
                SubtitleText(nextText++, raw.substring(head, tail), offset + start + head,
                    offset + start + tail, textSyntax)
            )
            protect(raw.substring(tail))
        }
        for (token in protectedPatterns.getValue(format).findAll(payload)) {
            addText(cursor, token.range.first)
            if (syntax == TextSyntax.XML && token.value.startsWith("<![CDATA[") &&
                protectedContent.none { offset + token.range.first in it }) {
                protect("<![CDATA[")
                val contentStart = token.range.first + 9
                val contentEnd = token.range.last - 2
                var textStart = contentStart
                for (lineBreak in lineBreaks.findAll(payload.substring(contentStart, contentEnd))) {
                    addText(textStart, contentStart + lineBreak.range.first, TextSyntax.XML_CDATA)
                    protect(lineBreak.value)
                    textStart = contentStart + lineBreak.range.last + 1
                }
                addText(textStart, contentEnd, TextSyntax.XML_CDATA)
                protect("]]>")
            } else {
                protect(token.value)
            }
            if (format == SubtitleFormat.ASS && token.value.startsWith("{\\")) {
                val lastMode = drawingMode.findAll(token.value).lastOrNull()
                val lastReset = styleReset.findAll(token.value).lastOrNull()
                if (lastMode != null && (lastReset == null || lastMode.range.first > lastReset.range.first)) {
                    drawing = lastMode.groupValues[1].any { it != '0' }
                } else if (lastReset != null) {
                    drawing = false
                }
            }
            cursor = token.range.last + 1
        }
        addText(cursor, payload.length)
        if (fragments.isNotEmpty()) result += SubtitleCue(result.size, timing, fragments.toList(), layoutKey)
    }
}

private val lineBreaks = Regex("""\r\n|\r|\n""")

private val protectedPatterns = SubtitleFormat.entries.associateWith { format ->
    val special = when (format) {
        SubtitleFormat.SRT -> listOf(HTML, ENTITY, OVERRIDE)
        SubtitleFormat.VTT -> listOf(HTML, """<$VTT_TIME>""", ENTITY)
        SubtitleFormat.ASS, SubtitleFormat.SSA -> listOf("""\{[^{}\r\n]*\}""", """\\[Nnh]""")
        SubtitleFormat.MICRODVD -> listOf("""\{[A-Za-z]:[^{}\r\n]*\}""", """\|""")
        SubtitleFormat.LRC -> listOf("""<\d+:[0-5]\d(?:[.:]\d+)?>""")
        SubtitleFormat.TTML, SubtitleFormat.DFXP -> listOf(XML_TOKEN, ENTITY)
        SubtitleFormat.SBV -> listOf(HTML, ENTITY)
    }
    Regex((special + """\r\n|\r|\n""").joinToString("|"))
}

internal fun containsProtectedSyntax(format: SubtitleFormat, text: String): Boolean =
    protectedPatterns.getValue(format).containsMatchIn(text)
