package subflow.subtitle

import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

// Match quoted attributes as a unit, including '>' inside attribute values.
private const val XML_NAME = """[^\s/<>="'!?]+"""
internal const val XML_TOKEN =
    """<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?]]>|<\?[\s\S]*?\?>|</?$XML_NAME(?:[^<>"']|"[^"]*"|'[^']*')*>"""

private val markup = Regex(XML_TOKEN)
private val name = Regex("""^</?($XML_NAME)""")
private val attribute = Regex("""($XML_NAME)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
private val ttmlNamespaces = setOf("", "http://www.w3.org/ns/ttml",
    "http://www.w3.org/2006/10/ttaf1", "http://www.w3.org/2006/04/ttaf1")

private data class Element(
    val name: String,
    val namespaces: Map<String, String>,
    val isTtml: Boolean,
    val inBody: Boolean,
    val content: Boolean,
    val textStart: Int,
    val timing: String,
    val paragraph: Boolean
)

internal fun parseTtml(source: String, cues: CueCollector) {
    val stack = ArrayDeque<Element>()
    var rootSeen = false
    var cursor = 0
    val protectedContent = mutableListOf<IntRange>()
    for (token in markup.findAll(source)) {
        val start = token.range.first
        val end = token.range.last + 1
        val before = source.substring(cursor, start)
        require('<' !in before && (stack.isNotEmpty() || before.isBlank())) { "Invalid TTML markup" }
        cursor = end
        val raw = token.value
        if (raw.startsWith("<?") || raw.startsWith("<!")) continue
        val qualifiedName = name.find(raw)!!.groupValues[1]
        if (raw.startsWith("</")) {
            val closed = requireNotNull(stack.removeLastOrNull()) { "Unexpected closing element $qualifiedName" }
            require(closed.name == qualifiedName) { "Unbalanced TTML element $qualifiedName" }
            if (closed.paragraph) {
                cues.add(closed.timing, source.substring(closed.textStart, start), closed.textStart,
                    SubtitleFormat.TTML, TextSyntax.XML, protectedContent.toList())
                protectedContent.clear()
            } else if (!closed.content && stack.lastOrNull()?.content == true &&
                stack.any { it.paragraph }) {
                protectedContent += closed.textStart until start
            }
            continue
        }
        val attrs = attribute.findAll(raw).associate { match ->
            match.groupValues[1] to (match.groups[2]?.value ?: match.groupValues[3])
        }
        val parent = stack.lastOrNull()
        val namespaces = parent?.namespaces.orEmpty() + attrs.mapNotNull { (key, value) ->
            when {
                key == "xmlns" -> "" to value
                key.startsWith("xmlns:") -> key.substringAfter(':') to value
                else -> null
            }
        }
        val localName = qualifiedName.substringAfter(':')
        val prefix = qualifiedName.substringBefore(':', "")
        val namespace = namespaces[prefix] ?: if (prefix.isEmpty()) "" else null
        val isTtml = namespace in ttmlNamespaces
        if (parent == null) {
            require(!rootSeen && isTtml && localName == "tt") { "Expected a TTML root element" }
            rootSeen = true
        }
        val inBody = parent?.inBody == true || (isTtml && localName == "body" && parent?.isTtml == true)
        val paragraph = inBody && isTtml && localName == "p"
        require(!paragraph || stack.none { it.paragraph }) { "Nested TTML paragraph" }
        val content = paragraph || (parent?.content == true && isTtml && localName == "span")
        val timing = listOf("begin", "end", "dur").mapNotNull { key ->
            attrs[key]?.let { "$key=$it" }
        }.joinToString(" ")
        if (!raw.endsWith("/>")) {
            stack.addLast(Element(qualifiedName, namespaces, isTtml, inBody, content, end, timing, paragraph))
        }
    }
    require(rootSeen && stack.isEmpty() && source.substring(cursor).isBlank()) { "Incomplete TTML document" }
    // The lexical pass above rejects declarations outside comments and CDATA, including DOCTYPE.
    try {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(InputSource(StringReader(source)), object : DefaultHandler() {
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
                throw SAXException("External entities are disabled")
            }

            override fun error(e: SAXParseException) = throw e
            override fun fatalError(e: SAXParseException) = throw e
        })
    } catch (e: SAXException) {
        throw IllegalArgumentException("Invalid TTML document", e)
    }
}
