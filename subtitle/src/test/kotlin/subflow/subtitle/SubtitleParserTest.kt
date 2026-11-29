package subflow.subtitle

import java.nio.charset.Charset
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SubtitleParserTest {
    @Test fun srtPreservesLayoutAndMarkup() {
        fixture(SubtitleFormat.SRT,
            "004\r\n00:00:01,012 --> 00:00:04,567 X1:25\r\n{\\an8}<i>Hello</i>\r\n world \r\n\r\n",
            listOf("Hello", "world"), listOf("Hola", "mundo"),
            "004\r\n00:00:01,012 --> 00:00:04,567 X1:25\r\n{\\an8}<i>Hola</i>\r\n mundo \r\n\r\n")
    }

    @Test fun assPreservesDrawingsCommentsAndOverrides() {
        val prefix = "[Script Info]\nScriptType: v4.00+\n[V4+ Styles]\n" +
            "Style: Default,Arial,24\n[Events]\nFormat: Layer, Start, End, Text, Style\n" +
            "Comment: 0,0:00:01.00,0:00:02.00,Do not translate,Default\n" +
            "Dialogue: 0,0:00:01.00,0:00:02.00,"
        val drawing = "{\\p1}m 0 0 l 10 10{\\p0}{\\an8\\i1}"
        fixture(SubtitleFormat.ASS, prefix + drawing + "Hello, friend\\Nthere,Default",
            listOf("Hello, friend", "there"), listOf("Hola, amigo", "ahí"),
            prefix + drawing + "Hola, amigo\\Nahí,Default")
    }

    @Test fun legacySsaIsDetectedWithoutExtension() {
        val prefix = "[Script Info]\nScriptType: v4.00\n[V4 Styles]\n[Events]\n" +
            "Dialogue: Marked=0,0:00:00.00,0:00:01.00,Default,,0,0,0,,"
        fixture(SubtitleFormat.SSA, prefix + "Hello, friend", listOf("Hello, friend"),
            listOf("Hola, amigo"), prefix + "Hola, amigo")
    }

    @Test fun vttPreservesHeaderNotesStylesAndCueSettings() {
        val prefix = "WEBVTT sample\nKind: captions\n\nSTYLE\n::cue { color: red }\n\n" +
            "NOTE skipped\n00:01.000 --> 00:02.000\nSkipped\n\n" +
            "cue-A\n00:01.000 --> 00:03.000 line:90% align:start\n"
        fixture(SubtitleFormat.VTT, prefix + "<v Ann><i>Hello</i> <00:02.000>world &amp; friends",
            listOf("Hello", "world", "friends"), listOf("Hola", "mundo", "amigas <3"),
            prefix + "<v Ann><i>Hola</i> <00:02.000>mundo &amp; amigas &lt;3")
    }

    @Test fun microDvdPreservesFpsFramesStylesAndHardBreaks() {
        fixture(SubtitleFormat.MICRODVD, "{1}{1}25.000\r{12}{50}{Y:i}Hello|world",
            listOf("Hello", "world"), listOf("Hola", "mundo"),
            "{1}{1}25.000\r{12}{50}{Y:i}Hola|mundo")
    }

    @Test fun sbvPreservesTimestamps() {
        fixture(SubtitleFormat.SBV, "0:00:01.012,0:00:03.999\nHello\nworld\n\n",
            listOf("Hello", "world"), listOf("Hola", "mundo"),
            "0:00:01.012,0:00:03.999\nHola\nmundo\n\n")
    }

    @Test fun ttmlPreservesNamespacesStylesTimingAndMetadata() {
        val prefix = "<?xml version='1.0' encoding='UTF-8'?>\r\n" +
            "<t:tt xmlns:t='http://www.w3.org/ns/ttml' xmlns:m='urn:metadata'>" +
            "<t:head><m:p>Metadata</m:p></t:head><t:body><t:div begin='1s'>" +
            "<t:p begin='00:00:01.000' dur='2s' xml:space='preserve'>"
        val suffix = "</t:p></t:div></t:body></t:tt>"
        val structure = "<m:p>Metadata</m:p><t:br/><!--comment-->"
        fixture(SubtitleFormat.TTML,
            prefix + " Hello <t:span style='a>b'>world &amp; friends</t:span>" + structure + "<![CDATA[yes]]>" + suffix,
            listOf("Hello", "world", "friends", "yes"), listOf("Hola", "mundo", "A&B", "sí ]]>"),
            prefix + " Hola <t:span style='a>b'>mundo &amp; A&amp;B</t:span>" + structure +
                "<![CDATA[sí ]]]]><![CDATA[>]]>" + suffix)
    }

    @Test fun dfxpHonorsXmlEncodingAndWritesUtf8() {
        val source = "<?xml version='1.0' encoding='ISO-8859-1'?><tt xmlns='http://www.w3.org/2006/10/ttaf1'>" +
            "<body><div><p begin='1s' end='2s'>Café</p></div></body></tt>"
        val bytes = source.toByteArray(Charsets.ISO_8859_1)
        val document = SubtitleParser.parse(bytes, "episode.dfxp")
        assertEquals(SubtitleFormat.DFXP, document.format)
        assertEquals(SubtitleEncoding.LATIN1, document.encoding)
        assertEquals("episode.es.dfxp", document.outputName("episode.dfxp"))
        assertContentEquals(bytes, document.write())
        val output = document.write(mapOf(0 to "Café ☕"))
        assertEquals(source.replace("ISO-8859-1", "UTF-8").replace("Café", "Café ☕"), output.decodeToString())
        assertEquals("Café ☕", SubtitleParser.parse(output).cues.single().text.single().text)
    }

    @Test fun lrcPreservesMetadataMultipleTimestampsAndWordSynchronization() {
        fixture(SubtitleFormat.LRC, "[ar:Artist]\n[offset:-50]\n[00:05.05][00:11.01]Hello <00:05.09>world",
            listOf("Hello", "world"), listOf("Hola", "mundo"),
            "[ar:Artist]\n[offset:-50]\n[00:05.05][00:11.01]Hola <00:05.09>mundo")
    }

    @Test fun detectsByteOrderMarksAndLegacyText() {
        val source = "[00:01.00]Café"
        val samples = listOf(
            Triple(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + source.encodeToByteArray(),
                SubtitleEncoding.UTF8, "Café"),
            Triple(byteArrayOf(0xff.toByte(), 0xfe.toByte()) + source.toByteArray(Charsets.UTF_16LE),
                SubtitleEncoding.UTF16_LE, "Café"),
            Triple(source.toByteArray(Charsets.UTF_16BE), SubtitleEncoding.UTF16_BE, "Café"),
            Triple(source.toByteArray(Charsets.ISO_8859_1), SubtitleEncoding.LATIN1, "Café"),
            Triple("[00:01.00]‘Café’".toByteArray(Charset.forName("windows-1252")),
                SubtitleEncoding.WINDOWS_1252, "‘Café’")
        )
        for ((bytes, encoding, line) in samples) {
            val document = SubtitleParser.parse(bytes, "incorrect.srt")
            assertEquals(SubtitleFormat.LRC, document.format)
            assertEquals(encoding, document.encoding)
            assertEquals(line, document.cues.single().text.single().text)
            assertContentEquals(bytes, document.write())
        }
    }

    @Test fun rejectsTtmlWithDeclarationsOrInvalidMarkup() {
        for (xml in listOf("<!DOCTYPE tt [<!ENTITY foo 'bad'>]><tt/>",
            "<tt><body><p>text</div></body></tt>", "<tt broken><body/></tt>")) {
            assertFailsWith<IllegalArgumentException> { SubtitleParser.parse(xml.encodeToByteArray(), "test.ttml") }
        }
    }

    @Test fun validatesEditsAndUsesDetectedOutputExtension() {
        val document = SubtitleParser.parse("[00:01]Hello".encodeToByteArray(), "clip.SRT")
        assertEquals("clip.es.lrc", document.outputName("clip.SRT"))
        assertFailsWith<IllegalArgumentException> { document.write(mapOf(99 to "Hola")) }
        assertFailsWith<IllegalArgumentException> { document.write(mapOf(0 to "Hola\nadiós")) }
        val microDvd = SubtitleParser.parse("{11}{22}Hello|world".encodeToByteArray())
        assertFailsWith<IllegalArgumentException> { microDvd.write(mapOf(0 to "Hola|adiós")) }
    }

    private fun fixture(
        format: SubtitleFormat,
        source: String,
        text: List<String>,
        translations: List<String>,
        output: String
    ) {
        val input = source.encodeToByteArray()
        val document = SubtitleParser.parse(input)
        assertEquals(format, document.format)
        val segments = document.cues.flatMap { it.text }
        assertEquals(text, segments.map { it.text })
        assertContentEquals(input, document.write())
        assertEquals(output, document.write(segments.map { it.id }.zip(translations).toMap()).decodeToString())
    }
}
