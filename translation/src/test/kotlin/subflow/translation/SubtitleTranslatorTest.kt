package subflow.translation

import java.io.File
import java.nio.FloatBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import subflow.subtitle.SubtitleParser
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SubtitleTranslatorTest {
    @Test fun exportsTranslationsInOriginalFormat() = runBlocking {
        val ass = "[Script Info]\nScriptType: v4.00+\n[Events]\n" +
            "Dialogue: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,{\\an8}"
        val ttml = "<tt xmlns='http://www.w3.org/ns/ttml'><body><div><p begin='1s'"
        val samples = mapOf(
            "srt" to "1\n00:00:00,000 --> 00:00:01,000\n<i>Hello</i>",
            "ass" to ass + "Hello",
            "ssa" to ass.replace("v4.00+", "v4.00") + "Hello",
            "vtt" to "WEBVTT\n\n00:00.000 --> 00:01.000 align:start\n<i>Hello</i>",
            "sub" to "{4}{27}{Y:i}Hello",
            "sbv" to "0:00:00.000,0:00:01.000\nHello",
            "ttml" to "$ttml> <span>Hello</span> </p></div></body></tt>",
            "dfxp" to "$ttml>Hello</p></div></body></tt>",
            "lrc" to "[00:00.00][00:01.00]Hello"
        )
        val engine = Engine { it.text.replace("Hello", "Hola") }
        for ((extension, source) in samples) {
            val inputName = "film.$extension"
            val document = SubtitleParser.parse(source.encodeToByteArray(), inputName)
            val replacements = SubtitleTranslator().translate(document, engine, TranslationOptions())
            val bytes = document.write(replacements)
            val outputName = document.outputName(inputName)
            assertEquals("film.es.$extension", outputName)
            assertEquals(source.replace("Hello", "Hola"), bytes.decodeToString())
            assertEquals(document.format, SubtitleParser.parse(bytes, outputName).format)
        }
    }

    @Test fun joinsSentenceAndSuppliesContext() = runBlocking {
        val source = "[00:00]Previously.\n[00:01]This is\n[00:02]great news.\n[00:03]Goodbye."
        val document = SubtitleParser.parse(source.encodeToByteArray())
        val engine = Engine(placeholders = true) { unit ->
            if (unit.id == 1) {
                assertEquals(listOf("Previously."), unit.previous)
                assertEquals(listOf("Goodbye."), unit.next)
                val marker = unit.placeholders.single()
                assertEquals("This is $marker great news.", unit.text)
                "Estas son $marker buenas noticias."
            } else {
                unit.text
            }
        }
        val result = SubtitleTranslator().translate(document, engine, TranslationOptions())
        assertEquals("[00:00]Previously.\n[00:01]Estas son\n[00:02]buenas noticias.\n[00:03]Goodbye.",
            document.write(result).decodeToString())
    }

    @Test fun offlinePreservesNamesAndResumes() = runBlocking {
        val input = "[00:00]Meet Carlos Ruiz.\n[00:01]Open the Gate."
        val document = SubtitleParser.parse(input.encodeToByteArray())
        val options = TranslationOptions(glossary = listOf(GlossaryEntry("Gate", "Puerta")),
            preserveProperNames = true)
        val engine = Engine { unit ->
            assertTrue("Carlos Ruiz" !in unit.text && "Gate" !in unit.text)
            when (unit.text) {
                "Open the" -> "Abre la"
                "." -> "."
                else -> error(unit.text)
            }
        }
        val checkpoints = mutableListOf<TranslationProgress>()
        val result = SubtitleTranslator().translate(document, engine, options,
            completed = mapOf(0 to "Conoce a Carlos Ruiz.")) { _, progress -> checkpoints += progress }
        assertEquals(listOf(TranslationProgress(2, 2)), checkpoints)
        assertEquals("[00:00]Conoce a Carlos Ruiz.\n[00:01]Abre la Puerta.", document.write(result).decodeToString())
    }

    @Test fun separatesCuesAcrossALongPause() = runBlocking {
        val input = "1\n00:00:00,000 --> 00:00:01,000\nWait\n\n2\n00:00:08,000 --> 00:00:09,000\nPlease hurry"
        val document = SubtitleParser.parse(input.encodeToByteArray())
        val inputs = mutableListOf<String>()
        val engine = Engine { unit ->
            inputs += unit.text
            unit.text
        }
        SubtitleTranslator().translate(document, engine, TranslationOptions())
        assertEquals(listOf("Wait", "Please hurry"), inputs)
    }

    @Test fun fallsBackWhenCloudDropsPlaceholder() = runBlocking {
        val input = "WEBVTT\n\n00:01.000 --> 00:02.000\n<i>Big</i> news"
        val document = SubtitleParser.parse(input.encodeToByteArray())
        val engine = Engine(placeholders = true) { "Grandes noticias" }
        val translated = SubtitleTranslator().translate(document, engine, TranslationOptions())
        assertEquals(input.replace("Big</i> news", "Grandes</i> noticias"),
            document.write(translated).decodeToString())
    }

    @Test fun keepsAssSpeakerDashesAtTheStartOfTheirOwnLines() = runBlocking {
        val header = "[Script Info]\nScriptType: v4.00+\n[Events]\n" +
            "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,"
        val source = header + "{\\i1}- Thank you,{\\i0}\\NLudie.\\N— Sure."
        val document = SubtitleParser.parse(source.encodeToByteArray(), "clip.ass")
        val engine = Engine { unit ->
            when (unit.text) {
                "Thank you, Ludie." -> "Gracias, Ludie."
                "Sure." -> "Claro."
                else -> error("Unexpected source: ${unit.text}")
            }
        }
        val result = SubtitleTranslator().translate(document, engine, TranslationOptions())
        assertEquals(header + "{\\i1}- Gracias,{\\i0}\\NLudie.\\N— Claro.",
            document.write(result).decodeToString())
    }

    @Test fun translatesSrtCaptionSeparatelyFromDialogueAndPreservesItsParentheses() = runBlocking {
        val input = "1\n00:01:00,000 --> 00:01:03,000\n(Smoking Area)\nExcuse me...\n\n" +
            "2\n00:01:03,000 --> 00:01:04,000\n(Fujinari Academy, Teacher (29))\n"
        val document = SubtitleParser.parse(input.encodeToByteArray(), "clip.srt")
        val engine = Engine { unit ->
            when (unit.text) {
                "Smoking Area" -> "Zona de fumadores"
                "Excuse me..." -> "Disculpe…"
                ", Teacher (29)" -> ", profesora (29)"
                else -> error("Unexpected source: ${unit.text}")
            }
        }
        val options = TranslationOptions(preserveProperNames = true,
            glossary = listOf(GlossaryEntry("Fujinari Academy", "Academia Fujinari", properName = true)))
        val replacements = SubtitleTranslator().translate(document, engine, options)
        val result = input.replace("(Smoking Area)", "(Zona de fumadores)")
            .replace("Excuse me...", "Disculpe…").replace("Teacher", "profesora")
        assertEquals(result, document.write(replacements).decodeToString())
    }

    @Test fun usesExactGlossaryForAnAssSignWithoutCallingTheEngine() = runBlocking {
        val source = "[Script Info]\nScriptType: v4.00+\n[Events]\n" +
            "Dialogue: 0,0:18:28.21,0:18:33.21,TopCenter,,0,0,0,,UNDIES DUNGEON"
        val document = SubtitleParser.parse(source.encodeToByteArray(), "clip.ass")
        val engine = Engine { error("An exact glossary match should bypass the engine") }
        val options = TranslationOptions(glossary = listOf(GlossaryEntry(
            "Undies Dungeon", "MAZMORRA DE LA ROPA INTERIOR"
        )))
        val changes = SubtitleTranslator().translate(document, engine, options)
        assertEquals(source.replace("UNDIES DUNGEON", "MAZMORRA DE LA ROPA INTERIOR"),
            document.write(changes).decodeToString())
    }

    @Test fun validatesGeminiStructuredAnswers() {
        val units = listOf(TranslationUnit(1, "Hello"), TranslationUnit(2, "Goodbye"))
        val correct = """
            {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":
            "{\"translations\":[{\"id\":1,\"text\":\"Hola\"},{\"id\":2,\"text\":\"Adiós\"}]}"}]}}]}
        """.trimIndent()
        assertEquals(mapOf(1 to "Hola", 2 to "Adiós"), decode(correct, units))
        assertFailsWith<TranslationException> { decode(correct.replace("""\"id\":2""", """\"id\":1"""), units) }
        assertFailsWith<TranslationException> { decode(correct.replace("STOP", "MAX_TOKENS"), units) }
    }

    @Test fun blocksRepeatedTrigrams() {
        val logits = FloatBuffer.wrap(floatArrayOf(0f, 0f, 0f, 0f, 9f, 4f))
        assertEquals(5L, topTokens(logits, listOf(2L, 3L, 4L, 2L, 3L), 1).single().id)
    }

    @Test fun translatesOfflineWithPinnedOpusModel() = runBlocking {
        val path = System.getProperty("subflow.opusSmokeDirectory")
        assumeTrue(path != null)
        val directory = File(requireNotNull(path))
        assertTrue(File(directory, OpusModelStore.DECODER).isFile, "Opus smoke assets missing")
        for (greedy in listOf(false, true)) {
            OpusMtEngine(directory, greedy).use { engine ->
                val options = TranslationOptions()
                engine.prepare(options)
                val output = engine.translate(listOf(TranslationUnit(0, "Hello, how are you?")), options).getValue(0)
                assertTrue(output.contains("Hola", ignoreCase = true), output)
                assertTrue(listOf("cómo", "qué tal").any { output.contains(it, ignoreCase = true) }, output)
            }
        }
    }

    private class Engine(
        placeholders: Boolean = false,
        private val translateOne: (TranslationUnit) -> String
    ) : TranslationEngine {
        override val supportsPlaceholders = placeholders
        override fun supportsSource(language: String) = true
        override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions) =
            units.associate { it.id to translateOne(it) }
    }
}
