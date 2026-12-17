package io.github.chinmay28.homeapi.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The probe against real HTTP servers on this machine: the network half, with no emulator. */
class HealthProbeTest {
    private val servers = mutableListOf<HttpServer>()
    private val sockets = mutableListOf<ServerSocket>()
    private val probe = HealthProbe(connectTimeoutMs = 1_000, readTimeoutMs = 500)

    @After
    fun tearDown() {
        servers.forEach { it.stop(0) }
        sockets.forEach { it.close() }
    }

    private fun serve(status: Int, body: String, contentType: String = "application/json"): Origin {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/") { ex ->
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", contentType)
            if (ex.requestURI.path == HealthProbe.PATH) {
                ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
            } else {
                ex.sendResponseHeaders(404, -1)
            }
            ex.close()
        }
        s.start()
        servers += s
        return Origin("http", "127.0.0.1", s.address.port)
    }

    @Test
    fun aHealthyHomeApiAnswers() {
        val o = serve(200, """{"status":"ok","version":"v2026.12.30"}""")
        assertEquals(ProbeResult.Healthy("v2026.12.30"), probe.probe(o))
    }

    @Test
    fun anotherAppOnThePortIsNotHomeApi() {
        val o = serve(200, "<html>nginx welcome</html>", "text/html")
        assertEquals(ProbeResult.Failed(ProbeFailure.NotHomeApi), probe.probe(o))
        val locked = serve(200, """{"status":"locked"}""")
        assertEquals(ProbeResult.Failed(ProbeFailure.NotHomeApi), probe.probe(locked))
    }

    @Test
    fun aServerErrorIsItsStatus() {
        val o = serve(503, "Service Unavailable", "text/plain")
        assertEquals(ProbeResult.Failed(ProbeFailure.Http(503)), probe.probe(o))
        assertEquals("HTTP 503", ProbeFailure.Http(503).describe())
    }

    @Test
    fun aRedirectIsNotFollowed() {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/") { ex ->
            ex.responseHeaders.add("Location", "/login")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        s.start()
        servers += s
        assertEquals(ProbeResult.Failed(ProbeFailure.Http(302)), probe.probe(Origin("http", "127.0.0.1", s.address.port)))
    }

    @Test
    fun aClosedPortIsRefused() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(ProbeResult.Failed(ProbeFailure.Refused), probe.probe(Origin("http", "127.0.0.1", port)))
    }

    @Test
    fun aServerThatNeverAnswersTimesOut() {
        // Accepts the connection, reads nothing, says nothing.
        val ss = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        sockets += ss
        val held = mutableListOf<Socket>()
        val accepted = CountDownLatch(1)
        thread(isDaemon = true) {
            runCatching {
                while (!ss.isClosed) {
                    held += ss.accept()
                    accepted.countDown()
                }
            }
        }
        val started = System.nanoTime()
        val got = probe.probe(Origin("http", "127.0.0.1", ss.localPort))
        val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertEquals(ProbeResult.Failed(ProbeFailure.TimedOut), got)
        assertTrue(accepted.await(1, TimeUnit.SECONDS))
        assertTrue("took $tookMs ms", tookMs < 5_000)
        held.forEach { it.close() }
    }

    @Test
    fun exceptionsReadAsPlainReasons() {
        assertEquals(ProbeFailure.NameNotFound, HealthProbe.failure(UnknownHostException("nope.invalid")))
        assertEquals(ProbeFailure.TimedOut, HealthProbe.failure(java.net.SocketTimeoutException("Read timed out")))
        assertEquals(ProbeFailure.TimedOut, HealthProbe.failure(java.net.ConnectException("Connection timed out")))
        assertEquals(ProbeFailure.Refused, HealthProbe.failure(java.net.ConnectException("Connection refused")))
        assertEquals(ProbeFailure.Certificate, HealthProbe.failure(javax.net.ssl.SSLHandshakeException("bad cert")))
        assertEquals(ProbeFailure.Other("Network is unreachable"), HealthProbe.failure(java.net.SocketException("Network is unreachable")))
    }
}
