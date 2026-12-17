package io.github.chinmay28.homeapi.core

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why a server was not answering as HomeAPI. */
sealed interface ProbeFailure {
    data object TimedOut : ProbeFailure
    data object Refused : ProbeFailure
    data object NameNotFound : ProbeFailure
    data object NoRoute : ProbeFailure
    data object Certificate : ProbeFailure

    /** It answered, but not 200: a proxy's 502, a server's 503, a login page's redirect. */
    data class Http(val status: Int) : ProbeFailure

    /** It answered 200 with something that is not HomeAPI's health. */
    data object NotHomeApi : ProbeFailure

    /** Anything else the network said, in its own words. */
    data class Other(val message: String) : ProbeFailure

    /** In plain words, for the journal and the notice. */
    fun describe(): String = when (this) {
        TimedOut -> "timed out"
        Refused -> "connection refused"
        NameNotFound -> "name not found"
        NoRoute -> "no route to the server"
        Certificate -> "certificate not trusted"
        is Http -> "HTTP $status"
        NotHomeApi -> "not a HomeAPI server"
        is Other -> message.ifBlank { "unreachable" }
    }
}

/** What one probe of a server found. */
sealed interface ProbeResult {
    data class Healthy(val version: String) : ProbeResult
    data class Failed(val failure: ProbeFailure) : ProbeResult
}

/**
 * Asks one server `GET /api/health` and reads the answer with [Health], the
 * same test the app uses for the server on the phone. Plain java.net, so it
 * runs the same on the JVM the tests use. Blocking: call it off the main
 * thread. Redirects are not followed — a server that sends the app elsewhere
 * is not answering as HomeAPI.
 */
class HealthProbe(
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 5_000,
) {
    fun probe(origin: Origin): ProbeResult = try {
        val conn = URI(origin.url(PATH)).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        try {
            val code = conn.responseCode
            if (code != 200) {
                ProbeResult.Failed(ProbeFailure.Http(code))
            } else {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                Health.version(body)?.let { ProbeResult.Healthy(it) } ?: ProbeResult.Failed(ProbeFailure.NotHomeApi)
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        ProbeResult.Failed(failure(e))
    }

    companion object {
        const val PATH = "/api/health"

        /** What a network exception means, in [ProbeFailure]'s terms. */
        fun failure(e: Throwable): ProbeFailure = when (e) {
            is SocketTimeoutException -> ProbeFailure.TimedOut
            is ConnectException -> if (e.message.orEmpty().contains("timed out", ignoreCase = true)) ProbeFailure.TimedOut else ProbeFailure.Refused
            is UnknownHostException -> ProbeFailure.NameNotFound
            is NoRouteToHostException -> ProbeFailure.NoRoute
            is SSLException -> ProbeFailure.Certificate
            is IOException -> ProbeFailure.Other(e.message ?: e.javaClass.simpleName)
            else -> ProbeFailure.Other(e.message ?: e.javaClass.simpleName)
        }
    }
}
