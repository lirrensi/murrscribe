package com.murrscribe.engine.remote

import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.Transcript
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

/**
 * Text-fixer syntax + behaviour tests against a localhost mock.
 * No provider account, no real key: request shape is asserted
 * byte-for-byte where it matters, responses are docs-shaped.
 */
class RemoteTextFixerTest {

    private fun cfg(
        base: String = "https://openrouter.ai/api/v1",
        key: String = "test-key",
        model: String = "openai/gpt-4o-mini",
    ) = TextFixConfig(baseUrl = base, apiKey = key, model = model)

    // --- config normalisation ------------------------------------------------

    @Test
    fun baseUrlNormalisation() {
        assertEquals("https://openrouter.ai/api/v1", cfg(base = "https://openrouter.ai/api/v1/").normalizedBase())
        assertEquals("https://openrouter.ai/api/v1", cfg(base = "https://openrouter.ai/api/v1/chat/completions").normalizedBase())
        assertEquals("https://openrouter.ai/api/v1", cfg(base = "https://openrouter.ai/api/v1/audio/transcriptions").normalizedBase())
        assertEquals("https://openrouter.ai/api/v1", cfg(base = "openrouter.ai/api/v1").normalizedBase())
        assertEquals(null, cfg(base = "").normalizedBase())
        assertEquals("https://openrouter.ai/api/v1/models", cfg().modelsUrl())
        assertEquals("https://openrouter.ai/api/v1/chat/completions", cfg().chatUrl())
        assertTrue(cfg().isReady())
        assertTrue(cfg(key = "").isReady()) // local servers need no key
        assertFalse(cfg(model = "").isReady())
        assertFalse(cfg(base = "").isReady())
    }

    @Test
    fun systemPromptDefaultsAndOverrides() {
        assertEquals(
            RemoteTextFixer.DEFAULT_SYSTEM_PROMPT,
            TextFixConfig().effectiveSystemPrompt(),
        )
        assertEquals(
            RemoteTextFixer.DEFAULT_SYSTEM_PROMPT,
            TextFixConfig(systemPrompt = "  ").effectiveSystemPrompt(),
        )
        assertEquals(
            "Be terse. Keep slang.",
            TextFixConfig(systemPrompt = "  Be terse. Keep slang. ").effectiveSystemPrompt(),
        )
        val req = RemoteTextFixer.buildRequest(
            cfg().copy(systemPrompt = "Custom user instructions here."),
            "hello there friend",
            "en",
        )
        assertTrue(req.body.toString(Charsets.UTF_8).contains("Custom user instructions here."))
    }

    @Test
    fun presetsFillSaneBases() {
        for (preset in TextFixPresets.list) {
            if (preset.baseUrl.isEmpty()) continue
            val c = TextFixConfig(baseUrl = preset.baseUrl, model = preset.suggestedModel)
            assertTrue("${preset.id} base normalises", c.normalizedBase()!!.startsWith("https://"))
        }
        assertEquals("OpenRouter", TextFixPresets.byId("openrouter")!!.displayName)
    }

    // --- request building ------------------------------------------------------

