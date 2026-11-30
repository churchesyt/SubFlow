package subflow.translation

import kotlinx.coroutines.runBlocking
import org.junit.Test
import subflow.subtitle.SubtitleParser
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TranslationQualityTest {
    @Test fun retriesTheEightReportedRegressionsWithoutChangingTheCueTimes() = runBlocking {
        val cases = listOf(
            Case(listOf("In Master's case..."), "In the case of Master...", "In Master's Caso ...",
                "En el caso del maestro ...", "En el caso del maestro…"),
            Case(listOf("I thought I'd need to give a lecture", "to my foolish disciple."),
                "I thought I would need to give a lecture to my foolish disciple.",
                "Pensé I'd Necesidad de dar una conferencia A mi discípulo tonto.",
                "Pensé que tendría que sermonear a mi discípulo.",
                "Pensé que tendría que sermonear a mi discípulo."),
            Case(listOf("and one year ago I was known as", "a skilled treasure hunter."),
                "and one year ago I was known as a skilled treasure hunter.",
                "Y hace un año, se conocía como Un hunter tesoro calificado.",
                "Y hace un año me conocían como un hábil cazador de tesoros.",
                "Y hace un año me conocían como un hábil cazador de tesoros."),
            Case(listOf("I'm Dating a Dark Summoner."), "I am dating a dark summoner.",
                "I'm Dating A Dark Summoner.", "Estoy saliendo con una invocadora oscura.",
                "Estoy saliendo con una invocadora oscura."),
            Case(listOf("You demon!"), "You demon!", "¡Usted demon!", "Maldito demonio!",
                "¡Maldito demonio!"),
            Case(listOf("Being an official priest grants you", "standing and esteem."),
                "Being an official priest grants you standing and esteem.",
                "Siendo un sacerdote oficial le otorga usted y estima.",
                "Ser sacerdote oficial te da prestigio y respeto.",
                "Ser sacerdote oficial te da prestigio y respeto."),
            Case(listOf("I don't need your... pity..."), "I do not need your... pity...",
                "No necesito su ... Pitted ...", "No necesito tu ... Lástima ...",
                "No necesito tu… lástima…"),
            Case(listOf("We can't go getting in the way", "of Roni's dream."),
                "We cannot go getting in the way of the dream of Roni.",
                "No podemos interponernos en el camino de Roni's Sueño.",
                "No podemos estorbar el Sueño de Roni.", "No podemos estorbar el sueño de Roni.")
        )
        for (case in cases) {
            val source = case.lines.mapIndexed { index, line ->
                "${index + 1}\r\n00:00:0${index * 2},000 --> 00:00:0${index * 2 + 1},900\r\n$line"
            }.joinToString("\r\n\r\n")
            val original = SubtitleParser.parse(source.encodeToByteArray(), "clip.srt")
            val requests = mutableListOf<TranslationUnit>()
            val engine = object : TranslationEngine {
                override fun supportsSource(language: String) = true
                override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions) =
                    units.associate { unit ->
                        requests += unit
                        unit.id to if (unit.retryForQuality) case.repaired else case.bad
                    }
            }
            val translated = SubtitleTranslator().translate(original, engine, TranslationOptions())
            val output = SubtitleParser.parse(original.write(translated), original.outputName("clip.srt"))
            assertEquals(original.cues.map { it.timing }, output.cues.map { it.timing }, case.normalized)
            assertEquals(case.expected, output.cues.flatMap { it.text }.joinToString(" ") { it.text })
            assertEquals(listOf(case.normalized, case.normalized), requests.map { it.text })
            assertFalse(requests.first().retryForQuality)
            assertTrue(requests.last().retryForQuality)
        }
    }

    @Test fun respectsFormalToneAndDoesNotRepeatAQuestionMarkAcrossCues() {
        val formal = TranslationOptions(tone = TranslationTone.FORMAL)
        assertEquals(0, translationDefectScore("Puede pasar usted.", formal))
        assertEquals(listOf("¿Puedes venir", "mañana?"),
            polishSubtitleParts(listOf("¿puedes venir", "Mañana ?"), listOf("Can you come", "tomorrow?"), TranslationOptions()))
        assertEquals("I had already left.", normalizeEnglish("I'd already left."))
    }

    @Test fun exactGlossaryStillMatchesAfterExpandingAContraction() = runBlocking {
        val document = SubtitleParser.parse("[00:00]I'm heading out!".encodeToByteArray(), "clip.lrc")
        val options = TranslationOptions(glossary = listOf(GlossaryEntry("I'm heading out!", "¡Ya me voy!")))
        val engine = object : TranslationEngine {
            override fun supportsSource(language: String) = true
            override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions): Map<Int, String> =
                error("The glossary should supply the full response")
        }
        val output = SubtitleTranslator().translate(document, engine, options)
        assertEquals("[00:00]¡Ya me voy!", document.write(output).decodeToString())
    }

    private data class Case(
        val lines: List<String>, val normalized: String, val bad: String, val repaired: String, val expected: String
    )
}
