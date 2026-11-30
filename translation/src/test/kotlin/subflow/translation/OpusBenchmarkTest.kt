package subflow.translation

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import subflow.subtitle.SubtitleParser
import kotlin.system.measureNanoTime
import kotlin.test.assertEquals

class OpusBenchmarkTest {
    @Test fun translatesSixHundredSrtLines() = runBlocking {
        assumeTrue(System.getProperty("subflow.opusBenchmark") == "true")
        val directory = File(checkNotNull(System.getProperty("subflow.opusSmokeDirectory")))
        val samples = listOf("I knew you would come.", "We need to leave before sunrise.",
            "Where did you find that?", "Don't open the door yet!", "I'll explain everything later.",
            "Are you really going alone?", "Wait until the rain stops.", "Nobody told me what happened.",
            "This is our only chance.", "It wasn't your fault.", "I promise to come back.", "Let's go home.")
        val input = (0 until 600).joinToString("\n\n") { index ->
            val minute = (index * 2 / 60).toString().padStart(2, '0')
            val second = (index * 2 % 60).toString().padStart(2, '0')
            "${index + 1}\n00:$minute:$second,000 --> 00:$minute:$second,900\n${samples[index % samples.size]}"
        }
        val document = SubtitleParser.parse(input.encodeToByteArray(), "benchmark.srt")
        val options = TranslationOptions()
        val modes = System.getProperty("subflow.opusBenchmarkMode")?.let { listOf(it == "greedy") }
            ?: listOf(true, false)
        for (greedy in modes) {
            var tokens = 0
            OpusMtEngine(directory, greedy).use { engine ->
                engine.observe { if (it is EngineEvent.LocalTokens) tokens += it.output }
                val setup = measureNanoTime { engine.prepare(options) } / 1e9
                val elapsed = measureNanoTime {
                    assertEquals(600, SubtitleTranslator().translate(document, engine, options).size)
                } / 1e9
                println("opus greedy=$greedy setup=$setup seconds=$elapsed tokens=$tokens " +
                    "tokensPerSecond=${tokens / elapsed} peakMiB=${peakResidentMiB()}")
            }
        }
    }

    private fun peakResidentMiB(): Long? {
        val pid = ProcessHandle.current().pid()
        if (System.getProperty("os.name").startsWith("Windows")) {
            return runCatching {
                val command = ProcessBuilder("powershell.exe", "-NoProfile", "-Command",
                    "(Get-Process -Id $pid).PeakWorkingSet64").start()
                command.inputStream.bufferedReader().use { it.readText().trim().toLong() } / 1_048_576
            }.getOrNull()
        }
        return File("/proc/self/status").takeIf { it.isFile }?.useLines { lines ->
            lines.firstOrNull { it.startsWith("VmHWM:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.div(1024)
        }
    }
}
