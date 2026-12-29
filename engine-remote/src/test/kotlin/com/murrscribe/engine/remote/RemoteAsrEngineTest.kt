package com.murrscribe.engine.remote

import com.murrscribe.core.AsrUnavailableException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

class RemoteAsrEngineTest {

    @Test
    fun postsMultipartAndParsesText() = runBlocking {
        var capturedBody = ""
        var capturedAuth: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            capturedBody = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            capturedAuth = exchange.requestHeaders.getFirst("Authorization")
            val response = """{"text":"hello remote","language":"en"}"""
            exchange.sendResponseHeaders(200, response.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(response.toByteArray()) }
        }
        server.start()
        try {
            val engine = RemoteAsrEngine(
                RemoteAsrConfig(
                    endpointUrl = "http://127.0.0.1:${server.address.port}/v1/audio/transcriptions",
                    apiKey = "test-key",
                    model = "whisper-test-model",
                ),
            )
            val session = engine.newSession("en")
            session.push(shortArrayOf(0, 1000, -1000, 2000))
            val transcript = session.finish()
            assertEquals("hello remote", transcript.text)
            assertEquals("en", transcript.language)
            assertEquals("Bearer test-key", capturedAuth)
            assertTrue(capturedBody.contains("whisper-test-model"))
            assertTrue(capturedBody.contains("filename=\"audio.wav\""))
            assertTrue(capturedBody.contains("RIFF"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun unavailableWithoutEndpoint() = runBlocking {
        val engine = RemoteAsrEngine()
        try {
            engine.newSession("en")
            fail("expected AsrUnavailableException")
        } catch (expected: AsrUnavailableException) {
            // expected path
        }
    }

    @Test
    fun jsonExtractorHandlesEscapes() {
        val json = """{"text":"he said \"hi\"\nbye","language":"en"}"""
        assertEquals("he said \"hi\"\nbye", JsonText.extractString(json, "text"))
        assertEquals("en", JsonText.extractString(json, "language"))
    }

    @Test
    fun wavEncoderHeader() {
        val wav = WavEncoder.encodePcm16Mono(shortArrayOf(1, 2, 3), 16_000)
        assertEquals(44 + 6, wav.size)
        assertEquals("RIFF", String(wav.sliceArray(0..3), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.sliceArray(8..11), Charsets.US_ASCII))
    }
}
