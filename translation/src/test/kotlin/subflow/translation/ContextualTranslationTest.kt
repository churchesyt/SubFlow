package subflow.translation

import kotlinx.coroutines.runBlocking
import org.junit.Test
import subflow.subtitle.SubtitleParser
import kotlin.test.assertEquals

class ContextualTranslationTest {
    @Test fun extractsTheCenterFromAnAssWindowAndPreservesTheFile() = runBlocking {
        val header = "[Script Info]\nScriptType: v4.00+\n[Events]\n"
        val first = "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,"
        val second = "Dialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,"
        val third = "Dialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,"
        val source = "$header$first- That is dangerous.\n$second{\\i1}— Cut it out!{\\i0}\n$third- Okay."
        val document = SubtitleParser.parse(source.encodeToByteArray(), "clip.ass")
        val engine = object : TranslationEngine {
            override fun supportsSource(language: String) = true

            override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions) =
                units.associate { unit ->
                    unit.id to translateWithNeighborContext(unit) { input ->
                        if (unit.id == 1) {
                            assertEquals("That is dangerous. [[18370429]] Cut it out! [[29461853]] Okay.", input)
                        }
                        input.replace("[[18370429]]", "[ [ 18370429 ] ]")
                            .replace("That is dangerous.", "Eso es peligroso.")
                            .replace("Cut it out!", "¡Ya basta!")
                            .replace("Okay.", "Está bien.")
                    }
                }
        }
        val output = SubtitleTranslator().translate(document, engine, TranslationOptions())
        assertEquals("$header$first- Eso es peligroso.\n$second{\\i1}— ¡Ya basta!{\\i0}\n$third- Está bien.",
            document.write(output).decodeToString())
    }

    @Test fun retriesOnlyTheCentralTextWhenBoundariesAreUnreliable() = runBlocking {
        val unit = TranslationUnit(0, "Stop!", previous = listOf("Careful."), next = listOf("Thanks."))
        for (broken in listOf(
            "Cuidado. ¡Alto! Gracias.",
            "Cuidado. [[29461853]] ¡Alto! [[18370429]] Gracias.",
            "Cuidado. [[18370429]] ¡Alto! [[18370429]] [[29461853]] Gracias.",
            "Cuidado. [[18370429]][[29461853]] Gracias.",
            "Cuidado. [[18370429]] ¡Alto! Gracias. [[29461853]]"
        )) {
            val inputs = mutableListOf<String>()
            val reply = translateWithNeighborContext(unit) {
                inputs += it
                if (it == unit.text) "¡Detente!" else broken
            }
            assertEquals("¡Detente!", reply)
            assertEquals(listOf("Careful. [[18370429]] Stop! [[29461853]] Thanks.", "Stop!"), inputs)
        }
    }

    @Test fun translatesOnceWhenThereIsNoContextOrTheTextConflictsWithAMarker() = runBlocking {
        for (unit in listOf(
            TranslationUnit(0, "Hello."),
            TranslationUnit(1, "18370429", previous = listOf("Code follows.")),
            TranslationUnit(2, "x".repeat(421), next = listOf("World."))
        )) {
            val inputs = mutableListOf<String>()
            val reply = translateWithNeighborContext(unit) {
                inputs += it
                "Hola."
            }
            assertEquals("Hola.", reply)
            assertEquals(listOf(unit.text), inputs)
        }
    }

    @Test fun extractsOnlyTheCenterWithTwoNeighborsOnEachSide() = runBlocking {
        val unit = TranslationUnit(0, "Stop!", previous = listOf("Too far.", "Careful."),
            next = listOf("Thanks.", "Go back."))
        val reply = translateWithNeighborContext(unit, neighbors = 2) { input ->
            assertEquals("Too far. Careful. [[18370429]] Stop! [[29461853]] Thanks. Go back.", input)
            "Demasiado lejos. Cuidado. [[18370429]] ¡Alto! [[29461853]] Gracias. Regresa."
        }
        assertEquals("¡Alto!", reply)
    }
}
