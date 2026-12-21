package subflow.translation

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import subflow.subtitle.SubtitleParser
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GeminiBatchTest {
    @Test fun rotatesAfterQuotaAndKeepsUsingTheWorkingKey() = runBlocking {
        val keys = mutableListOf<String>()
        val limiters = mutableMapOf<String, GeminiRateLimiter>()
        val engine = GeminiEngine("gemini-test", { null }, 8, null, GeminiRateLimiter(),
            keyPool = { listOf("first", "second") }, limiterForKey = { key ->
                limiters.getOrPut(key) { GeminiRateLimiter({ 0L }, {}) }
            }) { _, key, _ ->
            keys += key
            if (key == "first") GeminiHttpResponse(429, "{}", "120") else reply(listOf(4))
        }
        val units = listOf(TranslationUnit(4, "Hello."))
        repeat(2) { assertEquals(mapOf(4 to "Hola."), engine.translate(units, TranslationOptions())) }
        assertEquals(listOf("first", "second", "second"), keys)
    }

    @Test fun groqSendsStructuredChatAndValidatesIds() = runBlocking {
        val engine = GroqEngine("openai/gpt-oss-20b", { "test" }, GeminiRateLimiter({ 0L }, {})) { key, body ->
            assertEquals("test", key)
            assertTrue(body.contains("\"strict\":true"))
            val content = JsonPrimitive("""{"translations":[{"id":4,"text":"Hola."}]}""")
            GeminiHttpResponse(200, """{"choices":[{"finish_reason":"stop","message":{"content":$content}}]}""")
        }
        assertEquals(mapOf(4 to "Hola."), engine.translate(listOf(TranslationUnit(4, "Hello.")), TranslationOptions()))
    }
    @Test fun groqSplitsRejectedBatchAndCombinesValidatedIds() = runBlocking {
        var time = 0L
        val requests = mutableListOf<List<Int>>()
        val engine = GroqEngine("openai/gpt-oss-20b", { "test" }, GeminiRateLimiter({ time }, { time += it })) { _, body ->
            val user = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray.last().jsonObject
            val payload = Json.parseToJsonElement(user.getValue("content").jsonPrimitive.content)
            val ids = payload.jsonObject.getValue("units").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.int }
            requests += ids
            if (ids.size == 2) {
                GeminiHttpResponse(400, """{"error":{"code":"json_validate_failed"}}""")
            } else {
                val content = JsonPrimitive("""{"translations":[{"id":${ids.single()},"text":"Hola."}]}""")
                GeminiHttpResponse(200, """{"choices":[{"finish_reason":"stop","message":{"content":$content}}]}""")
            }
        }
        val units = listOf(TranslationUnit(4, "Hello."), TranslationUnit(9, "Hi."))
        assertEquals(mapOf(4 to "Hola.", 9 to "Hola."), engine.translate(units, TranslationOptions()))
        assertEquals(listOf(listOf(4, 9), listOf(4), listOf(9)), requests)
    }

    @Test fun sendsSixRequestsForSixHundredLines() = runBlocking {
        var time = 0L
        val starts = mutableListOf<Long>()
        val limiter = GeminiRateLimiter({ time }, { time += it })
        val engine = GeminiEngine("primary", { "test" }, 8, null, limiter) { _, _, body ->
            starts += time
            val parts = Json.parseToJsonElement(body).jsonObject.getValue("contents").jsonArray
                .single().jsonObject.getValue("parts").jsonArray
            val payload = Json.parseToJsonElement(parts.single().jsonObject.getValue("text").jsonPrimitive.content)
            val units = payload.jsonObject.getValue("units").jsonArray
            assertEquals(100, units.size)
            val middle = units[50].jsonObject
            assertEquals(5, middle.getValue("previous").jsonArray.size)
            assertEquals(5, middle.getValue("next").jsonArray.size)
            reply(units.map { it.jsonObject.getValue("id").jsonPrimitive.int })
        }
        val input = (1..600).joinToString("\n\n") {
            "$it\n00:00:00,000 --> 00:00:01,000\nHello."
        }
        val document = SubtitleParser.parse(input.encodeToByteArray(), "long.srt")
        assertEquals(600, SubtitleTranslator().translate(document, engine, TranslationOptions()).size)
        assertEquals((0..5).map { it * 7_500L }, starts)
    }

    @Test fun honorsRetryInfoAndRecordsUsage() = runBlocking {
        var time = 0L
        val starts = mutableListOf<Long>()
        val events = mutableListOf<EngineEvent>()
        val engine = GeminiEngine("primary", { "test" }, 60, null,
            GeminiRateLimiter({ time }, { time += it })) { _, _, _ ->
            starts += time
            if (starts.size == 1) GeminiHttpResponse(429,
                """{"error":{"details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"4.5s"}]}}""", "2")
            else reply(listOf(7))
        }
        engine.observe { events += it }
        assertEquals(mapOf(7 to "Hola."), engine.translate(listOf(TranslationUnit(7, "Hello.")), TranslationOptions()))
        assertEquals(listOf(0L, 4_500L), starts)
        assertEquals(listOf(EngineEvent.Request, EngineEvent.Failure("HTTP 429"), EngineEvent.Retry,
            EngineEvent.Request, EngineEvent.Usage(23, 10, 2)), events.filterNot { it is EngineEvent.Diagnostic })
    }

    @Test fun fallsBackOnRemainingLinesAfterResumingACheckpoint() = runBlocking {
        var time = 0L
        val models = mutableListOf<String>()
        val primary = GeminiEngine("primary", { "test" }, 60, "lite",
            GeminiRateLimiter({ time }, { time += it })) { model, _, _ ->
            models += model
            if (model == "lite") GeminiHttpResponse(404, "{}") else GeminiHttpResponse(503, "{}")
        }
        val localIds = mutableListOf<Int>()
        val local = object : TranslationEngine {
            override fun supportsSource(language: String) = true
            override suspend fun translate(units: List<TranslationUnit>, options: TranslationOptions) =
                units.associate { localIds += it.id; it.id to "Hola." }
        }
        val engine = FallbackEngine(primary, "Local", local)
        val options = TranslationOptions()
        val document = SubtitleParser.parse(
            "1\n00:00:00,000 --> 00:00:01,000\nHello.\n\n2\n00:00:02,000 --> 00:00:03,000\nHello.".encodeToByteArray(),
            "resume.srt"
        )
        val existing = SubtitleTranslator().translate(document, local, options).entries.first()
        localIds.clear()
        val checkpoints = mutableListOf<Map<Int, String>>()
        val output = SubtitleTranslator().translate(document, engine, options, mapOf(existing.key to "Ya guardado.")) {
            delta, _ -> checkpoints += delta
        }
        assertEquals(listOf("primary", "primary", "primary", "lite"), models)
        assertEquals(listOf(1), localIds)
        assertEquals("Ya guardado.", output[existing.key])
        assertEquals(1, checkpoints.single().size)
    }

    @Test fun doesNotRetryAnInvalidKey() = runBlocking {
        var requests = 0
        val engine = GeminiEngine("primary", { "test" }, 8, "lite", GeminiRateLimiter()) { _, _, _ ->
            requests++
            GeminiHttpResponse(401, "{}")
        }
        assertFailsWith<TranslationException> {
            engine.translate(listOf(TranslationUnit(7, "Hello.")), TranslationOptions())
        }
        assertEquals(1, requests)
    }

    @Test fun sharesServerCooldownAcrossFiles() = runBlocking {
        var time = 0L
        var requests = 0
        val limiter = GeminiRateLimiter({ time }, { time += it })
        fun engine() = GeminiEngine("primary", { "test" }, 8, null, limiter) { _, _, _ ->
            requests++
            if (requests == 1) GeminiHttpResponse(429, "{}", "120") else reply(listOf(7))
        }
        val units = listOf(TranslationUnit(7, "Hello."))
        val options = TranslationOptions()
        assertFailsWith<TranslationUnavailable> { engine().translate(units, options) }
        assertFailsWith<TranslationUnavailable> { engine().translate(units, options) }
        assertEquals(1, requests)
        time = 120_000
        assertEquals(mapOf(7 to "Hola."), engine().translate(units, options))
    }

    private fun reply(ids: List<Int>): GeminiHttpResponse {
        val rows = ids.joinToString(",") { """{"id":$it,"text":"Hola."}""" }
        val text = JsonPrimitive("""{"translations":[$rows]}""")
        return GeminiHttpResponse(200, """
            {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":$text}]}}],
             "usageMetadata":{"promptTokenCount":23,"candidatesTokenCount":10,"thoughtsTokenCount":2}}
        """.trimIndent())
    }
}
