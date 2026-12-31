package com.murrscribe.engine.remote

import com.murrscribe.core.AsrUnavailableException
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64

/**
 * Keyless syntax tests: no provider account anywhere. Every provider's
 * request is built with a fake key and asserted byte-for-byte where it
 * matters (method, URL/query, auth header, body fields), then the engine
 * is driven end-to-end against a localhost mock returning canned
 * responses shaped like the real provider docs.
 */
class RemoteProvidersTest {

    private val pcm = shortArrayOf(0, 1000, -1000, 2000, 0, 0)

    // --- presets & locales ---------------------------------------------------

    @Test
    fun presetsAreUniqueAndSane() {
        val ids = RemoteProviders.presets.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        for (preset in RemoteProviders.presets) {
            if (preset.id == "custom-openai") {
                assertEquals("", preset.endpointUrl)
                assertFalse(preset.requiresApiKey)
            } else {
                assertTrue("${preset.id} endpoint", preset.endpointUrl.startsWith("https://"))
            }
        }
        // The providers everyone uses are present.
        assertTrue(ids.containsAll(listOf("openai", "groq", "mistral", "deepinfra", "openrouter", "elevenlabs", "deepgram", "azure", "google", "huggingface", "assemblyai", "custom-openai")))
    }

    @Test
    fun localeMapping() {
        assertEquals("en-US", RemoteProviders.localeCode("en"))
        assertEquals("ru-RU", RemoteProviders.localeCode("ru"))
        assertEquals("uk-UA", RemoteProviders.localeCode("uk"))
        assertEquals("en-US", RemoteProviders.localeCode("en_us"))
        assertEquals("pt-BR", RemoteProviders.localeCode("pt"))
        assertEquals("en-US", RemoteProviders.localeCode(null))
        assertEquals("en-US", RemoteProviders.localeCode("auto"))
        assertEquals("ru", RemoteProviders.baseCode("ru-RU"))
        assertEquals(null, RemoteProviders.baseCode("auto"))
    }

    @Test
    fun presetDefaultsResolveWhenConfigBlank() {
        val groq = RemoteAsrConfig(providerId = "groq", apiKey = "k")
        assertEquals("whisper-large-v3-turbo", groq.effectiveModel())
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", groq.resolvedEndpointUrl())
        assertEquals(WireFormat.OPENAI_MULTIPART, groq.effectiveWire())

        val azure = RemoteAsrConfig(providerId = "azure", apiKey = "k", region = "westeurope")
        assertEquals(
            "https://westeurope.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1",
            azure.resolvedEndpointUrl(),
        )

        val hf = RemoteAsrConfig(providerId = "huggingface", apiKey = "k")
        assertEquals(
            "https://router.huggingface.co/hf-inference/models/openai/whisper-large-v3",
            hf.resolvedEndpointUrl(),
        )

        val custom = RemoteAsrConfig(providerId = "custom-openai")
        assertEquals(null, custom.resolvedEndpointUrl())
        assertEquals("whisper-1", custom.effectiveModel())
    }

    // --- request builders (pure syntax, no network) --------------------------

