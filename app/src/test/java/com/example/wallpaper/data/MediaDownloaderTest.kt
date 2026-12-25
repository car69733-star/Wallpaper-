package com.example.wallpaper.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MediaDownloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: TestHttpServer
    private lateinit var baseUrl: String
    private val downloader = MediaDownloader(
        connectTimeoutMs = 2000,
        readTimeoutMs = 2000,
        requireHttps = false,
        allowedHosts = null,
    )

    @Before
    fun setUp() {
        server = TestHttpServer()
        baseUrl = "http://127.0.0.1:${server.port}"
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `successful download writes the file and creates missing folders`() = runBlocking {
        val target = File(tempFolder.root, "nested/cache/track.media")

        val result = downloader.download("$baseUrl/ok", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Success)
        assertEquals("hello video".toByteArray().size.toLong(), (result as DownloadResult.Success).bytes)
        assertArrayEquals("hello video".toByteArray(), target.readBytes())
        assertEquals(listOf("track.media"), target.parentFile!!.list()!!.toList())
    }

    @Test
    fun `redirect to another path is followed`() = runBlocking {
        val target = File(tempFolder.root, "redirect.media")

        val result = downloader.download("$baseUrl/redirect", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Success)
        assertEquals("hello video", target.readText())
    }

    @Test
    fun `HTTP error returns a failure and leaves no file`() = runBlocking {
        val target = File(tempFolder.root, "missing.media")

        val result = downloader.download("$baseUrl/missing", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Failure)
        assertEquals("HTTP 404", (result as DownloadResult.Failure).reason)
        assertFalse(target.exists())
        assertTrue(tempFolder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `declared size above the limit is rejected before writing`() = runBlocking {
        val target = File(tempFolder.root, "large.media")

        val result = downloader.download("$baseUrl/large", target, maxBytes = 16)

        assertTrue(result is DownloadResult.Failure)
        assertEquals("file is too large", (result as DownloadResult.Failure).reason)
        assertFalse(target.exists())
        assertTrue(tempFolder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `streaming size above the limit is rejected and the part file is removed`() = runBlocking {
        val target = File(tempFolder.root, "large-chunked.media")

        val result = downloader.download("$baseUrl/large-chunked", target, maxBytes = 16)

        assertTrue(result is DownloadResult.Failure)
        assertEquals("file is too large", (result as DownloadResult.Failure).reason)
        assertFalse(target.exists())
        assertTrue(tempFolder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `HTTP URL is rejected when HTTPS is required`() = runBlocking {
        val target = File(tempFolder.root, "strict.media")
        val strictDownloader = MediaDownloader(connectTimeoutMs = 2000, readTimeoutMs = 2000)

        val result = strictDownloader.download("$baseUrl/ok", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Failure)
        assertEquals("only HTTPS is supported", (result as DownloadResult.Failure).reason)
        assertFalse(target.exists())
    }

    @Test
    fun `disallowed domain is rejected before any connection`() = runBlocking {
        val target = File(tempFolder.root, "strict.media")
        val strictDownloader = MediaDownloader(connectTimeoutMs = 2000, readTimeoutMs = 2000)

        val result = strictDownloader.download("https://example.com/video.mp4", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Failure)
        assertEquals(
            "domain is not allowed: example.com",
            (result as DownloadResult.Failure).reason,
        )
        assertFalse(target.exists())
    }

    @Test
    fun `redirect to a disallowed domain is rejected`() = runBlocking {
        val target = File(tempFolder.root, "bad-redirect.media")
        val hostLimited = MediaDownloader(
            connectTimeoutMs = 2000,
            readTimeoutMs = 2000,
            requireHttps = false,
            allowedHosts = setOf("127.0.0.1"),
        )

        val result = hostLimited.download("$baseUrl/redirect-other-host", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Failure)
        assertEquals(
            "domain is not allowed: localhost",
            (result as DownloadResult.Failure).reason,
        )
        assertFalse(target.exists())
    }

    @Test
    fun `redirect on an allowed domain is followed`() = runBlocking {
        val target = File(tempFolder.root, "allowed-redirect.media")
        val hostLimited = MediaDownloader(
            connectTimeoutMs = 2000,
            readTimeoutMs = 2000,
            requireHttps = false,
            allowedHosts = setOf("127.0.0.1"),
        )

        val result = hostLimited.download("$baseUrl/redirect", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Success)
        assertEquals("hello video", target.readText())
    }

    @Test
    fun `non HTTP schemes are rejected`() = runBlocking {
        val target = File(tempFolder.root, "local.media")

        val fileResult = downloader.download("file:///etc/hosts", target, maxBytes = 1024)
        val emptyResult = downloader.download("   ", target, maxBytes = 1024)

        assertTrue(fileResult is DownloadResult.Failure)
        assertTrue((fileResult as DownloadResult.Failure).reason.contains("HTTP and HTTPS"))
        assertTrue(emptyResult is DownloadResult.Failure)
        assertFalse(target.exists())
    }

    @Test
    fun `redirect loop stops after the configured limit`() = runBlocking {
        val target = File(tempFolder.root, "loop.media")

        val result = downloader.download("$baseUrl/loop", target, maxBytes = 1024)

        assertTrue(result is DownloadResult.Failure)
        assertEquals("too many redirects", (result as DownloadResult.Failure).reason)
        assertFalse(target.exists())
    }

    /** A small HTTP server with fixed routes, built only from java.net so it runs in JVM tests. */
    private class TestHttpServer : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val executor: ExecutorService = Executors.newCachedThreadPool()
        val port: Int get() = serverSocket.localPort

        init {
            executor.execute {
                while (!serverSocket.isClosed) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    executor.execute { handle(socket) }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.use { client ->
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestLine = reader.readLine() ?: return
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }

                val output = client.getOutputStream()
                when (path) {
                    "/ok" -> respond(output, "200 OK", "hello video".toByteArray())
                    "/redirect" -> redirect(output, "/ok")
                    "/redirect-other-host" ->
                        redirect(output, "http://localhost:$port/ok")
                    "/loop" -> redirect(output, "/loop")
                    "/missing" -> respond(output, "404 Not Found", ByteArray(0))
                    "/large" -> respond(output, "200 OK", ByteArray(1024) { 7 })
                    "/large-chunked" -> respondWithoutLength(output, ByteArray(1024) { 7 })
                    else -> respond(output, "404 Not Found", ByteArray(0))
                }
                output.flush()
            }
        }

        private fun respond(output: java.io.OutputStream, status: String, body: ByteArray) {
            val headers = "HTTP/1.1 $status\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n\r\n"
            output.write(headers.toByteArray(Charsets.ISO_8859_1))
            output.write(body)
        }

        private fun redirect(output: java.io.OutputStream, location: String) {
            val headers = "HTTP/1.1 302 Found\r\n" +
                "Location: $location\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            output.write(headers.toByteArray(Charsets.ISO_8859_1))
        }

        private fun respondWithoutLength(output: java.io.OutputStream, body: ByteArray) {
            val headers = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"
            output.write(headers.toByteArray(Charsets.ISO_8859_1))
            output.write(body)
        }

        override fun close() {
            serverSocket.close()
            executor.shutdownNow()
        }
    }
}
