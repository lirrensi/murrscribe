package com.murrscribe.modelmanager

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream

class DownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val payload = ByteArray(200_000) { (it % 251).toByte() }

    private fun startRangeServer(): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/model.bin") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            if (range != null) {
                val start = range.removePrefix("bytes=").substringBefore("-").toLong()
                val body = payload.copyOfRange(start.toInt(), payload.size)
                exchange.responseHeaders.set("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                exchange.sendResponseHeaders(206, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.start()
        return server
    }

    @Test
    fun resumesPartialDownload() {
        val server = startRangeServer()
        try {
            val part = tmp.newFile("model.bin.part")
            part.writeBytes(payload.copyOfRange(0, 50_000)) // pretend interrupted earlier
            var lastTotal = -1L
            val done = Downloader.download(
                url = "http://127.0.0.1:${server.address.port}/model.bin",
                partFile = part,
                expectedSizeBytes = payload.size.toLong(),
                onProgress = { _, total -> lastTotal = total },
            )
            assertEquals(payload.size.toLong(), done)
            assertEquals(payload.size.toLong(), lastTotal)
            assertArrayEquals(payload, part.readBytes())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun freshDownload() {
        val server = startRangeServer()
        try {
            val part = tmp.newFile("fresh.part")
            val done = Downloader.download(
                url = "http://127.0.0.1:${server.address.port}/model.bin",
                partFile = part,
                expectedSizeBytes = payload.size.toLong(),
            )
            assertEquals(payload.size.toLong(), done)
            assertArrayEquals(payload, part.readBytes())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun gunzipRoundTrip() {
        val plain = "hello murrscribe".toByteArray()
        val gzFile = tmp.newFile("data.gz")
        gzFile.outputStream().use { out ->
            GZIPOutputStream(out).use { it.write(plain) }
        }
        val target = tmp.newFile("data.bin")
        ModelStore.gunzip(gzFile, target)
        assertArrayEquals(plain, target.readBytes())
    }
}