    @Test
    fun openAiMultipartSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "groq", apiKey = "test-key"),
            pcm, "ru",
        )
        assertEquals("POST", req.method)
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", req.url)
        assertEquals("Bearer test-key", req.headers["Authorization"])
        val body = req.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("whisper-large-v3-turbo"))
        assertTrue(body.contains("name=\"language\""))
        assertTrue(body.contains("ru"))
        assertTrue(body.contains("filename=\"audio.wav\""))
        assertTrue(body.contains("RIFF"))
    }

    @Test
    fun openRouterMultipartSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "openrouter", apiKey = "or-test-key"),
            pcm, "ru",
        )
        assertEquals("POST", req.method)
        assertEquals("https://openrouter.ai/api/v1/audio/transcriptions", req.url)
        assertEquals("Bearer or-test-key", req.headers["Authorization"])
        val body = req.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("openai/whisper-large-v3"))
        assertTrue(body.contains("name=\"language\""))
        assertTrue(body.contains("filename=\"audio.wav\""))
        val cfg = RemoteAsrConfig(providerId = "openrouter", apiKey = "k")
        assertEquals("openai/whisper-large-v3", cfg.effectiveModel())
        assertEquals(WireFormat.OPENAI_MULTIPART, cfg.effectiveWire())
    }

    @Test
    fun openAiGptTranscribeUsesLanguagesArray() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "openai", apiKey = "k", model = "gpt-transcribe"),
            pcm, "fr",
        )
        val body = req.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("name=\"languages[]\""))
        assertFalse(body.contains("name=\"language\""))
    }

    @Test
    fun elevenLabsSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "elevenlabs", apiKey = "el-key"),
            pcm, "en",
        )
        assertEquals("https://api.elevenlabs.io/v1/speech-to-text", req.url)
        assertEquals("el-key", req.headers["xi-api-key"])
        assertEquals(null, req.headers["Authorization"])
        val body = req.body.toString(Charsets.UTF_8)
        assertTrue(body.contains("name=\"model_id\""))
        assertTrue(body.contains("scribe_v1"))
        assertTrue(body.contains("name=\"language_code\""))
        assertTrue(body.contains("filename=\"audio.wav\""))
    }

    @Test
    fun deepgramSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "deepgram", apiKey = "dg-key"),
            pcm, "ru",
        )
        assertEquals("POST", req.method)
        assertTrue(req.url.startsWith("https://api.deepgram.com/v1/listen?"))
        assertTrue(req.url.contains("model=nova-3"))
        assertTrue(req.url.contains("language=ru"))
        assertTrue(req.url.contains("smart_format=true"))
        assertEquals("Token dg-key", req.headers["Authorization"])
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        assertTrue(req.body.contentEquals(wav))
    }

    @Test
    fun azureSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "azure", apiKey = "az-key"),
            pcm, "uk",
        )
        assertTrue(req.url.contains("language=uk-UA"))
        assertTrue(req.url.contains("format=json"))
        assertTrue(req.url.startsWith("https://eastus.stt.speech.microsoft.com/"))
        assertEquals("az-key", req.headers["Ocp-Apim-Subscription-Key"])
        assertTrue(req.headers["Content-Type"]!!.contains("samplerate=16000"))
        assertEquals("RIFF", String(req.body.sliceArray(0..3), Charsets.US_ASCII))
    }

    @Test
    fun googleSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "google", apiKey = "g-key"),
            pcm, "ru",
        )
        assertEquals("https://speech.googleapis.com/v1/speech:recognize", req.url)
        assertEquals("g-key", req.headers["X-Goog-Api-Key"])
        val root = MiniJson.parse(req.body.toString(Charsets.UTF_8)) as Map<*, *>
        val googleConfig = root["config"] as Map<*, *>
        assertEquals("LINEAR16", googleConfig["encoding"])
        assertEquals(16000.0, googleConfig["sampleRateHertz"])
        assertEquals("ru-RU", googleConfig["languageCode"])
        assertEquals("latest_long", googleConfig["model"])
        val content = (root["audio"] as Map<*, *>)["content"] as String
        val decoded = Base64.getDecoder().decode(content)
        assertTrue(decoded.contentEquals(Pcm16Encoder.encodeLittleEndian(pcm)))
    }

    @Test
    fun huggingFaceSyntax() {
        val req = RemoteRequestBuilder.build(
            RemoteAsrConfig(providerId = "huggingface", apiKey = "hf-token"),
            pcm, "en",
        )
        assertEquals(
            "https://router.huggingface.co/hf-inference/models/openai/whisper-large-v3",
            req.url,
        )
        assertEquals("Bearer hf-token", req.headers["Authorization"])
        assertEquals("RIFF", String(req.body.sliceArray(0..3), Charsets.US_ASCII))
    }

    @Test
    fun assemblyAiSyntax() {
        val cfg = RemoteAsrConfig(providerId = "assemblyai", apiKey = "aa-key")
        val upload = RemoteRequestBuilder.build(cfg, pcm, "en")
        assertEquals("https://api.assemblyai.com/v2/upload", upload.url)
        assertEquals("aa-key", upload.headers["Authorization"]) // bare, no scheme
        assertEquals("RIFF", String(upload.body.sliceArray(0..3), Charsets.US_ASCII))

        val create = RemoteRequestBuilder.buildAssemblyCreate(cfg, "https://upload.example/x.wav", "de")
        assertEquals("https://api.assemblyai.com/v2/transcript", create.url)
        val createBody = create.body.toString(Charsets.UTF_8)
        assertTrue(createBody.contains("\"audio_url\""))
        assertTrue(createBody.contains("https://upload.example/x.wav"))
        assertTrue(createBody.contains("\"language_code\":\"de\""))
        assertFalse(createBody.contains("speech_model")) // no model configured -> omitted

        val poll = RemoteRequestBuilder.buildAssemblyPoll(cfg, "job-42")
        assertEquals("GET", poll.method)
        assertEquals("https://api.assemblyai.com/v2/transcript/job-42", poll.url)
        assertEquals("aa-key", poll.headers["Authorization"])
    }

    @Test
    fun previewRedactsKeyAndNeedsNoKey() {
        val withKey = RemoteRequestBuilder.preview(
            RemoteAsrConfig(providerId = "openai", apiKey = "super-secret-123"),
            "en",
        )
        assertTrue(withKey.contains("POST https://api.openai.com/v1/audio/transcriptions"))
        assertTrue(withKey.contains("model: whisper-1"))
        assertFalse("preview leaked the key", withKey.contains("super-secret-123"))
        assertTrue(withKey.contains("••••"))

        val withoutKey = RemoteRequestBuilder.preview(RemoteAsrConfig(providerId = "groq"), "en")
        assertTrue(withoutKey.contains("whisper-large-v3-turbo"))
        assertTrue(withoutKey.contains("no API key"))
    }

    // --- response parsers (canned, docs-shaped) ------------------------------

    @Test
    fun parsesDeepgramWithWords() {
        val body = """{"results":{"channels":[{"detected_language":"en","alternatives":[{"transcript":"Hello world","confidence":0.98,"words":[{"word":"hello","punctuated_word":"Hello","start":0.0,"end":0.4},{"word":"world","punctuated_word":"world.","start":0.5,"end":0.9}]}]}]}}"""
        val t = RemoteResponseParser.parse(WireFormat.DEEPGRAM_RAW, body, "en")
        assertEquals("Hello world", t.text)
        assertEquals("en", t.language)
        assertEquals(2, t.words.size)
        assertEquals("Hello", t.words[0].text)
        assertEquals(400L, t.words[0].endMs)
        assertEquals(500L, t.words[1].startMs)
    }

    @Test
    fun parsesGoogleJoiningResults() {
        val body = """{"results":[{"alternatives":[{"transcript":"Hello"},{"transcript":"ignored alt"}],"languageCode":"en-US"},{"alternatives":[{"transcript":"world"}],"languageCode":"en-US"}]}"""
        val t = RemoteResponseParser.parse(WireFormat.GOOGLE_JSON, body, "en")
        assertEquals("Hello world", t.text)
        assertEquals("en-US", t.language)
    }

    @Test
    fun parsesAzureDisplayTextAndRejectsNoMatch() {
        val ok = """{"RecognitionStatus":"Success","DisplayText":"Hello world.","NBest":[{"Confidence":0.92,"Display":"Hello world."}]}"""
        assertEquals("Hello world.", RemoteResponseParser.parse(WireFormat.AZURE_RAW, ok, "en").text)
        try {
            RemoteResponseParser.parse(
                WireFormat.AZURE_RAW,
                """{"RecognitionStatus":"NoMatch","NBest":[]}""",
                "en",
            )
            fail("expected AsrUnavailableException")
        } catch (expected: AsrUnavailableException) {
            assertTrue(expected.message!!.contains("NoMatch"))
        }
    }

    @Test
    fun parsesElevenLabsOpenAiLanguagesAndAssembly() {
        val el = RemoteResponseParser.parse(
            WireFormat.ELEVENLABS_MULTIPART,
            """{"text":"hi there","language_code":"en","words":[]}""", null,
        )
        assertEquals("hi there", el.text)
        assertEquals("en", el.language)

        val gpt = RemoteResponseParser.parse(
            WireFormat.OPENAI_MULTIPART,
            """{"text":"Bonjour","languages":[{"code":"fr"}]}""", null,
        )
        assertEquals("fr", gpt.language)

        val aai = RemoteResponseParser.parse(
            WireFormat.ASSEMBLYAI_ASYNC,
            """{"id":"j1","status":"completed","text":"done","language_code":"de"}""", null,
        )
        assertEquals("done", aai.text)
        assertEquals("de", aai.language)
        try {
            RemoteResponseParser.parse(
                WireFormat.ASSEMBLYAI_ASYNC,
                """{"status":"error","error":"audio too short"}""", null,
            )
            fail("expected AsrUnavailableException")
        } catch (expected: AsrUnavailableException) {
            assertTrue(expected.message!!.contains("audio too short"))
        }
    }

    // --- end-to-end against a localhost mock per wire shape ------------------

    private fun respond(exchange: HttpExchange, json: String, code: Int = 200) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun withServer(block: (port: Int) -> Unit, vararg contexts: Pair<String, (HttpExchange) -> Unit>) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, handler) in contexts) {
            server.createContext(path) { exchange ->
                try {
                    handler(exchange)
                } finally {
                    exchange.close()
                }
            }
        }
        server.start()
        try {
            block(server.address.port)
        } finally {
            server.stop(0)
        }
    }

    private suspend fun transcribeWith(engine: RemoteAsrEngine, language: String?) =
        engine.newSession(language).also { it.push(pcm) }.finish()

    @Test
    fun deepgramEndToEnd() = runBlocking {
        var auth: String? = null
        var query = ""
        var bodyStart = ""
        withServer({ port ->
            val engine = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "deepgram",
                    endpointUrl = "http://127.0.0.1:$port/v1/listen",
                    apiKey = "dg-key",
                ),
            )
            val t = runBlocking { transcribeWith(engine, "en") }
            assertEquals("Hello world", t.text)
            assertEquals("Token dg-key", auth)
            assertTrue(query.contains("model=nova-3"))
            assertEquals("RIFF", bodyStart)
        }, "/v1/listen" to { ex ->
            auth = ex.requestHeaders.getFirst("Authorization")
            query = ex.requestURI.rawQuery.orEmpty()
            bodyStart = String(ex.requestBody.readBytes().sliceArray(0..3), Charsets.US_ASCII)
            respond(ex, """{"results":{"channels":[{"alternatives":[{"transcript":"Hello world","words":[]}]}]}}""")
        })
    }

    @Test
    fun azureEndToEnd() {
        var key: String? = null
        var query = ""
        withServer({ port ->
            val engine = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "azure",
                    endpointUrl = "http://127.0.0.1:$port/speech/recognition/conversation/cognitiveservices/v1",
                    apiKey = "az-key",
                ),
            )
            val t = runBlocking { transcribeWith(engine, "en") }
            assertEquals("Hello world.", t.text)
            assertEquals("az-key", key)
            assertTrue(query.contains("language=en-US"))
        }, "/speech/recognition/conversation/cognitiveservices/v1" to { ex ->
            key = ex.requestHeaders.getFirst("Ocp-Apim-Subscription-Key")
            query = ex.requestURI.rawQuery.orEmpty()
            ex.requestBody.readBytes()
            respond(ex, """{"RecognitionStatus":"Success","DisplayText":"Hello world."}""")
        })
    }

    @Test
    fun googleEndToEnd() {
        var key: String? = null
        var body = ""
        withServer({ port ->
            val engine = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "google",
                    endpointUrl = "http://127.0.0.1:$port/v1/speech:recognize",
                    apiKey = "g-key",
                ),
            )
            val t = runBlocking { transcribeWith(engine, "en") }
            assertEquals("Hello world", t.text)
            assertEquals("g-key", key)
            assertTrue(body.contains("LINEAR16"))
        }, "/v1/speech:recognize" to { ex ->
            key = ex.requestHeaders.getFirst("X-Goog-Api-Key")
            body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(ex, """{"results":[{"alternatives":[{"transcript":"Hello world"}],"languageCode":"en-US"}]}""")
        })
    }

    @Test
    fun elevenLabsAndHuggingFaceEndToEnd() {
        var elKey: String? = null
        var elBody = ""
        withServer({ port ->
            val el = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "elevenlabs",
                    endpointUrl = "http://127.0.0.1:$port/v1/speech-to-text",
                    apiKey = "el-key",
                ),
            )
            assertEquals("hi there", runBlocking { transcribeWith(el, "en") }.text)
            assertEquals("el-key", elKey)
            assertTrue(elBody.contains("scribe_v1"))

            val hf = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "huggingface",
                    endpointUrl = "http://127.0.0.1:$port/models/{model}",
                    apiKey = "hf-token",
                    model = "openai/whisper-large-v3",
                ),
            )
            assertEquals("hf text", runBlocking { transcribeWith(hf, "en") }.text)
        },
            "/v1/speech-to-text" to { ex ->
                elKey = ex.requestHeaders.getFirst("xi-api-key")
                elBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                respond(ex, """{"text":"hi there","language_code":"en"}""")
            },
            "/models/openai/whisper-large-v3" to { ex ->
                ex.requestBody.readBytes()
                respond(ex, """{"text":"hf text"}""")
            },
        )
    }

    @Test
    fun assemblyAiEndToEndPollsUntilCompleted() {
        var polls = 0
        var createBody = ""
        withServer({ port ->
            val engine = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "assemblyai",
                    endpointUrl = "http://127.0.0.1:$port/v2",
                    apiKey = "aa-key",
                    pollIntervalMs = 5,
                    timeoutMs = 30_000,
                ),
            )
            val t = runBlocking { transcribeWith(engine, "en") }
            assertEquals("done", t.text)
            assertEquals("de", t.language)
            assertEquals(2, polls) // queued once, then completed
            assertTrue(createBody.contains("upload.example"))
        },
            "/v2/upload" to { ex ->
                assertEquals("aa-key", ex.requestHeaders.getFirst("Authorization"))
                ex.requestBody.readBytes()
                respond(ex, """{"upload_url":"https://upload.example/x.wav"}""")
            },
            "/v2/transcript" to { ex ->
                if (ex.requestMethod == "GET") {
                    polls++
                    if (polls == 1) {
                        respond(ex, """{"id":"job-1","status":"queued"}""")
                    } else {
                        respond(ex, """{"id":"job-1","status":"completed","text":"done","language_code":"de"}""")
                    }
                } else {
                    createBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    respond(ex, """{"id":"job-1","status":"queued"}""")
                }
            },
        )
    }

    @Test
    fun httpErrorSurfacesWithoutLeakingKey() {
        withServer({ port ->
            val engine = RemoteAsrEngine(
                RemoteAsrConfig(
                    providerId = "groq",
                    endpointUrl = "http://127.0.0.1:$port/v1/audio/transcriptions",
                    apiKey = "groq-secret-key",
                ),
            )
            try {
                runBlocking { transcribeWith(engine, "en") }
                fail("expected AsrUnavailableException")
            } catch (expected: AsrUnavailableException) {
                assertTrue(expected.message!!.contains("HTTP 401"))
                assertFalse("error leaked the key", expected.message!!.contains("groq-secret-key"))
            }
        }, "/v1/audio/transcriptions" to { ex ->
            ex.requestBody.readBytes()
            respond(ex, """{"error":{"message":"invalid api key"}}""", code = 401)
        })
    }

    @Test
    fun everyPresetBuildsSaneRequest() {
        // Every preset in the picker: builds a POST to its resolved
        // endpoint with the auth style it declares. Custom gets a
        // localhost endpoint injected (its preset endpoint is blank).
        for (preset in RemoteProviders.presets) {
            val cfg = RemoteAsrConfig(
                providerId = preset.id,
                apiKey = "fake-${preset.id}-key",
                endpointUrl = if (preset.id == "custom-openai") {
                    "http://127.0.0.1:9/v1/audio/transcriptions"
                } else {
                    ""
                },
            )
            val req = RemoteRequestBuilder.build(cfg, pcm, "ru")
            assertEquals("${preset.id} method", "POST", req.method)
            assertTrue(
                "${preset.id} url ${req.url}",
                req.url.startsWith("https://") || req.url.startsWith("http://127.0.0.1"),
            )
            val auth = req.headers.values.joinToString(" ")
            assertTrue("${preset.id} auth header present", auth.contains("fake-${preset.id}-key"))
            assertTrue("${preset.id} non-empty body", req.body.isNotEmpty())
            if (preset.defaultModel.isNotBlank()) {
                val haystack = req.url + req.body.toString(Charsets.UTF_8)
                assertTrue("${preset.id} carries default model ${preset.defaultModel}", haystack.contains(preset.defaultModel))
            }
        }
    }

    @Test
    fun everyOpenAiCompatiblePresetRunsEndToEnd() {
        // The six OPENAI_MULTIPART presets share a builder, but each has
        // its own endpoint/default model — drive each preset end-to-end
        // against one localhost mock and check its model + auth landed.
        var capturedBody = ""
        var capturedAuth: String? = null
        withServer({ port ->
            val ids = listOf("openai", "groq", "mistral", "deepinfra", "openrouter", "custom-openai")
            for (id in ids) {
                capturedBody = ""
                capturedAuth = null
                val preset = RemoteProviders.byId(id)!!
                val cfg = RemoteAsrConfig(
                    providerId = id,
                    endpointUrl = "http://127.0.0.1:$port/v1/audio/transcriptions",
                    apiKey = if (preset.requiresApiKey) "fake-$id-key" else "",
                )
                val t = runBlocking { transcribeWith(RemoteAsrEngine(cfg), "en") }
                assertEquals("$id text", "ok", t.text)
                assertTrue("$id sent its default model", capturedBody.contains(preset.defaultModel))
                assertTrue("$id sent the audio file", capturedBody.contains("filename=\"audio.wav\""))
                if (preset.requiresApiKey) {
                    assertEquals("$id auth", "Bearer fake-$id-key", capturedAuth)
                } else {
                    assertEquals("$id sends no auth without a key", null, capturedAuth)
                }
            }
        }, "/v1/audio/transcriptions" to { ex ->
            capturedAuth = ex.requestHeaders.getFirst("Authorization")
            capturedBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(ex, """{"text":"ok","language":"en"}""")
        })
    }

    @Test
    fun cloudPresetWithoutKeyFailsBeforeAnyNetwork() = runBlocking {
        // Preset endpoint is configured, so the engine is "available", but
        // finish() must refuse cleanly instead of sending a doomed request.
        val engine = RemoteAsrEngine(RemoteAsrConfig(providerId = "openai"))
        val session = engine.newSession("en")
        session.push(pcm)
        try {
            session.finish()
            fail("expected AsrUnavailableException")
        } catch (expected: AsrUnavailableException) {
            assertTrue(expected.message!!.contains("no API key"))
        }
    }
}