    @Test
    fun chatRequestShape() {
        val req = RemoteTextFixer.buildRequest(cfg(), "hello world from the test", "ru")
        assertEquals("POST", req.method)
        assertEquals("https://openrouter.ai/api/v1/chat/completions", req.url)
        assertEquals("Bearer test-key", req.headers["Authorization"])
        assertEquals("application/json", req.contentType)
        val body = req.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("\"model\":\"openai/gpt-4o-mini\""))
        assertTrue(body.contains("\"role\":\"system\""))
        assertTrue(body.contains("clean up dictated speech"))
        assertTrue(body.contains("\"role\":\"user\""))
        assertTrue(body.contains("Language: ru"))
        assertTrue(body.contains("hello world from the test"))
    }

    @Test
    fun chatRequestOmitsAuthWithoutKey() {
        val req = RemoteTextFixer.buildRequest(cfg(key = ""), "hi there", null)
        assertFalse(req.headers.containsKey("Authorization"))
        assertTrue("no key leak possible", req.body.toString(Charsets.UTF_8).contains("hi there"))
    }

    @Test
    fun disableReasoningOnlySentToOpenRouter() {
        val orBody = RemoteTextFixer.buildRequest(
            cfg().copy(disableReasoning = true),
            "hello there friend",
            "en",
        ).body.toString(Charsets.UTF_8)
        assertTrue(orBody.contains("\"reasoning\":{\"effort\":\"none\",\"exclude\":true}"))

        val localBody = RemoteTextFixer.buildRequest(
            cfg(base = "http://192.168.1.10:11434/v1").copy(disableReasoning = true),
            "hello there friend",
            "en",
        ).body.toString(Charsets.UTF_8)
        assertFalse("non-OpenRouter bases never see the field", localBody.contains("reasoning"))

        val defaultBody = RemoteTextFixer.buildRequest(cfg(), "hello there friend", "en")
            .body.toString(Charsets.UTF_8)
        assertFalse(defaultBody.contains("\"reasoning\""))
        assertTrue(defaultBody.contains("SMALLEST possible edits"))
    }

    // --- response parsing / sanitising / guardrails ----------------------------

    @Test
    fun parsesStringAndArrayContent() {
        val s = """{"choices":[{"message":{"content":"Fixed text."}}]}"""
        assertEquals("Fixed text.", RemoteTextFixer.parseChatContent(s))
        val arr = """{"choices":[{"message":{"content":[{"type":"text","text":"Part one "},{"type":"text","text":"part two"}]}}]}"""
        assertEquals("Part one part two", RemoteTextFixer.parseChatContent(arr))
    }

    @Test
    fun parsesModelListSortedDistinct() {
        val body = """{"data":[{"id":"z/model"},{"id":"a/model"},{"id":"z/model"},{"id":""}]}"""
        assertEquals(listOf("a/model", "z/model"), RemoteTextFixer.parseModelList(body))
    }

    @Test
    fun sanitisesFencesAndQuotes() {
        assertEquals("Hello.", RemoteTextFixer.sanitizeOutput("```\nHello.\n```"))
        assertEquals("Hello.", RemoteTextFixer.sanitizeOutput("```text\nHello.\n```"))
        assertEquals("Hello.", RemoteTextFixer.sanitizeOutput("\"Hello.\""))
        assertEquals("Hello.", RemoteTextFixer.sanitizeOutput("  Hello.  "))
    }

    @Test
    fun guardrailsRejectDigitLossAndExplosion() {
        assertTrue(RemoteTextFixer.passesGuardrails("call me at 5 tomorrow", "Call me at 5 tomorrow."))
        assertFalse(RemoteTextFixer.passesGuardrails("call me at 5 tomorrow", "Call me tomorrow."))
        assertFalse(RemoteTextFixer.passesGuardrails("call me at 5 tomorrow", "Call me at 6 tomorrow."))
        val longInput = "word ".repeat(30).trim()
        assertFalse(RemoteTextFixer.passesGuardrails(longInput, "short"))
        assertTrue(RemoteTextFixer.passesGuardrails(longInput, longInput.replaceFirstChar { it.uppercase() }))
    }

    // --- end-to-end against localhost mocks -------------------------------------

    private fun respond(exchange: HttpExchange, json: String, code: Int = 200) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun withServer(path: String, block: (Int) -> Unit, handler: (HttpExchange) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(path) { ex ->
            try {
                handler(ex)
            } finally {
                ex.close()
            }
        }
        server.start()
        try {
            block(server.address.port)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fixesTextEndToEnd() {
        var capturedBody = ""
        var capturedAuth: String? = null
        withServer("/v1/chat/completions", { port ->
            val fixer = RemoteTextFixer(cfg(base = "http://127.0.0.1:$port/v1"))
            val input = Transcript(
                text = "um hello this is teh test",
                language = "en",
                rawText = "um hello this is teh test",
            )
            val out = runBlocking { fixer.process(input, "en") }
            assertEquals("Hello, this is the test.", out.text)
            assertEquals("um hello this is teh test", out.rawText)
            assertEquals("en", out.language)
            assertEquals("Bearer test-key", capturedAuth)
            assertTrue(capturedBody.contains("openai/gpt-4o-mini"))
            assertTrue(capturedBody.contains("um hello this is teh test"))
        }) { ex ->
            capturedAuth = ex.requestHeaders.getFirst("Authorization")
            capturedBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(ex, """{"choices":[{"message":{"content":"Hello, this is the test."}}]}""")
        }
    }

    @Test
    fun implausibleOutputKeepsInput() {
        withServer("/v1/chat/completions", { port ->
            val fixer = RemoteTextFixer(cfg(base = "http://127.0.0.1:$port/v1"))
            val input = Transcript(text = "the meeting is on 2026-12-31 at 5 pm", language = "en")
            val out = runBlocking { fixer.process(input, "en") }
            assertEquals(input.text, out.text) // digit-losing rewrite rejected
        }) { ex ->
            ex.requestBody.readBytes()
            respond(ex, """{"choices":[{"message":{"content":"The meeting is tomorrow afternoon."}}]}""")
        }
    }

    @Test
    fun httpErrorThrowsWithoutLeakingKey() {
        withServer("/v1/chat/completions", { port ->
            val fixer = RemoteTextFixer(cfg(base = "http://127.0.0.1:$port/v1", key = "super-secret-9"))
            try {
                runBlocking { fixer.process(Transcript(text = "hello there friend"), "en") }
                fail("expected AsrUnavailableException")
            } catch (expected: AsrUnavailableException) {
                assertTrue(expected.message!!.contains("HTTP 401"))
                assertFalse("error leaked the key", expected.message!!.contains("super-secret-9"))
            }
        }) { ex ->
            ex.requestBody.readBytes()
            respond(ex, """{"error":{"message":"invalid api key"}}""", code = 401)
        }
    }

    @Test
    fun fetchModelsEndToEnd() {
        var auth: String? = null
        var method: String? = null
        withServer("/v1/models", { port ->
            val models = runBlocking {
                RemoteTextFixer.fetchModels(cfg(base = "http://127.0.0.1:$port/v1"))
            }
            assertEquals(listOf("a/model", "b/model"), models)
            assertEquals("GET", method)
            assertEquals("Bearer test-key", auth)
        }, { ex ->
            method = ex.requestMethod
            auth = ex.requestHeaders.getFirst("Authorization")
            respond(ex, """{"data":[{"id":"b/model"},{"id":"a/model"}]}""")
        })
    }

    @Test
    fun notConfiguredThrows() = runBlocking {
        val fixer = RemoteTextFixer(TextFixConfig())
        try {
            fixer.process(Transcript(text = "hello there"), "en")
            fail("expected AsrUnavailableException")
        } catch (expected: AsrUnavailableException) {
            assertTrue(expected.message!!.contains("not configured"))
        }
    }
}
